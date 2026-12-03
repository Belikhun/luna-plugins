package dev.belikhun.luna.messenger.velocity.service;

import com.velocitypowered.api.proxy.Player;
import com.velocitypowered.api.proxy.ProxyServer;
import com.velocitypowered.api.proxy.ServerConnection;
import dev.belikhun.luna.core.api.logging.LunaLogger;
import dev.belikhun.luna.core.api.string.Formatters;
import dev.belikhun.luna.core.api.messenger.MessagingContext;
import dev.belikhun.luna.core.api.messenger.MessagingContextType;
import dev.belikhun.luna.core.api.messenger.MessengerChannels;
import dev.belikhun.luna.core.api.messenger.MessengerCommandRequest;
import dev.belikhun.luna.core.api.messenger.MessengerPresenceMessage;
import dev.belikhun.luna.core.api.messenger.MessengerPresenceType;
import dev.belikhun.luna.core.velocity.placeholder.VelocityTemplateRenderer;
import dev.belikhun.luna.core.api.messenger.MessengerResultMessage;
import dev.belikhun.luna.core.api.messenger.MessengerResultType;
import dev.belikhun.luna.core.api.messaging.PluginMessageBus;
import dev.belikhun.luna.core.api.messaging.PluginMessageDispatchResult;
import dev.belikhun.luna.core.api.messaging.PluginMessageWriter;
import dev.belikhun.luna.core.api.server.ServerDisplayResolver;
import dev.belikhun.luna.core.velocity.LunaCoreVelocity;
import dev.belikhun.luna.core.velocity.VelocityPlayerDisplayFormat;
import dev.belikhun.luna.core.velocity.players.VelocityChatChannels;
import dev.belikhun.luna.core.velocity.players.VelocityPlayerRecordStore;
import net.kyori.adventure.key.Key;
import net.kyori.adventure.sound.Sound;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.MiniMessage;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.ArrayDeque;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public final class VelocityMessengerRouter {
	private static final int DISCORD_LOOP_WINDOW_MS = 15000;
	private static final int MAX_DISCORD_FINGERPRINTS = 4096;
	private static final int MAX_SEEN_PLAYERS = 100000;
	private static final long POKE_STREAK_WINDOW_MS = 15000L;
	private static final long PRESENCE_DEDUP_WINDOW_MS = 750L;
	private static final MiniMessage MM = MiniMessage.miniMessage();
	private static final LegacyComponentSerializer LEGACY = LegacyComponentSerializer.builder()
		.character('&')
		.hexColors()
		.useUnusualXRepeatedCharacterHexFormat()
		.build();
	private static final Pattern LEGACY_HEX_PATTERN = Pattern.compile("&?#([0-9a-fA-F]{6})");
	private static final Pattern MENTION_PATTERN = Pattern.compile("@([A-Za-z0-9_]{3,16})");

	private final ProxyServer proxyServer;
	private final LunaLogger logger;
	private final PluginMessageBus<Object, Object> bus;
	private volatile VelocityMessengerConfig config;
	private final VelocityTemplateRenderer renderer;
	private final VelocityPlayerDisplayFormat playerDisplayFormat;
	private final ServerDisplayResolver serverDisplayResolver;
	private volatile DiscordBridgeGateway discordBridge;
	private final Map<UUID, MessagingContext> contextByPlayer;
	private final Map<UUID, UUID> lastReplyByPlayer;
	private final Map<UUID, MuteRecord> mutedPlayers;
	private final Map<UUID, SpySubscription> spySubscriptions;
	private final Map<UUID, Long> rateLimitLastMessageAt;
	private final Map<UUID, ArrayDeque<Long>> rateLimitWindows;
	private final Map<PokeStreakKey, PokeStreakState> pokeStreaks;
	private final Map<UUID, String> lastKnownServerByPlayer;
	private final Map<UUID, Long> playerSessionStartedAt;
	private final Map<UUID, String> pendingSelfPresenceByPlayer;
	private final Set<UUID> seenPlayers;
	private final ArrayDeque<UUID> seenPlayersOrder;
	private final Map<String, Long> recentDiscordOutboundFingerprints;
	private final Map<UUID, PresenceFingerprint> recentPresenceFingerprints;
	private volatile Consumer<Map<String, Object>> chatObserver;
	private final Map<UUID, Long> shareNoticeAt = new ConcurrentHashMap<>();

	public VelocityMessengerRouter(
		ProxyServer proxyServer,
		LunaLogger logger,
		PluginMessageBus<Object, Object> bus,
		VelocityMessengerConfig config,
		VelocityTemplateRenderer renderer,
		VelocityPlayerDisplayFormat playerDisplayFormat,
		ServerDisplayResolver serverDisplayResolver,
		DiscordBridgeGateway discordBridge
	) {
		this.proxyServer = proxyServer;
		this.logger = logger.scope("Router");
		this.bus = bus;
		this.config = config;
		this.renderer = renderer;
		this.playerDisplayFormat = playerDisplayFormat;
		this.serverDisplayResolver = serverDisplayResolver;
		this.discordBridge = discordBridge;
		this.contextByPlayer = new ConcurrentHashMap<>();
		this.lastReplyByPlayer = new ConcurrentHashMap<>();
		this.mutedPlayers = new ConcurrentHashMap<>();
		this.spySubscriptions = new ConcurrentHashMap<>();
		this.rateLimitLastMessageAt = new ConcurrentHashMap<>();
		this.rateLimitWindows = new ConcurrentHashMap<>();
		this.pokeStreaks = new ConcurrentHashMap<>();
		this.lastKnownServerByPlayer = new ConcurrentHashMap<>();
		this.playerSessionStartedAt = new ConcurrentHashMap<>();
		this.pendingSelfPresenceByPlayer = new ConcurrentHashMap<>();
		this.seenPlayers = ConcurrentHashMap.newKeySet();
		this.seenPlayersOrder = new ArrayDeque<>();
		this.recentDiscordOutboundFingerprints = new ConcurrentHashMap<>();
		this.recentPresenceFingerprints = new ConcurrentHashMap<>();
	}

	public void registerChannels() {
		bus.registerIncoming(MessengerChannels.COMMAND, context -> {
			MessengerCommandRequest request = MessengerCommandRequest.readFrom(context.reader());

			if (request.protocolVersion() != MessengerCommandRequest.CURRENT_PROTOCOL) {
				logger.warn("Bỏ qua messenger command giao thức v" + request.protocolVersion() + " từ " + request.senderServer()
					+ " (proxy nói v" + MessengerCommandRequest.CURRENT_PROTOCOL + "); cập nhật luna-messenger trên backend đó.");
				return PluginMessageDispatchResult.HANDLED;
			}

			handle(request);
			return PluginMessageDispatchResult.HANDLED;
		});
		bus.registerOutgoing(MessengerChannels.RESULT);
		bus.registerOutgoing(MessengerChannels.PRESENCE);
	}

	public void close() {
		bus.unregisterIncoming(MessengerChannels.COMMAND);
		bus.unregisterOutgoing(MessengerChannels.RESULT);
		bus.unregisterOutgoing(MessengerChannels.PRESENCE);
		contextByPlayer.clear();
		lastReplyByPlayer.clear();
		mutedPlayers.clear();
		spySubscriptions.clear();
		rateLimitLastMessageAt.clear();
		rateLimitWindows.clear();
		pokeStreaks.clear();
		lastKnownServerByPlayer.clear();
		playerSessionStartedAt.clear();
		pendingSelfPresenceByPlayer.clear();
		seenPlayers.clear();
		seenPlayersOrder.clear();
		recentDiscordOutboundFingerprints.clear();
		recentPresenceFingerprints.clear();
	}

	public void flushPendingSelfPresence(Player player) {
		if (player == null) {
			return;
		}

		String pending = pendingSelfPresenceByPlayer.remove(player.getUniqueId());
		if (pending == null || pending.isBlank()) {
			return;
		}

		sendResult(player, MessengerResultType.NETWORK_CHAT, pending, null);
	}

	public PersistentState snapshotPersistentState() {
		Map<UUID, PersistedContext> contexts = new HashMap<>();
		for (Map.Entry<UUID, MessagingContext> entry : contextByPlayer.entrySet()) {
			MessagingContext context = entry.getValue();
			if (context == null) {
				continue;
			}
			contexts.put(entry.getKey(), new PersistedContext(context.type().name(), context.directTargetId(), context.directTargetName()));
		}

		Map<UUID, UUID> replies = new HashMap<>(lastReplyByPlayer);
		Map<UUID, PersistedMute> mutes = new HashMap<>();
		for (Map.Entry<UUID, MuteRecord> entry : mutedPlayers.entrySet()) {
			MuteRecord mute = entry.getValue();
			mutes.put(entry.getKey(), new PersistedMute(mute.actor(), mute.reason(), mute.mutedAtEpochMs(), mute.expiresAtEpochMs()));
		}

		return new PersistentState(contexts, replies, mutes, Set.copyOf(seenPlayers));
	}

	public void restorePersistentState(PersistentState state) {
		if (state == null) {
			return;
		}

		contextByPlayer.clear();
		for (Map.Entry<UUID, PersistedContext> entry : state.contexts().entrySet()) {
			PersistedContext context = entry.getValue();
			if (context == null || context.type() == null || context.type().isBlank()) {
				continue;
			}

			try {
				MessagingContextType contextType = MessagingContextType.byName(context.type());
				MessagingContext restoredContext = switch (contextType) {
					case NETWORK -> MessagingContext.network();
					case SERVER -> MessagingContext.server();
					case DIRECT -> {
						if (context.directTargetId() == null) {
							yield null;
						}
						yield MessagingContext.direct(context.directTargetId(), context.directTargetName());
					}
				};

				if (restoredContext != null) {
					contextByPlayer.put(entry.getKey(), restoredContext);
				}
			} catch (Exception ignored) {
			}
		}

		lastReplyByPlayer.clear();
		lastReplyByPlayer.putAll(state.lastReplyByPlayer());

		mutedPlayers.clear();
		long now = System.currentTimeMillis();
		for (Map.Entry<UUID, PersistedMute> entry : state.mutedPlayers().entrySet()) {
			PersistedMute mute = entry.getValue();
			if (mute == null) {
				continue;
			}
			if (mute.expiresAtEpochMs() != null && mute.expiresAtEpochMs() <= now) {
				continue;
			}
			mutedPlayers.put(entry.getKey(), new MuteRecord(mute.actor(), mute.reason(), mute.mutedAtEpochMs(), mute.expiresAtEpochMs()));
		}

		seenPlayers.clear();
		seenPlayers.addAll(state.seenPlayers());
		seenPlayersOrder.clear();
		seenPlayersOrder.addAll(seenPlayers);
		trimSeenPlayers();
	}

	private boolean markSeenAndCheckFirstJoin(UUID playerId) {
		if (!seenPlayers.add(playerId)) {
			return false;
		}

		seenPlayersOrder.addLast(playerId);
		trimSeenPlayers();
		return true;
	}

	private void trimSeenPlayers() {
		while (seenPlayers.size() > MAX_SEEN_PLAYERS) {
			UUID oldest = seenPlayersOrder.pollFirst();
			if (oldest == null) {
				break;
			}

			seenPlayers.remove(oldest);
		}
	}

	/**
	 * The channel a player's next chat line goes to, in LunaCore's terms: what the
	 * player directory records beside each line and the console shows. A player who
	 * never switched has no entry and talks in the network channel, which is read
	 * here without creating that entry.
	 */
	public VelocityChatChannels.Channel channelOf(Player player) {
		MessagingContext context = contextByPlayer.get(player.getUniqueId());
		String serverName = player.getCurrentServer()
			.map(connection -> connection.getServerInfo().getName())
			.orElse("");
		boolean isolated = config.isIsolated(serverName);

		if (context == null || context.type() == MessagingContextType.NETWORK) {
			return new VelocityChatChannels.Channel(VelocityChatChannels.NETWORK, null, null, isolated);
		}

		if (context.type() == MessagingContextType.SERVER) {
			return new VelocityChatChannels.Channel(VelocityChatChannels.SERVER, null, null, isolated);
		}

		return new VelocityChatChannels.Channel(
			VelocityChatChannels.DIRECT,
			context.directTargetId(),
			context.directTargetName(),
			isolated
		);
	}

	/**
	 * Put a player in a channel on an administrator's word (the console's "set
	 * chat channel") and tell them, since their next message would otherwise go
	 * somewhere they did not choose without a hint. Setting the channel they are
	 * already in changes nothing and says nothing.
	 */
	public VelocityChatChannels.Change forceChannel(Player player, String type, Player target, String actor) {
		VelocityChatChannels.Channel previous = channelOf(player);
		MessagingContext next;
		String notice;

		switch (VelocityChatChannels.normalizeType(type)) {
			case VelocityChatChannels.NETWORK -> {
				next = MessagingContext.network();
				notice = "<yellow>ℹ Quản trị viên đã chuyển bạn sang kênh <white>mạng</white>.</yellow>";
			}
			case VelocityChatChannels.SERVER -> {
				next = MessagingContext.server();
				notice = "<yellow>ℹ Quản trị viên đã chuyển bạn sang kênh <white>máy chủ</white>.</yellow>";
			}
			case VelocityChatChannels.DIRECT -> {
				if (target == null) {
					return new VelocityChatChannels.Change("a direct channel needs a connected target", previous, previous);
				}

				if (target.getUniqueId().equals(player.getUniqueId())) {
					return new VelocityChatChannels.Change("a player cannot be in a direct channel with themselves", previous, previous);
				}

				next = MessagingContext.direct(target.getUniqueId(), target.getUsername());
				notice = "<yellow>ℹ Quản trị viên đã chuyển bạn sang nhắn tin trực tiếp với <white>"
					+ escape(target.getUsername()) + "</white>.</yellow>";
			}
			default -> {
				return new VelocityChatChannels.Change("unknown chat channel: " + type, previous, previous);
			}
		}

		contextByPlayer.put(player.getUniqueId(), next);

		VelocityChatChannels.Channel current = channelOf(player);
		VelocityChatChannels.Change change = new VelocityChatChannels.Change(null, previous, current);

		if (change.changed()) {
			sendInfo(player, notice);
			logger.audit("CHANNEL " + player.getUsername() + " " + previous.type() + " -> " + current.type()
				+ (target == null ? "" : " (" + target.getUsername() + ")") + " bởi " + actor);
		}

		return change;
	}

	/**
	 * Hand every network chat line (players and inbound Discord) to an observer
	 * as plain data, which is how the chat bridge streams chat out. Server and
	 * direct channels are never observed: the bridge only takes part in the
	 * network channel. The observer runs on the routing
	 * thread, so it must only enqueue.
	 */
	public void observeChat(Consumer<Map<String, Object>> observer) {
		this.chatObserver = observer;
	}

	public void reloadRuntime(VelocityMessengerConfig newConfig, DiscordBridgeGateway newDiscordBridge) {
		this.config = newConfig;
		this.discordBridge = newDiscordBridge;
		pushShareConfigToAll();
		logger.audit("Đã cập nhật runtime config cho Messenger router.");
	}

	public void publishPresenceSnapshot() {
		for (Player player : proxyServer.getAllPlayers()) {
			String serverName = player.getCurrentServer()
				.map(connection -> connection.getServerInfo().getName())
				.orElse("");
			lastKnownServerByPlayer.put(player.getUniqueId(), serverName);
			playerSessionStartedAt.putIfAbsent(player.getUniqueId(), System.currentTimeMillis());
			sendPresenceUpdate(new MessengerPresenceMessage(
				MessengerPresenceMessage.CURRENT_PROTOCOL,
				MessengerPresenceType.JOIN,
				player.getUniqueId(),
				player.getUsername(),
				"",
				serverName,
				false
			));
		}
	}

	private void handle(MessengerCommandRequest request) {
		Player sender = proxyServer.getPlayer(request.senderId()).orElse(null);
		if (sender == null) {
			return;
		}

		UUID correlationId = request.requestId();
		logger.audit("RX command=" + request.commandType().name() + " reqId=" + correlationId + " sender=" + sender.getUsername());

		switch (request.commandType()) {
			case SWITCH_NETWORK -> {
				if (hasText(request.argument())) {
					routeOnce(sender, MessagingContextType.NETWORK, request.argument(), request.resolvedValues(), correlationId);
					return;
				}

				contextByPlayer.put(sender.getUniqueId(), MessagingContext.network());
				sendInfo(sender, "<green>✔ Đã chuyển sang kênh <white>mạng</white>.</green>", correlationId);
			}
			case SWITCH_SERVER -> {
				if (hasText(request.argument())) {
					routeOnce(sender, MessagingContextType.SERVER, request.argument(), request.resolvedValues(), correlationId);
					return;
				}

				contextByPlayer.put(sender.getUniqueId(), MessagingContext.server());
				sendInfo(sender, "<green>✔ Đã chuyển sang kênh <white>máy chủ</white>.</green>", correlationId);
			}
			case SWITCH_DIRECT -> handleSwitchDirect(sender, request.argument(), correlationId);
			case SEND_DIRECT -> handleSendDirect(sender, request.argument(), request.resolvedValues(), correlationId);
			case SEND_POKE -> handlePoke(sender, request.resolvedValues(), correlationId);
			case SEND_CHAT -> routeChat(sender, request.argument(), request.resolvedValues(), correlationId);
			case SEND_REPLY -> handleReply(sender, request.argument(), request.resolvedValues(), correlationId);
			case SEND_DEATH -> handleDeath(sender, request.argument(), request.resolvedValues());
		}
	}

	/**
	 * Announce a death to the Discord channels.
	 *
	 * Discord only, on purpose: the backend has already printed the sentence to
	 * everyone who was there to see it, and echoing it to the network channel too
	 * would show it twice to exactly those players.
	 *
	 * Not rate limited and not mute-checked either, unlike everything above it in
	 * the switch. Those guard what a player *chose* to send; a death is something
	 * that happened to them, and silencing it because they died twice in a minute
	 * would drop the announcement people most want to see. `isSilentBroadcastSender`
	 * still applies, because that is a deliberate "hide this player" setting.
	 */
	private void handleDeath(Player sender, String deathMessage, Map<String, String> resolvedValues) {
		if (deathMessage == null || deathMessage.isBlank()) {
			return;
		}

		if (isSilentBroadcastSender(sender)) {
			return;
		}

		String serverName = sender.getCurrentServer()
			.map(connection -> connection.getServerInfo().getName())
			.orElse("");

		if (config.isIsolated(serverName)) {
			return;
		}

		publishDiscord(config.discord().deathMessage(), Map.of(
			"sender_name", sender.getUsername(),
			"server_name", serverName,
			"server_display", normalizeDiscordDisplayToken(serverDisplay(serverName)),
			"server_color", serverColor(serverName),
			"channel_name", config.discord().networkChannelName(),
			"player_avatar_url", resolveAvatarUrl(sender, resolvedValues),
			"message", deathMessage
		), resolvedValues, sender, DiscordOutboundMessage.DispatchType.BROADCAST);
	}

	private void handlePoke(Player sender, Map<String, String> resolvedValues, UUID correlationId) {
		if (checkRateLimit(sender, correlationId)) {
			return;
		}

		if (checkMuted(sender, correlationId)) {
			return;
		}

		String targetName = resolvedValues.getOrDefault("target_name", "").trim();
		if (targetName.isEmpty()) {
			sendError(sender, "<red>❌ Không tìm thấy người chơi để chọc.</red>", correlationId);
			return;
		}

		Player target = proxyServer.getPlayer(targetName).orElse(null);
		if (target == null) {
			sendError(sender, "<red>❌ Không tìm thấy người chơi <white>" + escape(targetName) + "</white>.</red>", correlationId);
			return;
		}

		if (target.getUniqueId().equals(sender.getUniqueId())) {
			sendError(sender, "<yellow>ℹ Bạn không thể tự chọc chính mình.</yellow>", correlationId);
			return;
		}

		int streak = nextPokeStreak(sender.getUniqueId(), target.getUniqueId());
		sendInfo(sender, pokeSenderMessage(target.getUsername(), streak), correlationId);
		sendResult(target, MessengerResultType.POKE_ALERT, pokeTargetMessage(sender.getUsername(), streak), null, pokeReceiverMetadata(streak));
		logger.audit("POKE " + sender.getUsername() + " -> " + target.getUsername() + " streak=" + streak);
	}

	private int nextPokeStreak(UUID senderId, UUID targetId) {
		long now = System.currentTimeMillis();
		pokeStreaks.entrySet().removeIf(entry -> now - entry.getValue().lastPokeAtEpochMs() > (POKE_STREAK_WINDOW_MS * 2));

		PokeStreakKey key = new PokeStreakKey(senderId, targetId);
		PokeStreakState existing = pokeStreaks.get(key);
		if (existing == null || now - existing.lastPokeAtEpochMs() > POKE_STREAK_WINDOW_MS) {
			pokeStreaks.put(key, new PokeStreakState(1, now));
			return 1;
		}

		int next = existing.streak() + 1;
		pokeStreaks.put(key, new PokeStreakState(next, now));
		return next;
	}

	private Map<String, String> pokeReceiverMetadata(int streak) {
		String soundKey;
		float pitch;
		switch (streakTier(streak)) {
			case 1 -> {
				soundKey = "minecraft:entity.experience_orb.pickup";
				pitch = 1.2f;
			}
			case 2 -> {
				soundKey = "minecraft:block.note_block.pling";
				pitch = 1.25f;
			}
			case 3 -> {
				soundKey = "minecraft:entity.player.levelup";
				pitch = 1.0f;
			}
			default -> {
				soundKey = "minecraft:entity.firework_rocket.twinkle";
				pitch = 0.95f;
			}
		}

		return Map.of(
			"poke.sound", soundKey,
			"poke.pitch", Float.toString(pitch),
			"poke.volume", "1.0"
		);
	}

	private int streakTier(int streak) {
		if (streak <= 1) {
			return 1;
		}
		if (streak <= 4) {
			return 2;
		}
		if (streak <= 8) {
			return 3;
		}
		return 4;
	}

	private String pokeSenderMessage(String targetName, int streak) {
		String escaped = escape(targetName);
		int tier = streakTier(streak);
		if (tier == 1) {
			return "<green>✔ Bạn đã chọc <white>" + escaped + "</white> <gray>( •̀ᴗ•́ )و</gray></green>";
		}
		if (tier == 2) {
			return "<aqua>⚡ Combo chọc x" + streak + " vào <white>" + escaped + "</white>!</aqua>";
		}
		if (tier == 3) {
			return "<gold>🔥 Chuỗi chọc x" + streak + "! <white>" + escaped + "</white> chắc chắn đã để ý bạn.</gold>";
		}

		return "<red>💥 MEGA CHỌC x" + streak + " vào <white>" + escaped + "</white>! <yellow>Bạn đang không thể bị cản lại!</yellow></red>";
	}

	private String pokeTargetMessage(String senderName, int streak) {
		String escaped = escape(senderName);
		int tier = streakTier(streak);
		if (tier == 1) {
			return "<gold>👉 <white>" + escaped + "</white> vừa chọc bạn!</gold>";
		}
		if (tier == 2) {
			return "<yellow>👉 <white>" + escaped + "</white> spam chọc x" + streak + "! Não bạn rung nhẹ rồi.</yellow>";
		}
		if (tier == 3) {
			return "<gold>⚠ <white>" + escaped + "</white> combo x" + streak + "! Bạn mở khóa danh hiệu bao cát dễ thương.</gold>";
		}

		return "<red>🚨 <white>" + escaped + "</white> MEGA CHỌC x" + streak + "! Về kể lại không ai tin luôn á.</red>";
	}

	private void handleSendDirect(Player sender, String message, Map<String, String> resolvedValues, UUID correlationId) {
		if (checkRateLimit(sender, correlationId)) {
			return;
		}

		if (checkMuted(sender, correlationId)) {
			return;
		}

		String targetName = resolvedValues.getOrDefault("target_name", "").trim();
		if (targetName.isEmpty()) {
			sendError(sender, "<red>❌ Không tìm thấy người chơi để nhắn trực tiếp.</red>", correlationId);
			return;
		}

		Player target = proxyServer.getPlayer(targetName).orElse(null);
		if (target == null) {
			sendError(sender, "<red>❌ Không tìm thấy người chơi <white>" + escape(targetName) + "</white>.</red>", correlationId);
			return;
		}

		sendDirect(sender, target, message, resolvedValues, correlationId, false);
	}

	private void handleSwitchDirect(Player sender, String targetName, UUID correlationId) {
		Player target = proxyServer.getPlayer(targetName).orElse(null);
		if (target == null) {
			sendError(sender, "<red>❌ Không tìm thấy người chơi <white>" + escape(targetName) + "</white>.</red>", correlationId);
			return;
		}

		contextByPlayer.put(sender.getUniqueId(), MessagingContext.direct(target.getUniqueId(), target.getUsername()));
		sendInfo(sender, "<green>✔ Đã chuyển sang nhắn tin trực tiếp với <white>" + escape(target.getUsername()) + "</white>.</green>", correlationId);
	}

	private void handleReply(Player sender, String message, Map<String, String> resolvedValues, UUID correlationId) {
		if (checkRateLimit(sender, correlationId)) {
			return;
		}

		if (checkMuted(sender, correlationId)) {
			return;
		}

		UUID targetId = lastReplyByPlayer.get(sender.getUniqueId());
		if (targetId == null) {
			sendError(sender, "<red>❌ Bạn chưa có người để trả lời gần nhất.</red>", correlationId);
			return;
		}

		Player target = proxyServer.getPlayer(targetId).orElse(null);
		if (target == null) {
			sendError(sender, "<red>❌ Người chơi đã thoát khỏi mạng.</red>", correlationId);
			return;
		}

		sendDirect(sender, target, message, resolvedValues, correlationId, true);
	}

	private static boolean hasText(String value) {
		return value != null && !value.isBlank();
	}

	/**
	 * `/nw <message>` and `/sv <message>`: one message to that channel, with the
	 * same rate limit and mute checks as chat, and the player's channel untouched.
	 */
	private void routeOnce(Player sender, MessagingContextType channel, String message, Map<String, String> resolvedValues, UUID correlationId) {
		if (checkRateLimit(sender, correlationId)) {
			return;
		}

		if (checkMuted(sender, correlationId)) {
			return;
		}

		if (channel == MessagingContextType.SERVER) {
			routeServer(sender, message.trim(), resolvedValues, correlationId);
			return;
		}

		routeNetwork(sender, message.trim(), resolvedValues, correlationId);
	}

	private void routeChat(Player sender, String message, Map<String, String> resolvedValues, UUID correlationId) {
		if (checkRateLimit(sender, correlationId)) {
			return;
		}

		if (checkMuted(sender, correlationId)) {
			return;
		}

		MessagingContext context = contextByPlayer.computeIfAbsent(sender.getUniqueId(), ignored -> MessagingContext.network());
		if (context.type() == MessagingContextType.SERVER) {
			routeServer(sender, message, resolvedValues, correlationId);
			return;
		}
		if (context.type() == MessagingContextType.DIRECT) {
			Player target = context.directTargetId() == null ? null : proxyServer.getPlayer(context.directTargetId()).orElse(null);
			if (target == null) {
				contextByPlayer.put(sender.getUniqueId(), MessagingContext.network());
				sendError(sender, "<red>❌ Người chơi trong kênh trực tiếp không còn online.</red>", correlationId);
				sendInfo(sender, "<yellow>ℹ Đã tự động chuyển bạn về kênh <white>mạng</white>.</yellow>", correlationId);
				return;
			}
			sendDirect(sender, target, message, resolvedValues, correlationId, false);
			return;
		}
		routeNetwork(sender, message, resolvedValues, correlationId);
	}

	private void routeNetwork(Player sender, String message, Map<String, String> resolvedValues, UUID correlationId) {
		String serverName = sender.getCurrentServer().map(connection -> connection.getServerInfo().getName()).orElse("");
		String serverDisplay = serverDisplay(serverName);
		String serverColor = serverColor(serverName);
		String senderPrefix = resolvePresencePlayerPrefix(sender);
		String senderDisplay = resolvePlayerDisplay(sender, senderPrefix, sender.getUsername(), resolvedValues);
		String chatDisplay = ChatShareService.wrapPlayerName(config.share(), sender, senderDisplay, resolvedValues, this::legacyToMini);
		VelocityMessengerConfig.FormatProfile profile = config.profileForServer(serverName);
		String channelName = config.discord().networkChannelName();
		String avatarUrl = resolveAvatarUrl(sender, resolvedValues);
		boolean isolated = config.isIsolated(serverName);
		List<Player> recipients = networkAudience(serverName);
		MentionProcessing mention = processMentions(sender, message, recipients);
		Map<String, String> internalValues = Map.of(
			"sender_name", sender.getUsername(),
			"server_name", serverName,
			"server_display", serverDisplay,
			"channel_name", channelName,
			"player_avatar_url", avatarUrl,
			"server_color", serverColor
		);
		Map<String, String> latePlaceholders = withLegacyLunaAudienceValues(sender, Map.of(
			"server_display", serverDisplay,
			"player_prefix", senderPrefix,
			"player_display", chatDisplay,
			"sender_display", chatDisplay,
			"receiver_display", ""
		));
		String rendered = renderPlayerMessage(profile.networkFormat(), mention.renderedMessage(), internalValues, resolvedValues, sender, latePlaceholders);
		for (Player player : recipients) {
			sendResult(player, MessengerResultType.NETWORK_CHAT, rendered, correlationId);
			notifyMentionTarget(sender.getUsername(), player, mention.mentionedById());
		}
		if (isolated) {
			// a server with its own chat: nothing leaves it, not even to Discord or the AI bridge
			logger.audit("CHAT[NETWORK:" + serverName + "] " + toConsoleText(rendered));
			return;
		}

		logger.audit("CHAT[NETWORK] " + toConsoleText(rendered));
		String plainMessage = ChatShareService.prepare(config.share(), sender, message, resolvedValues, this::legacyToMini).plain();
		observePlayerChat(sender, serverName, serverDisplay, senderPrefix, senderDisplay, plainMessage, resolvedValues, recipients, correlationId);

		// Chỉ tin nhắn network mới được bridge ra Discord.
		Map<String, String> outboundInternalValues = Map.of(
			"sender_name", sender.getUsername(),
			"server_name", serverName,
			"server_display", normalizeDiscordDisplayToken(serverDisplay),
			"channel_name", channelName,
			"player_avatar_url", avatarUrl,
			"message", Formatters.stripFormats(plainMessage),
			"server_color", serverColor
		);
		String outbound = renderWithStack(profile.discordOutboundNetworkFormat(), outboundInternalValues, resolvedValues, sender);
		Map<String, String> discordInternalValues = new HashMap<>(outboundInternalValues);
		discordInternalValues.put("discord_content", outbound);
		publishDiscord(config.discord().networkMessage(), discordInternalValues, resolvedValues, sender,
			DiscordOutboundMessage.DispatchType.PLAYER_CHAT);
	}

	/**
	 * Who hears a network message sent from `serverName` ("" for Discord or the AI bot):
	 * an isolated server hears only itself, and everyone else never hears an isolated one.
	 */
	public List<Player> networkAudience(String serverName) {
		boolean fromIsolated = config.isIsolated(serverName);
		List<Player> audience = new java.util.ArrayList<>();
		for (Player player : proxyServer.getAllPlayers()) {
			String viewerServer = player.getCurrentServer().map(connection -> connection.getServerInfo().getName()).orElse("");
			if (fromIsolated ? viewerServer.equalsIgnoreCase(serverName) : !config.isIsolated(viewerServer)) {
				audience.add(player);
			}
		}
		return audience;
	}

	public boolean isIsolatedServer(String serverName) {
		return config.isIsolated(serverName);
	}

	private void routeServer(Player sender, String message, Map<String, String> resolvedValues, UUID correlationId) {
		ServerConnection senderServer = sender.getCurrentServer().orElse(null);
		if (senderServer == null) {
			sendError(sender, "<red>❌ Không thể xác định máy chủ hiện tại.</red>", correlationId);
			return;
		}

		String serverName = senderServer.getServerInfo().getName();
		String serverDisplay = serverDisplay(serverName);
		String serverColor = serverColor(serverName);
		String senderPrefix = resolvePresencePlayerPrefix(sender);
		String senderDisplay = resolvePlayerDisplay(sender, senderPrefix, sender.getUsername(), resolvedValues);
		String chatDisplay = ChatShareService.wrapPlayerName(config.share(), sender, senderDisplay, resolvedValues, this::legacyToMini);
		VelocityMessengerConfig.FormatProfile profile = config.profileForServer(serverName);
		List<Player> recipients = new java.util.ArrayList<>();
		for (Player player : proxyServer.getAllPlayers()) {
			ServerConnection viewerServer = player.getCurrentServer().orElse(null);
			if (viewerServer == null) {
				continue;
			}
			if (viewerServer.getServerInfo().getName().equals(serverName)) {
				recipients.add(player);
			}
		}

		MentionProcessing mention = processMentions(sender, message, recipients);
		Map<String, String> latePlaceholders = withLegacyLunaAudienceValues(sender, Map.of(
			"server_display", serverDisplay,
			"player_prefix", senderPrefix,
			"player_display", chatDisplay,
			"sender_display", chatDisplay,
			"receiver_display", ""
		));
		String rendered = renderPlayerMessage(profile.serverFormat(), mention.renderedMessage(), Map.of(
			"sender_name", sender.getUsername(),
			"server_name", serverName,
			"server_display", serverDisplay,
			"channel_name", "server",
			"player_avatar_url", resolveAvatarUrl(sender, resolvedValues),
			"server_color", serverColor
		), resolvedValues, sender, latePlaceholders);
		for (Player player : recipients) {
			sendResult(player, MessengerResultType.SERVER_CHAT, rendered, correlationId);
			notifyMentionTarget(sender.getUsername(), player, mention.mentionedById());
		}
		logger.audit("CHAT[SERVER:" + serverName + "] " + toConsoleText(rendered));
	}

	private void sendDirect(Player sender, Player target, String message, Map<String, String> resolvedValues, UUID correlationId, boolean replyMode) {
		String senderServer = sender.getCurrentServer().map(connection -> connection.getServerInfo().getName()).orElse("");
		String senderServerDisplay = serverDisplay(senderServer);
		String senderServerColor = serverColor(senderServer);
		String senderPrefix = resolvePresencePlayerPrefix(sender);
		String targetPrefix = resolvePresencePlayerPrefix(target);
		String senderDisplay = resolvePlayerDisplay(sender, senderPrefix, sender.getUsername(), resolvedValues);
		String chatDisplay = ChatShareService.wrapPlayerName(config.share(), sender, senderDisplay, resolvedValues, this::legacyToMini);
		String targetDisplay = resolvePlayerDisplay(target, targetPrefix, target.getUsername(), resolvedValues);
		String senderDisplayName = sender.getUsername();
		String targetDisplayName = target.getUsername();
		VelocityMessengerConfig.FormatProfile profile = config.profileForServer(senderServer);
		String toSenderTemplate = replyMode ? profile.replyToSenderFormat() : profile.directToSenderFormat();
		String toReceiverTemplate = replyMode ? profile.replyToReceiverFormat() : profile.directToReceiverFormat();
		String toSender = renderPlayerMessage(toSenderTemplate, message, Map.ofEntries(
			Map.entry("sender_name", sender.getUsername()),
			Map.entry("target_name", target.getUsername()),
			Map.entry("sender_player_name", sender.getUsername()),
			Map.entry("receiver_player_name", target.getUsername()),
			Map.entry("sender_player_displayname", senderDisplayName),
			Map.entry("receiver_player_displayname", targetDisplayName),
			Map.entry("server_name", senderServer),
			Map.entry("server_display", senderServerDisplay),
			Map.entry("channel_name", "direct"),
			Map.entry("player_avatar_url", resolveAvatarUrl(sender, resolvedValues)),
			Map.entry("server_color", senderServerColor)
		), resolvedValues, sender, Map.of(
			"server_display", senderServerDisplay,
			"player_prefix", senderPrefix,
			"sender_prefix", senderPrefix,
			"target_prefix", targetPrefix,
			"receiver_prefix", targetPrefix,
			"player_display", senderDisplay,
			"sender_display", senderDisplay,
			"receiver_display", targetDisplay
		));
		String toTarget = renderPlayerMessage(toReceiverTemplate, message, Map.ofEntries(
			Map.entry("sender_name", sender.getUsername()),
			Map.entry("target_name", target.getUsername()),
			Map.entry("sender_player_name", sender.getUsername()),
			Map.entry("receiver_player_name", target.getUsername()),
			Map.entry("sender_player_displayname", senderDisplayName),
			Map.entry("receiver_player_displayname", targetDisplayName),
			Map.entry("server_name", senderServer),
			Map.entry("server_display", senderServerDisplay),
			Map.entry("channel_name", "direct"),
			Map.entry("player_avatar_url", resolveAvatarUrl(target, resolvedValues)),
			Map.entry("server_color", senderServerColor)
		), resolvedValues, sender, Map.of(
			"server_display", senderServerDisplay,
			"player_prefix", senderPrefix,
			"sender_prefix", senderPrefix,
			"target_prefix", targetPrefix,
			"receiver_prefix", targetPrefix,
			"player_display", targetDisplay,
			"sender_display", senderDisplay,
			"receiver_display", targetDisplay
		));
		sendResult(sender, MessengerResultType.DIRECT_ECHO, toSender, correlationId);
		sendResult(target, MessengerResultType.DIRECT_CHAT, toTarget, correlationId);
		notifySpy(sender, target, message, senderDisplay, targetDisplay, replyMode);
		logger.audit("CHAT[DIRECT] " + sender.getUsername() + " -> " + target.getUsername() + ": " + toConsoleText(toSender));
		lastReplyByPlayer.put(sender.getUniqueId(), target.getUniqueId());
		lastReplyByPlayer.put(target.getUniqueId(), sender.getUniqueId());
	}

	private void notifySpy(Player sender, Player receiver, String rawMessage, String senderDisplay, String receiverDisplay, boolean replyMode) {
		if (spySubscriptions.isEmpty()) {
			return;
		}

		String messageMini = legacyToMini(rawMessage);
		for (Map.Entry<UUID, SpySubscription> entry : spySubscriptions.entrySet()) {
			UUID watcherId = entry.getKey();
			SpySubscription subscription = entry.getValue();
			if (subscription == null) {
				continue;
			}

			if (!subscription.matches(sender.getUniqueId(), receiver.getUniqueId())) {
				continue;
			}

			Player watcher = proxyServer.getPlayer(watcherId).orElse(null);
			if (watcher == null) {
				spySubscriptions.remove(watcherId, subscription);
				continue;
			}

			String modeText = replyMode ? "REPLY" : "DM";
			watcher.sendRichMessage(
				"<gray>[<yellow>SPY</yellow>]</gray> <gray>[" + modeText + "]</gray> "
					+ senderDisplay + " <gray>-></gray> " + receiverDisplay + "<gray>:</gray> <white>" + messageMini + "</white>"
			);
		}
	}

	public void routeInboundDiscordMessage(DiscordInboundMessage inboundMessage) {
		if (inboundMessage == null) {
			return;
		}

		String source = inboundMessage.source() == null ? "discord" : inboundMessage.source();
		String authorName = inboundMessage.authorName() == null ? "Discord" : inboundMessage.authorName();
		String authorUsername = inboundMessage.authorUsername() == null || inboundMessage.authorUsername().isBlank()
			? authorName
			: inboundMessage.authorUsername();
		String authorNickname = inboundMessage.authorNickname() == null || inboundMessage.authorNickname().isBlank()
			? authorName
			: inboundMessage.authorNickname();
		String message = inboundMessage.message() == null ? "" : inboundMessage.message();
		if (shouldDropInboundDiscordLoop(authorName, message, source)) {
			logger.audit("Bỏ qua Discord inbound do anti-loop: source=" + source + ", author=" + authorName);
			return;
		}

		// Discord -> network mặc định theo yêu cầu.
		VelocityMessengerConfig.FormatProfile profile = config.profileForServer("");
		String channelName = config.discord().networkChannelName();
		String serverColor = serverColor("");
		String serverDisplay = serverDisplay("");
		String rendered = renderWithStack(profile.discordInboundNetworkFormat(), Map.ofEntries(
			Map.entry("discord_author", authorName),
			Map.entry("user_name", authorName),
			Map.entry("user_username", authorUsername),
			Map.entry("user_nickname", authorNickname),
			Map.entry("server_name", "proxy"),
			Map.entry("server_display", Formatters.stripFormats(serverDisplay)),
			Map.entry("channel_name", channelName),
			Map.entry("message", message),
			Map.entry("server_color", serverColor),
			Map.entry("discord_source", source),
			Map.entry("discord_message_id", inboundMessage.messageId() == null ? "" : inboundMessage.messageId()),
			Map.entry("discord_author_id", inboundMessage.authorId() == null ? "" : inboundMessage.authorId())
		), Map.of(), null);
		for (Player player : networkAudience("")) {
			sendResult(player, MessengerResultType.NETWORK_CHAT, rendered, null);
		}

		observeDiscordChat(inboundMessage, authorName, authorUsername, authorNickname, message);
	}

	public void handlePlayerJoin(Player player, String connectedServerName) {
		boolean firstJoin = markSeenAndCheckFirstJoin(player.getUniqueId());
		String serverName = (connectedServerName == null || connectedServerName.isBlank())
			? player.getCurrentServer().map(connection -> connection.getServerInfo().getName()).orElse("proxy")
			: connectedServerName;
		lastKnownServerByPlayer.put(player.getUniqueId(), serverName);
		playerSessionStartedAt.put(player.getUniqueId(), System.currentTimeMillis());
		sendPresenceUpdate(new MessengerPresenceMessage(
			MessengerPresenceMessage.CURRENT_PROTOCOL,
			firstJoin ? MessengerPresenceType.FIRST_JOIN : MessengerPresenceType.JOIN,
			player.getUniqueId(),
			player.getUsername(),
			"",
			serverName,
			firstJoin
		));

		String serverColor = serverColor(serverName);
		VelocityMessengerConfig.FormatProfile profile = config.profileForServer(serverName);
		String playerPrefix = resolvePresencePlayerPrefix(player);
		String playerDisplay = resolvePlayerDisplay(player, playerPrefix, player.getUsername(), Map.of());
		String serverDisplay = serverDisplay(serverName);
		String presenceMessage = firstJoin
			? player.getUsername() + " đã vào mạng lần đầu"
			: player.getUsername() + " đã vào mạng";
		Map<String, String> latePlaceholders = withLegacyLunaAudienceValues(player, Map.of(
			"player_prefix", playerPrefix,
			"server_display", serverDisplay,
			"message", presenceMessage,
			"player_display", playerDisplay,
			"sender_display", playerDisplay,
			"receiver_display", ""
		));
		String joinTemplate = firstJoin ? profile.firstJoinNetworkFormat() : profile.joinNetworkFormat();
		String joinRendered = renderWithLatePlaceholders(
			joinTemplate,
			Map.ofEntries(
				Map.entry("sender_name", player.getUsername()),
				Map.entry("player_name", player.getUsername()),
				Map.entry("displayname", player.getUsername()),
				Map.entry("server_name", serverName),
				Map.entry("server_display", Formatters.stripFormats(serverDisplay)),
				Map.entry("channel_name", config.discord().networkChannelName()),
				Map.entry("server_color", serverColor),
				Map.entry("player_avatar_url", resolveAvatarUrl(player, Map.of())),
				Map.entry("presence_type", firstJoin ? "FIRST_JOIN" : "JOIN")
			),
			Map.of(),
			player,
			latePlaceholders
		);
		boolean senderHandled = false;
		for (Player online : proxyServer.getAllPlayers()) {
			if (!canReceiveBroadcastPresence(player, online)) {
				continue;
			}

			if (online.getUniqueId().equals(player.getUniqueId())) {
				senderHandled = true;
			}

			String viewerRendered = formatPresenceForViewer(player, joinRendered);
			boolean delivered = sendResultIfConnected(online, MessengerResultType.NETWORK_CHAT, viewerRendered, null, Map.of());
			if (!delivered && online.getUniqueId().equals(player.getUniqueId())) {
				pendingSelfPresenceByPlayer.put(player.getUniqueId(), viewerRendered);
			}
		}

		if (!senderHandled) {
			String selfRendered = formatPresenceForViewer(player, joinRendered);
			boolean delivered = sendResultIfConnected(player, MessengerResultType.NETWORK_CHAT, selfRendered, null, Map.of());
			if (!delivered) {
				pendingSelfPresenceByPlayer.put(player.getUniqueId(), selfRendered);
			}
		}

		if (isSilentBroadcastSender(player)) {
			return;
		}

		publishDiscord(config.discord().joinMessage(), Map.of(
			"sender_name", player.getUsername(),
			"server_name", serverName,
			"server_display", normalizeDiscordDisplayToken(serverDisplay),
			"channel_name", config.discord().networkChannelName(),
			"server_color", serverColor,
			"player_avatar_url", resolveAvatarUrl(player, Map.of()),
			"presence_type", firstJoin ? "FIRST_JOIN" : "JOIN",
			"message", firstJoin
				? player.getUsername() + " đã vào mạng lần đầu"
				: player.getUsername() + " đã vào mạng"
		), Map.of(), player, DiscordOutboundMessage.DispatchType.BROADCAST);
	}

	public void handlePlayerLeave(Player player, String previousServerName) {
		UUID leavingId = player.getUniqueId();
		lastReplyByPlayer.remove(leavingId);
		rateLimitLastMessageAt.remove(leavingId);
		rateLimitWindows.remove(leavingId);
		recentPresenceFingerprints.remove(leavingId);
		pendingSelfPresenceByPlayer.remove(leavingId);
		long now = System.currentTimeMillis();
		Long sessionStartedAt = playerSessionStartedAt.remove(leavingId);
		String playtime = Formatters.compactDuration(Duration.ofMillis(sessionStartedAt == null ? 0L : Math.max(0L, now - sessionStartedAt)));
		lastReplyByPlayer.entrySet().removeIf(entry -> entry.getValue().equals(leavingId));
		contextByPlayer.entrySet().removeIf(entry -> {
			MessagingContext context = entry.getValue();
			return context != null && context.type() == MessagingContextType.DIRECT && leavingId.equals(context.directTargetId());
		});

		String serverName = resolveLeaveServerName(player, previousServerName);
		sendPresenceUpdate(new MessengerPresenceMessage(
			MessengerPresenceMessage.CURRENT_PROTOCOL,
			MessengerPresenceType.LEAVE,
			player.getUniqueId(),
			player.getUsername(),
			serverName,
			"",
			false
		));

		String serverColor = serverColor(serverName);
		VelocityMessengerConfig.FormatProfile profile = config.profileForServer(serverName);
		String playerPrefix = resolvePresencePlayerPrefix(player);
		String playerDisplay = resolvePlayerDisplay(player, playerPrefix, player.getUsername(), Map.of());
		String serverDisplay = serverDisplay(serverName);
		String presenceMessage = player.getUsername() + " đã rời mạng";
		Map<String, String> latePlaceholders = withLegacyLunaAudienceValues(player, Map.of(
			"player_prefix", playerPrefix,
			"server_display", serverDisplay,
			"message", presenceMessage,
			"player_playtime", playtime,
			"player_display", playerDisplay,
			"sender_display", playerDisplay,
			"receiver_display", ""
		));
		String leaveRendered = renderWithLatePlaceholders(
			profile.leaveNetworkFormat(),
			Map.ofEntries(
				Map.entry("sender_name", player.getUsername()),
				Map.entry("player_name", player.getUsername()),
				Map.entry("displayname", player.getUsername()),
				Map.entry("server_name", serverName),
				Map.entry("server_display", Formatters.stripFormats(serverDisplay)),
				Map.entry("channel_name", config.discord().networkChannelName()),
				Map.entry("server_color", serverColor),
				Map.entry("player_avatar_url", resolveAvatarUrl(player, Map.of())),
				Map.entry("player_playtime", playtime),
				Map.entry("presence_type", "LEAVE")
			),
			Map.of(),
			player,
			latePlaceholders
		);
		for (Player online : proxyServer.getAllPlayers()) {
			if (!canReceiveBroadcastPresence(player, online)) {
				continue;
			}

			String viewerRendered = formatPresenceForViewer(player, leaveRendered);
			sendResultIfConnected(online, MessengerResultType.NETWORK_CHAT, viewerRendered, null, Map.of());
		}

		if (isSilentBroadcastSender(player)) {
			lastKnownServerByPlayer.remove(leavingId);
			return;
		}

		publishDiscord(config.discord().leaveMessage(), Map.of(
			"sender_name", player.getUsername(),
			"server_name", serverName,
			"server_display", normalizeDiscordDisplayToken(serverDisplay),
			"channel_name", config.discord().networkChannelName(),
			"server_color", serverColor,
			"player_avatar_url", resolveAvatarUrl(player, Map.of()),
			"player_playtime", playtime,
			"message", player.getUsername() + " đã rời mạng"
		), Map.of(), player, DiscordOutboundMessage.DispatchType.BROADCAST);

		lastKnownServerByPlayer.remove(leavingId);
	}

	public void handleServerSwitch(Player player, String previousServerName, String currentServerName) {
		String toServerName = currentServerName == null ? "" : currentServerName.trim();
		if (toServerName.isBlank()) {
			toServerName = player.getCurrentServer().map(connection -> connection.getServerInfo().getName()).orElse("");
		}
		if (toServerName.isBlank()) {
			toServerName = lastKnownServerByPlayer.getOrDefault(player.getUniqueId(), "");
		}
		if (toServerName.isBlank()) {
			toServerName = "proxy";
		}

		String fromServerName = previousServerName == null ? "" : previousServerName.trim();
		if (!fromServerName.isBlank() && fromServerName.equalsIgnoreCase(toServerName)) {
			lastKnownServerByPlayer.put(player.getUniqueId(), toServerName);
			return;
		}

		lastKnownServerByPlayer.put(player.getUniqueId(), toServerName);
		sendPresenceUpdate(new MessengerPresenceMessage(
			MessengerPresenceMessage.CURRENT_PROTOCOL,
			MessengerPresenceType.SWAP,
			player.getUniqueId(),
			player.getUsername(),
			previousServerName,
			toServerName,
			false
		));

		String toDisplay = serverDisplay(toServerName);
		String fromDisplay = serverDisplay(previousServerName);
		String toServerColor = serverColor(toServerName);
		String playerPrefix = resolvePresencePlayerPrefix(player);
		String playerDisplay = resolvePlayerDisplay(player, playerPrefix, player.getUsername(), Map.of());
		Map<String, String> latePlaceholders = withLegacyLunaAudienceValues(player, Map.of(
			"player_prefix", playerPrefix,
			"from_display", fromDisplay,
			"to_display", toDisplay,
			"server_display", toDisplay,
			"player_display", playerDisplay,
			"sender_display", playerDisplay,
			"receiver_display", ""
		));
		VelocityMessengerConfig.FormatProfile profile = config.profileForServer(toServerName);
		if (!profile.serverSwitchEnabled()) {
			return;
		}

		String rendered = renderWithLatePlaceholders(profile.serverSwitchFormat(), Map.ofEntries(
			Map.entry("sender_name", player.getUsername()),
			Map.entry("displayname", player.getUsername()),
			Map.entry("from_server", previousServerName),
			Map.entry("to_server", toServerName),
			Map.entry("server_display", Formatters.stripFormats(toDisplay)),
			Map.entry("from", Formatters.stripFormats(fromDisplay)),
			Map.entry("to", Formatters.stripFormats(toDisplay)),
			Map.entry("from_clean", Formatters.stripFormats(fromDisplay)),
			Map.entry("to_clean", Formatters.stripFormats(toDisplay)),
			Map.entry("presence_type", "SWAP"),
			Map.entry("server_name", toServerName),
			Map.entry("server_color", toServerColor)
		), Map.of(), player, latePlaceholders);
		boolean senderHandled = false;

		for (Player online : proxyServer.getAllPlayers()) {
			if (!canReceiveBroadcastPresence(player, online)) {
				continue;
			}

			if (online.getUniqueId().equals(player.getUniqueId())) {
				senderHandled = true;
			}

			String viewerRendered = formatPresenceForViewer(player, rendered);
			boolean delivered = sendResultIfConnected(online, MessengerResultType.NETWORK_CHAT, viewerRendered, null, Map.of());
			if (!delivered && online.getUniqueId().equals(player.getUniqueId())) {
				pendingSelfPresenceByPlayer.put(player.getUniqueId(), viewerRendered);
			}
		}

		if (!senderHandled) {
			String selfRendered = formatPresenceForViewer(player, rendered);
			boolean delivered = sendResultIfConnected(player, MessengerResultType.NETWORK_CHAT, selfRendered, null, Map.of());
			if (!delivered) {
				pendingSelfPresenceByPlayer.put(player.getUniqueId(), selfRendered);
			}
		}

		if (isSilentBroadcastSender(player)) {
			logger.debug("Switch server (silenced): " + player.getUsername() + " " + previousServerName + " -> " + toServerName);
			return;
		}

		publishDiscord(config.discord().switchMessage(), Map.ofEntries(
			Map.entry("sender_name", player.getUsername()),
			Map.entry("from_server", previousServerName),
			Map.entry("to_server", toServerName),
			Map.entry("from_display", normalizeDiscordDisplayToken(fromDisplay)),
			Map.entry("to_display", normalizeDiscordDisplayToken(toDisplay)),
			Map.entry("server_name", toServerName),
			Map.entry("server_display", normalizeDiscordDisplayToken(toDisplay)),
			Map.entry("channel_name", config.discord().networkChannelName()),
			Map.entry("server_color", toServerColor),
			Map.entry("player_avatar_url", resolveAvatarUrl(player, Map.of())),
			Map.entry("presence_type", "SWAP"),
			Map.entry("message", player.getUsername() + " chuyển " + previousServerName + " -> " + toServerName)
		), Map.of(), player, DiscordOutboundMessage.DispatchType.BROADCAST);

		logger.debug("Switch server: " + player.getUsername() + " " + previousServerName + " -> " + toServerName);
	}

	private String resolveLeaveServerName(Player player, String previousServerName) {
		if (previousServerName != null && !previousServerName.isBlank()) {
			return previousServerName;
		}

		if (player != null) {
			String current = player.getCurrentServer().map(connection -> connection.getServerInfo().getName()).orElse("");
			if (!current.isBlank()) {
				return current;
			}

			String remembered = lastKnownServerByPlayer.get(player.getUniqueId());
			if (remembered != null && !remembered.isBlank()) {
				return remembered;
			}
		}

		return "proxy";
	}

	private boolean canReceiveBroadcastPresence(Player source, Player viewer) {
		if (source != null && viewer != null && source.getUniqueId().equals(viewer.getUniqueId())) {
			return true;
		}

		if (!isSilentBroadcastSender(source)) {
			return true;
		}

		return hasSilentBroadcastPermission(viewer);
	}

	private String formatPresenceForViewer(Player source, String rendered) {
		if (!isSilentBroadcastSender(source)) {
			return rendered;
		}

		String prefix = config.silentBroadcast().prefix();
		if (prefix == null || prefix.isBlank()) {
			return rendered;
		}

		return prefix + rendered;
	}

	private boolean isSilentBroadcastSender(Player player) {
		if (player == null) {
			return false;
		}

		return hasSilentBroadcastPermission(player);
	}

	private boolean hasSilentBroadcastPermission(Player player) {
		if (player == null) {
			return false;
		}

		VelocityMessengerConfig.SilentBroadcastConfig silent = config.silentBroadcast();
		if (silent == null || !silent.enabled()) {
			return false;
		}

		String permission = silent.permission();
		if (permission == null || permission.isBlank()) {
			return false;
		}

		return player.hasPermission(permission);
	}

	public ModerationResult muteByName(String actor, String targetName, String reason, Long durationMillis) {
		Player target = proxyServer.getPlayer(targetName).orElse(null);
		if (target == null) {
			return new ModerationResult(false, "<red>❌ Không tìm thấy người chơi <white>" + escape(targetName) + "</white>.</red>");
		}

		MuteRecord existing = mutedPlayers.get(target.getUniqueId());
		if (existing != null) {
			return new ModerationResult(false, "<yellow>ℹ Người chơi <white>" + escape(target.getUsername()) + "</white> đã bị mute trước đó.</yellow>");
		}

		long now = System.currentTimeMillis();
		Long expiresAt = durationMillis == null ? null : now + durationMillis;
		mutedPlayers.put(target.getUniqueId(), new MuteRecord(actor, reason, now, expiresAt));

		if (expiresAt != null) {
			long effectiveDurationMillis = durationMillis == null ? 0L : durationMillis;
			String durationText = Formatters.compactDuration(Duration.ofMillis(Math.max(0L, effectiveDurationMillis)));
			sendError(target, "<red>❌ Bạn đã bị tắt chat toàn mạng trong <white>" + durationText + "</white>. Lý do: <white>" + escape(reason) + "</white></red>");
			return new ModerationResult(true, "<green>✔ Đã mute <white>" + escape(target.getUsername()) + "</white> trong <white>" + durationText + "</white>.</green>");
		}

		sendError(target, "<red>❌ Bạn đã bị tắt chat toàn mạng. Lý do: <white>" + escape(reason) + "</white></red>");
		return new ModerationResult(true, "<green>✔ Đã mute <white>" + escape(target.getUsername()) + "</white>.</green>");
	}

	public ModerationResult unmuteByName(String actor, String targetName) {
		Player target = proxyServer.getPlayer(targetName).orElse(null);
		if (target == null) {
			return new ModerationResult(false, "<red>❌ Không tìm thấy người chơi <white>" + escape(targetName) + "</white>.</red>");
		}

		MuteRecord removed = mutedPlayers.remove(target.getUniqueId());
		if (removed == null) {
			return new ModerationResult(false, "<yellow>ℹ Người chơi <white>" + escape(target.getUsername()) + "</white> chưa bị mute.</yellow>");
		}

		sendInfo(target, "<green>✔ Bạn đã được gỡ mute chat toàn mạng.</green>");
		return new ModerationResult(true, "<green>✔ Đã unmute <white>" + escape(target.getUsername()) + "</white>.</green>");
	}

	public ModerationResult muteStatusByName(String targetName) {
		Player target = proxyServer.getPlayer(targetName).orElse(null);
		if (target == null) {
			return new ModerationResult(false, "<red>❌ Không tìm thấy người chơi <white>" + escape(targetName) + "</white>.</red>");
		}

		MuteRecord record = mutedPlayers.get(target.getUniqueId());
		if (record == null) {
			return new ModerationResult(true, "<green>✔ Người chơi <white>" + escape(target.getUsername()) + "</white> hiện không bị mute.</green>");
		}

		if (record.expiresAtEpochMs() != null) {
			long now = System.currentTimeMillis();
			if (now >= record.expiresAtEpochMs()) {
				mutedPlayers.remove(target.getUniqueId());
				return new ModerationResult(true, "<green>✔ Người chơi <white>" + escape(target.getUsername()) + "</white> hiện không bị mute.</green>");
			}
			long remaining = record.expiresAtEpochMs() - now;
			return new ModerationResult(true,
				"<yellow>ℹ <white>" + escape(target.getUsername()) + "</white> đang bị mute. Còn lại: <white>" + Formatters.compactDuration(Duration.ofMillis(Math.max(0L, remaining)))
					+ "</white>. Lý do: <white>" + escape(record.reason()) + "</white></yellow>");
		}

		return new ModerationResult(true,
			"<yellow>ℹ <white>" + escape(target.getUsername()) + "</white> đang bị mute vĩnh viễn. Lý do: <white>" + escape(record.reason()) + "</white></yellow>");
	}

	public ModerationResult warnByName(String actor, String targetName, String reason) {
		Player target = proxyServer.getPlayer(targetName).orElse(null);
		if (target == null) {
			return new ModerationResult(false, "<red>❌ Không tìm thấy người chơi <white>" + escape(targetName) + "</white>.</red>");
		}

		sendError(target, "<yellow>⚠ Cảnh báo về ngôn ngữ chat: <white>" + escape(reason) + "</white></yellow>");
		logger.audit("WARN actor=" + actor + " target=" + target.getUsername() + " reason=" + reason);
		return new ModerationResult(true, "<green>✔ Đã cảnh báo <white>" + escape(target.getUsername()) + "</white>.</green>");
	}

	public ModerationResult broadcast(String actor, String message) {
		if (message == null || message.isBlank()) {
			return new ModerationResult(false, "<red>❌ Nội dung thông báo không được để trống.</red>");
		}

		VelocityMessengerConfig.FormatProfile profile = config.profileForServer("proxy");
		String serverColor = serverColor("");
		String rendered = renderWithLatePlaceholders(
			profile.broadcastFormat(),
			Map.of(
				"sender_name", actor == null || actor.isBlank() ? "Console" : actor,
				"server_name", "proxy",
				"server_display", Formatters.stripFormats(serverDisplay("proxy")),
				"channel_name", "broadcast",
				"server_color", serverColor
			),
			Map.of(),
			null,
			Map.of(
				"message", message,
				"player_display", actor == null || actor.isBlank() ? "Console" : actor,
				"sender_display", actor == null || actor.isBlank() ? "Console" : actor,
				"receiver_display", ""
			)
		);

		int sent = 0;
		for (Player online : proxyServer.getAllPlayers()) {
			sendResult(online, MessengerResultType.NETWORK_CHAT, rendered, null);
			sent++;
		}

		logger.audit("CHAT[BROADCAST] " + toConsoleText(rendered));
		logger.audit("BROADCAST actor=" + actor + " recipients=" + sent + " message=" + message);
		return new ModerationResult(true, "<green>✔ Đã phát thông báo đến <white>" + sent + "</white> người chơi.</green>");
	}

	public ModerationResult enableSpyAll(UUID watcherId) {
		if (watcherId == null) {
			return new ModerationResult(false, "<red>❌ Không thể bật spy: watcher không hợp lệ.</red>");
		}

		spySubscriptions.put(watcherId, SpySubscription.all());
		return new ModerationResult(true, "<green>✔ Đã bật spy cho <white>toàn bộ người chơi</white>.</green>");
	}

	public ModerationResult enableSpyTarget(UUID watcherId, String targetName) {
		if (watcherId == null) {
			return new ModerationResult(false, "<red>❌ Không thể bật spy: watcher không hợp lệ.</red>");
		}

		Player target = proxyServer.getPlayer(targetName).orElse(null);
		if (target == null) {
			return new ModerationResult(false, "<red>❌ Không tìm thấy người chơi <white>" + escape(targetName) + "</white>.</red>");
		}

		spySubscriptions.put(watcherId, SpySubscription.player(target.getUniqueId(), target.getUsername()));
		return new ModerationResult(true, "<green>✔ Đã bật spy cho người chơi <white>" + escape(target.getUsername()) + "</white>.</green>");
	}

	public ModerationResult disableSpy(UUID watcherId) {
		if (watcherId == null) {
			return new ModerationResult(false, "<red>❌ Không thể tắt spy: watcher không hợp lệ.</red>");
		}

		SpySubscription removed = spySubscriptions.remove(watcherId);
		if (removed == null) {
			return new ModerationResult(false, "<yellow>ℹ Bạn chưa bật spy trước đó.</yellow>");
		}

		return new ModerationResult(true, "<green>✔ Đã tắt chế độ spy.</green>");
	}

	public ModerationResult spyStatus(UUID watcherId) {
		if (watcherId == null) {
			return new ModerationResult(false, "<red>❌ Không thể xem trạng thái spy: watcher không hợp lệ.</red>");
		}

		SpySubscription subscription = spySubscriptions.get(watcherId);
		if (subscription == null) {
			return new ModerationResult(true, "<yellow>ℹ Spy hiện đang <white>tắt</white>.</yellow>");
		}

		if (subscription.allPlayers()) {
			return new ModerationResult(true, "<green>✔ Spy đang theo dõi <white>toàn bộ người chơi</white>.</green>");
		}

		return new ModerationResult(true, "<green>✔ Spy đang theo dõi người chơi <white>" + escape(subscription.targetPlayerName()) + "</white>.</green>");
	}

	/**
	 * Tell a player's backend which share keywords exist and which tokens they need.
	 *
	 * It rides the result channel as a line with no text: every backend already
	 * listens there and already treats an empty line as state rather than chat.
	 * A backend only hears the proxy through a connected player, so this is sent
	 * whenever one arrives, which also covers a backend that restarted.
	 */
	public void pushShareConfig(Player player) {
		if (player == null) {
			return;
		}

		sendResultIfConnected(player, MessengerResultType.INFO, "", null, Map.of(ChatShareService.CONFIG_METADATA_KEY, ChatShareService.syncJson(config.share())));
	}

	/** One player per backend is enough: the config is the server's, not the player's. */
	public void pushShareConfigToAll() {
		Set<String> reached = new HashSet<>();

		for (Player player : proxyServer.getAllPlayers()) {
			String serverName = player.getCurrentServer().map(connection -> connection.getServerInfo().getName()).orElse(null);

			if (serverName != null && reached.add(serverName)) {
				pushShareConfig(player);
			}
		}
	}

	/**
	 * A direct message is rendered twice, once per side, so the same notice would
	 * arrive twice; the short memory keeps it to one.
	 */
	private void sendShareNotices(Player player, ChatShareService.Prepared shares) {
		if (player == null || shares.notices().isEmpty()) {
			return;
		}

		long now = System.currentTimeMillis();
		Long previous = shareNoticeAt.put(player.getUniqueId(), now);

		if (previous != null && now - previous < 1000L) {
			return;
		}

		for (String notice : shares.notices()) {
			sendError(player, notice);
		}
	}

	private void sendInfo(Player player, String message) {
		sendResult(player, MessengerResultType.INFO, message, null);
	}

	private void sendInfo(Player player, String message, UUID correlationId) {
		sendResult(player, MessengerResultType.INFO, message, correlationId);
	}

	private void sendError(Player player, String message) {
		sendResult(player, MessengerResultType.ERROR, message, null);
	}

	private void sendError(Player player, String message, UUID correlationId) {
		sendResult(player, MessengerResultType.ERROR, message, correlationId);
	}

	private void sendResult(Player player, MessengerResultType resultType, String message, UUID correlationId) {
		sendResult(player, resultType, message, correlationId, Map.of());
	}

	private void sendResult(Player player, MessengerResultType resultType, String message, UUID correlationId, Map<String, String> metadata) {
		sendResultIfConnected(player, resultType, message, correlationId, metadata);
	}

	private boolean sendResultIfConnected(Player player, MessengerResultType resultType, String message, UUID correlationId, Map<String, String> metadata) {
		ServerConnection connection = player.getCurrentServer().orElse(null);
		if (connection == null) {
			logger.debug("Bỏ qua gửi kết quả vì người chơi không có backend server: " + player.getUsername());
			return false;
		}

		MessengerResultMessage result = new MessengerResultMessage(
			MessengerResultMessage.CURRENT_PROTOCOL,
			correlationId,
			player.getUniqueId(),
			resultType,
			message,
			metadata
		);
		PluginMessageWriter writer = PluginMessageWriter.create();
		result.writeTo(writer);
		bus.send(connection, MessengerChannels.RESULT, writer.toByteArray());
		if (correlationId != null) {
			logger.audit("TX result=" + resultType.name() + " reqId=" + correlationId + " to=" + player.getUsername());
		}

		return true;
	}

	private void sendPresenceUpdate(MessengerPresenceMessage presenceMessage) {
		if (presenceMessage == null || shouldSkipDuplicatePresence(presenceMessage)) {
			return;
		}

		PluginMessageWriter writer = PluginMessageWriter.create();
		presenceMessage.writeTo(writer);
		byte[] payload = writer.toByteArray();

		Set<String> targetServers = resolvePresenceTargetServerNames();
		if (!targetServers.isEmpty()) {
			for (String serverName : targetServers) {
				proxyServer.getServer(serverName).ifPresent(server ->
					bus.send(server, MessengerChannels.PRESENCE, payload)
				);
			}
			return;
		}

		Set<String> sentServers = new HashSet<>();
		for (Player online : proxyServer.getAllPlayers()) {
			ServerConnection connection = online.getCurrentServer().orElse(null);
			if (connection == null) {
				continue;
			}

			String serverName = connection.getServerInfo().getName();
			if (!sentServers.add(serverName)) {
				continue;
			}

			bus.send(connection, MessengerChannels.PRESENCE, payload);
		}
	}

	private boolean shouldSkipDuplicatePresence(MessengerPresenceMessage message) {
		UUID playerId = message.playerId();
		if (playerId == null) {
			return false;
		}

		long now = System.currentTimeMillis();
		PresenceFingerprint current = new PresenceFingerprint(
			message.presenceType(),
			message.fromServer() == null ? "" : message.fromServer(),
			message.toServer() == null ? "" : message.toServer()
		);

		PresenceFingerprint previous = recentPresenceFingerprints.get(playerId);
		if (previous != null
			&& previous.type() == current.type()
			&& previous.fromServer().equals(current.fromServer())
			&& previous.toServer().equals(current.toServer())
			&& now - previous.atMillis() < PRESENCE_DEDUP_WINDOW_MS) {
			return true;
		}

		recentPresenceFingerprints.put(playerId, current.withTimestamp(now));
		return false;
	}

	private Set<String> resolvePresenceTargetServerNames() {
		Set<String> targets = new HashSet<>();
		for (String serverName : lastKnownServerByPlayer.values()) {
			if (serverName == null || serverName.isBlank()) {
				continue;
			}

			targets.add(serverName);
		}
		return targets;
	}

	private String escape(String value) {
		return MM.escapeTags(value == null ? "" : value);
	}

	private String render(String template, Map<String, String> values) {
		return renderer.render(template, null, values == null ? Map.of() : values);
	}

	private void observePlayerChat(
		Player sender,
		String serverName,
		String serverDisplay,
		String senderPrefix,
		String senderDisplay,
		String message,
		Map<String, String> resolvedValues,
		List<Player> recipients,
		UUID correlationId
	) {
		Consumer<Map<String, Object>> observer = chatObserver;
		if (observer == null) {
			return;
		}

		Map<String, Object> player = new LinkedHashMap<>();
		player.put("uuid", sender.getUniqueId().toString());
		player.put("name", sender.getUsername());
		player.put("display", toConsoleText(senderDisplay));
		player.put("prefix", toConsoleText(senderPrefix));
		player.put("group", playerDisplayFormat.playerGroupName(sender));
		player.put("groupDisplay", toConsoleText(playerDisplayFormat.playerGroupDisplay(sender)));
		player.put("ping", sender.getPing());
		player.put("client", sender.getProtocolVersion().getMostRecentSupportedVersion());
		Long sessionStartedAt = playerSessionStartedAt.get(sender.getUniqueId());
		if (sessionStartedAt != null) {
			player.put("sessionMillis", Math.max(0L, System.currentTimeMillis() - sessionStartedAt));
		}

		// Backend-exported values (dimension, health, position, ...) as plain text;
		// the identity keys are already in "player" and "server".
		Map<String, Object> values = new LinkedHashMap<>();
		if (resolvedValues != null) {
			for (Map.Entry<String, String> entry : resolvedValues.entrySet()) {
				String key = entry.getKey();
				if (key == null || key.startsWith("sender_") || key.equals("player_name") || key.equals("server_name") || key.equals("player_uuid")) {
					continue;
				}

				values.put(key, toConsoleText(entry.getValue()));
			}
		}

		List<String> audience = new java.util.ArrayList<>();
		for (Player recipient : recipients) {
			audience.add(recipient.getUsername());
		}

		Map<String, Object> event = new LinkedHashMap<>();
		event.put("id", (correlationId == null ? UUID.randomUUID() : correlationId).toString());
		event.put("source", "minecraft");
		event.put("time", System.currentTimeMillis());
		event.put("player", player);
		event.put("server", Map.of("name", serverName, "display", toConsoleText(serverDisplay)));
		event.put("message", Formatters.stripFormats(message));
		event.put("values", values);
		event.put("audience", audience);
		deliverChatEvent(observer, event);
	}

	private void observeDiscordChat(DiscordInboundMessage inbound, String authorName, String authorUsername, String authorNickname, String message) {
		Consumer<Map<String, Object>> observer = chatObserver;
		if (observer == null || !config.chatBridge().forwardDiscord()) {
			return;
		}

		Map<String, Object> author = new LinkedHashMap<>();
		author.put("id", inbound.authorId() == null ? "" : inbound.authorId());
		author.put("name", authorName);
		author.put("username", authorUsername);
		author.put("nickname", authorNickname);

		List<String> audience = new java.util.ArrayList<>();
		for (Player recipient : proxyServer.getAllPlayers()) {
			audience.add(recipient.getUsername());
		}

		Map<String, Object> event = new LinkedHashMap<>();
		event.put("id", UUID.randomUUID().toString());
		event.put("source", "discord");
		event.put("time", System.currentTimeMillis());
		event.put("author", author);
		event.put("messageId", inbound.messageId() == null ? "" : inbound.messageId());
		event.put("message", Formatters.stripFormats(message));
		event.put("audience", audience);
		deliverChatEvent(observer, event);
	}

	private void deliverChatEvent(Consumer<Map<String, Object>> observer, Map<String, Object> event) {
		try {
			observer.accept(event);
		} catch (RuntimeException exception) {
			logger.warn("Chat bridge không nhận được sự kiện chat: " + exception.getMessage());
		}
	}

	/**
	 * Say something in network chat as the bridge's sender, rendered with the
	 * player chat format so it reads like anyone else talking. Each line of the
	 * text is its own chat line, the way a person sends several messages;
	 * markup in the text is escaped exactly as a player's would be.
	 *
	 * @param name the sender's name, or null for the configured one
	 * @return the number of players reached
	 */
	/**
	 * Put the bridge's lines in the player directory's chat log under a virtual
	 * profile, so the console's chat history reads like the game did. The id is
	 * derived from the name, which keeps one profile per bot name across restarts
	 * and can never collide with a Mojang or offline-mode player id.
	 */
	private void recordBridgeLines(String senderName, List<String> lines) {
		if (lines.isEmpty()) {
			return;
		}

		VelocityPlayerRecordStore store = LunaCoreVelocity.services().dependencyManager()
			.resolveOptional(VelocityPlayerRecordStore.class)
			.orElse(null);

		if (store == null) {
			return;
		}

		String seed = "luna:chat-bridge:" + senderName.toLowerCase(Locale.ROOT);
		UUID speaker = UUID.nameUUIDFromBytes(seed.getBytes(StandardCharsets.UTF_8));

		for (String line : lines) {
			store.recordVirtualChat(speaker, senderName, "", line, VelocityChatChannels.NETWORK);
		}
	}

	public int routeBridgeChat(String name, String text) {
		VelocityMessengerConfig.ChatBridgeConfig bridge = config.chatBridge();
		List<Player> recipients = List.copyOf(proxyServer.getAllPlayers());
		String senderName = name == null || name.isBlank() ? bridge.senderName() : name.trim();
		String senderPrefix = bridge.senderPrefix();
		String nameDisplay = bridge.senderDisplay().replace("%sender_name%", senderName);
		String senderDisplay = senderPrefix.isBlank() ? nameDisplay : senderPrefix + " " + nameDisplay;
		String template = bridge.networkFormat().isBlank()
			? config.profileForServer("").networkFormat()
			: bridge.networkFormat();
		String channelName = config.discord().networkChannelName();
		Map<String, String> internalValues = Map.of(
			"sender_name", senderName,
			"server_name", "",
			"server_display", bridge.serverDisplay(),
			"channel_name", channelName,
			"player_avatar_url", bridge.avatarUrl(),
			"server_color", bridge.serverColor()
		);
		Map<String, String> latePlaceholders = Map.ofEntries(
			Map.entry("server_display", bridge.serverDisplay()),
			Map.entry("player_prefix", senderPrefix),
			Map.entry("player_display", senderDisplay),
			Map.entry("sender_display", senderDisplay),
			Map.entry("receiver_display", ""),
			Map.entry("luna_player_name", senderName),
			Map.entry("luna_player_prefix", senderPrefix),
			Map.entry("luna_player_suffix", ""),
			Map.entry("luna_player_group_name", "bot"),
			Map.entry("luna_player_group_display", ""),
			Map.entry("luna_player_display", senderDisplay)
		);

		List<String> lines = bridgeLines(text, bridge.maxLines(), bridge.maxLineLength());
		for (String line : lines) {
			MentionProcessing mention = bridgeMentions(line, recipients);
			String rendered = renderWithBody(template, mention.renderedMessage(), internalValues, Map.of(), null, latePlaceholders);
			for (Player player : recipients) {
				sendResult(player, MessengerResultType.NETWORK_CHAT, rendered, null);
				notifyMentionTarget(senderName, player, mention.mentionedById());
			}

			logger.audit("CHAT[BRIDGE] " + toConsoleText(rendered));
		}

		recordBridgeLines(senderName, lines);

		if (bridge.publishDiscord() && !lines.isEmpty()) {
			String joined = String.join("\n", lines);
			Map<String, String> outbound = new HashMap<>();
			outbound.put("sender_name", senderName);
			outbound.put("player_prefix", senderPrefix);
			outbound.put("sender_display", toConsoleText(senderDisplay));
			outbound.put("server_name", "");
			outbound.put("server_display", toConsoleText(bridge.serverDisplay()));
			outbound.put("channel_name", channelName);
			outbound.put("player_avatar_url", bridge.avatarUrl());
			outbound.put("message", joined);
			outbound.put("server_color", bridge.serverColor());
			outbound.put("discord_content", joined);
			outbound.put("avatar_url_override", bridge.avatarUrl());
			publishDiscord(config.discord().networkMessage(), outbound, Map.of(), null, DiscordOutboundMessage.DispatchType.PLAYER_CHAT);
		}

		return lines.isEmpty() ? 0 : recipients.size();
	}

	/**
	 * A bridge line as MiniMessage: the text escaped whole (no tags, and unlike a
	 * player no {@code &} colour codes either, since "R&D" is not a request for
	 * pink), with only the mentions of online players highlighted.
	 */
	private MentionProcessing bridgeMentions(String line, List<Player> recipients) {
		String escaped = MM.escapeTags(line);
		VelocityMessengerConfig.MentionConfig mentionConfig = config.mentions();
		if (!mentionConfig.enabled()) {
			return new MentionProcessing(escaped, Set.of());
		}

		Map<String, Player> candidates = new HashMap<>();
		for (Player player : recipients) {
			candidates.putIfAbsent(player.getUsername().toLowerCase(), player);
		}

		Set<UUID> mentionedById = new HashSet<>();
		Matcher matcher = MENTION_PATTERN.matcher(escaped);
		StringBuffer output = new StringBuffer();
		while (matcher.find()) {
			Player target = candidates.get(matcher.group(1).toLowerCase());
			if (target == null) {
				continue;
			}

			String highlight = legacyToMini(render(mentionConfig.highlightFormat(), Map.of("name", target.getUsername())));
			matcher.appendReplacement(output, Matcher.quoteReplacement(highlight));
			mentionedById.add(target.getUniqueId());
		}
		matcher.appendTail(output);

		return new MentionProcessing(output.toString(), Set.copyOf(mentionedById));
	}

	private static List<String> bridgeLines(String text, int maxLines, int maxLineLength) {
		List<String> lines = new java.util.ArrayList<>();
		if (text == null) {
			return lines;
		}

		for (String raw : text.replace("\r", "").split("\n")) {
			String line = raw.strip();
			if (line.isEmpty()) {
				continue;
			}

			if (lines.size() >= maxLines) {
				int last = lines.size() - 1;
				lines.set(last, ellipsize(lines.get(last), maxLineLength - 2) + " …");
				break;
			}

			lines.add(ellipsize(line, maxLineLength));
		}

		return lines;
	}

	private static String ellipsize(String line, int max) {
		if (line.length() <= max) {
			return line;
		}

		return line.substring(0, Math.max(1, max - 1)).stripTrailing() + "…";
	}

	private String renderWithStack(String template, Map<String, String> internalValues, Map<String, String> backendValues, Player player) {
		return renderer.render(template, player, internalValues == null ? Map.of() : internalValues, backendValues == null ? Map.of() : backendValues);
	}

	private String renderWithLatePlaceholders(
		String template,
		Map<String, String> internalValues,
		Map<String, String> backendValues,
		Player player,
		Map<String, String> latePlaceholders
	) {
		Map<String, String> safeInternalValues = internalValues == null ? Map.of() : internalValues;
		Map<String, String> safeBackendValues = backendValues == null ? Map.of() : backendValues;
		Map<String, String> safeLatePlaceholders = latePlaceholders == null ? Map.of() : latePlaceholders;
		return renderer.render(template, player, safeInternalValues, safeLatePlaceholders, safeBackendValues);
	}

	private void publishDiscord(
		VelocityMessengerConfig.MessageRouteConfig route,
		Map<String, String> internalValues,
		Map<String, String> backendValues,
		Player player,
		DiscordOutboundMessage.DispatchType dispatchType
	) {
		if (!config.discord().enabled() || !route.enabled()) {
			return;
		}

		Map<String, String> mergedInternalValues = withDiscordPlayerValues(internalValues, backendValues, player);
		Map<String, String> safeInternalValues = normalizeDiscordPlaceholderValues(mergedInternalValues);
		Map<String, String> safeBackendValues = normalizeDiscordPlaceholderValues(backendValues);
		String username = sanitizeDiscordUsername(renderWithStack(config.discord().webhookUsernameFormat(), safeInternalValues, safeBackendValues, player), safeInternalValues);
		String avatarUrl = sanitizeDiscordUrl(renderWithStack(config.discord().avatarUrlFormat(), safeInternalValues, safeBackendValues, player));
		String avatarOverride = safeInternalValues.get("avatar_url_override");
		if (avatarOverride != null && !avatarOverride.isBlank()) {
			avatarUrl = sanitizeDiscordUrl(avatarOverride);
		}
		if (route.mode() == VelocityMessengerConfig.PayloadType.EMBED) {
			String author = sanitizeDiscordText(renderWithStack(route.embedAuthor(), safeInternalValues, safeBackendValues, player));
			String authorUrl = sanitizeDiscordUrl(renderWithStack(route.embedAuthorUrl(), safeInternalValues, safeBackendValues, player));
			String authorIconUrl = sanitizeDiscordUrl(renderWithStack(route.embedAuthorIconUrl(), safeInternalValues, safeBackendValues, player));
			String title = sanitizeDiscordText(renderWithStack(route.embedTitle(), safeInternalValues, safeBackendValues, player));
			String description = sanitizeDiscordText(renderWithStack(route.embedDescription(), safeInternalValues, safeBackendValues, player));
			recordOutboundDiscordFingerprint(username, title);
			recordOutboundDiscordFingerprint(username, description);
			DiscordOutboundMessage.Embed embed = new DiscordOutboundMessage.Embed(
				author,
				authorUrl,
				authorIconUrl,
				title,
				description,
				route.embedColor(),
				sanitizeDiscordUrl(renderWithStack(route.embedThumbnailUrl(), safeInternalValues, safeBackendValues, player)),
				sanitizeDiscordUrl(renderWithStack(route.embedImageUrl(), safeInternalValues, safeBackendValues, player))
			);
			discordBridge.publish(new DiscordOutboundMessage(dispatchType, username, avatarUrl, null, embed));
			return;
		}

		String contentTemplate = route.content();
		String content = renderWithStack(contentTemplate, safeInternalValues, safeBackendValues, player);
		recordOutboundDiscordFingerprint(username, content);
		discordBridge.publish(new DiscordOutboundMessage(dispatchType, username, avatarUrl, content, null));
	}

	private Map<String, String> normalizeDiscordPlaceholderValues(Map<String, String> input) {
		if (input == null || input.isEmpty()) {
			return Map.of();
		}

		Map<String, String> output = new HashMap<>();
		for (Map.Entry<String, String> entry : input.entrySet()) {
			String key = entry.getKey();
			String value = entry.getValue();
			if (key != null && key.toLowerCase().contains("url")) {
				output.put(key, value == null ? "" : value);
				continue;
			}

			String normalized = normalizeDiscordPlaceholderValue(value);
			output.put(key, normalized);
		}

		return output;
	}

	private String normalizeDiscordPlaceholderValue(String value) {
		if (value == null) {
			return "";
		}

		return value.replace("\\", "");
	}

	private Map<String, String> withDiscordPlayerValues(Map<String, String> internalValues, Map<String, String> backendValues, Player player) {
		Map<String, String> output = new HashMap<>();
		if (internalValues != null) {
			output.putAll(internalValues);
		}

		String playerName = player == null ? output.getOrDefault("sender_name", "Minecraft") : player.getUsername();
		String playerPrefix = player == null ? output.getOrDefault("player_prefix", "") : resolvePresencePlayerPrefix(player);
		String discordPlayerPrefix = Formatters.stripFormats(playerPrefix);
		String playerDisplay = player == null
			? output.getOrDefault("sender_display", playerName)
			: resolvePlayerDisplay(player, playerPrefix, playerName, backendValues);
		String userUsername = output.getOrDefault("sender_name", playerName);
		String userNickname = output.getOrDefault("sender_display", playerDisplay);
		String userName = userUsername == null || userUsername.isBlank() ? playerName : userUsername;
		String serverName = output.getOrDefault("server_name", "");
		String serverDisplay = output.getOrDefault("server_display", "");
		if ((serverDisplay == null || serverDisplay.isBlank()) && !serverName.isBlank()) {
			serverDisplay = Formatters.stripFormats(serverDisplay(serverName));
		}

		output.put("player_name", playerName);
		output.put("sender_name", output.getOrDefault("sender_name", playerName));
		output.put("player_prefix", discordPlayerPrefix == null ? "" : discordPlayerPrefix);
		output.put("player_display", playerDisplay == null ? "" : playerDisplay);
		output.put("sender_display", output.getOrDefault("sender_display", playerDisplay));
		output.put("server_display", serverDisplay == null ? "" : serverDisplay);
		output.put("user_name", output.getOrDefault("user_name", userName == null ? "" : userName));
		output.put("user_username", output.getOrDefault("user_username", userUsername == null ? "" : userUsername));
		output.put("user_nickname", output.getOrDefault("user_nickname", userNickname == null ? "" : userNickname));
		return output;
	}

	private void recordOutboundDiscordFingerprint(String author, String content) {
		if (content == null || content.isBlank()) {
			return;
		}

		long now = System.currentTimeMillis();
		int loopWindowMs = DISCORD_LOOP_WINDOW_MS;
		recentDiscordOutboundFingerprints.entrySet().removeIf(entry -> now - entry.getValue() > loopWindowMs);
		recentDiscordOutboundFingerprints.put(fingerprint(author, content), now);

		while (recentDiscordOutboundFingerprints.size() > MAX_DISCORD_FINGERPRINTS) {
			String oldestKey = null;
			long oldestAt = Long.MAX_VALUE;
			for (Map.Entry<String, Long> entry : recentDiscordOutboundFingerprints.entrySet()) {
				Long value = entry.getValue();
				if (value == null || value >= oldestAt) {
					continue;
				}

				oldestAt = value;
				oldestKey = entry.getKey();
			}

			if (oldestKey == null) {
				break;
			}

			recentDiscordOutboundFingerprints.remove(oldestKey);
		}
	}

	private boolean shouldDropInboundDiscordLoop(String author, String content, String source) {
		String key = fingerprint(author, content);
		Long outboundAt = recentDiscordOutboundFingerprints.get(key);
		if (outboundAt == null) {
			return false;
		}

		long now = System.currentTimeMillis();
		int loopWindowMs = DISCORD_LOOP_WINDOW_MS;
		return now - outboundAt <= loopWindowMs;
	}

	private String fingerprint(String author, String content) {
		String left = author == null ? "" : author.trim().toLowerCase();
		String right = content == null ? "" : content.trim().toLowerCase();
		return left + "|" + right;
	}

	private String resolvePresencePlayerPrefix(Player player) {
		return playerDisplayFormat.playerPrefix(player);
	}

	private String serverDisplay(String serverName) {
		if (serverDisplayResolver != null) {
			String resolved = serverDisplayResolver.serverDisplay(serverName);
			if (resolved != null && !resolved.isBlank()) {
				return resolved;
			}
		}
		return serverName == null ? "" : serverName;
	}

	private String serverColor(String serverName) {
		if (serverDisplayResolver != null) {
			String resolved = serverDisplayResolver.serverColor(serverName);
			if (resolved != null && !resolved.isBlank()) {
				return resolved;
			}
		}
		return "#F1FF68";
	}

	private String resolvePlayerDisplay(Player player, String playerPrefix, String fallbackDisplayName, Map<String, String> backendValues) {
		return playerDisplayFormat.format(player, fallbackDisplayName, backendValues);
	}

	private Map<String, String> withLegacyLunaAudienceValues(Player player, Map<String, String> values) {
		Map<String, String> output = new HashMap<>();
		if (values != null && !values.isEmpty()) {
			output.putAll(values);
		}

		if (player == null) {
			return output;
		}

		String playerPrefix = output.getOrDefault("player_prefix", resolvePresencePlayerPrefix(player));
		String playerDisplay = output.getOrDefault("player_display", resolvePlayerDisplay(player, playerPrefix, player.getUsername(), Map.of()));
		output.putIfAbsent("luna_player_name", player.getUsername());
		output.putIfAbsent("luna_player_prefix", playerPrefix);
		output.putIfAbsent("luna_player_suffix", playerDisplayFormat.playerSuffix(player));
		output.putIfAbsent("luna_player_group_name", playerDisplayFormat.playerGroupName(player));
		output.putIfAbsent("luna_player_group_display", playerDisplayFormat.playerGroupDisplay(player));
		output.putIfAbsent("luna_player_display", playerDisplay);
		return output;
	}

	private String resolveAvatarUrl(Player player, Map<String, String> resolvedValues) {
		Map<String, String> internalValues = Map.of(
			"sender_name", player.getUsername(),
			"player_name", player.getUsername()
		);
		return renderWithStack(config.discord().avatarUrlFormat(), internalValues, resolvedValues, player);
	}

	private String sanitizeDiscordUsername(String rawUsername, Map<String, String> internalValues) {
		String sanitized = sanitizeDiscordText(rawUsername);
		sanitized = sanitized.replace("\\", "").trim();

		if (sanitized.isBlank()) {
			sanitized = internalValues.getOrDefault("sender_name", "Minecraft").trim();
		}

		if (sanitized.length() > 80) {
			sanitized = sanitized.substring(0, 80);
		}

		return sanitized;
	}

	private String sanitizeDiscordText(String value) {
		String sanitized = Formatters.stripFormats(value);
		return sanitized.replaceAll("\\s+", " ").trim();
	}

	private String normalizeDiscordDisplayToken(String value) {
		String sanitized = sanitizeDiscordText(value);
		return sanitized.replace("\\", "").trim();
	}

	private String sanitizeDiscordUrl(String value) {
		if (value == null) {
			return "";
		}
		String sanitized = Formatters.stripFormats(value);
		return sanitized.trim();
	}

	private String renderPlayerMessage(
		String template,
		String rawMessage,
		Map<String, String> internalValues,
		Map<String, String> backendValues,
		Player player,
		Map<String, String> unescapedValues
	) {
		// share keywords leave the body as markers before it is escaped and come
		// back as fragments after, so nothing a player typed is read as markup
		ChatShareService.Prepared shares = ChatShareService.prepare(config.share(), player, rawMessage, backendValues, this::legacyToMini);
		sendShareNotices(player, shares);

		// %message% is not a layer value on purpose: renderWithBody splices it in
		// last, so the message body is never treated as template text
		return renderWithBody(template, shares.splice(legacyToMini(shares.tokenized())), internalValues, backendValues, player, unescapedValues);
	}

	/** {@link #renderPlayerMessage} with a body that is already MiniMessage. */
	private String renderWithBody(
		String template,
		String messageMini,
		Map<String, String> internalValues,
		Map<String, String> backendValues,
		Player player,
		Map<String, String> unescapedValues
	) {
		Map<String, String> unescapedMap = unescapedValues == null ? Map.of() : unescapedValues;
		Map<String, String> safeBackendValues = backendValues == null ? Map.of() : backendValues;
		String rendered = renderer.render(template, player, internalValues == null ? Map.of() : internalValues, unescapedMap, safeBackendValues);
		if (rendered.contains("%message%")) {
			return rendered.replace("%message%", messageMini);
		}

		if (messageMini.isBlank()) {
			return rendered;
		}

		if (rendered.isBlank()) {
			return messageMini;
		}

		return rendered + " " + messageMini;
	}



	private String legacyToMini(String input) {
		Component component = LEGACY.deserialize(normalizeLegacyHex(input));
		return MM.serialize(component);
	}

	private String toConsoleText(String input) {
		String text = Formatters.stripFormats(input);
		return text.replaceAll("\\s+", " ").trim();
	}

	private String normalizeLegacyHex(String input) {
		if (input == null || input.isBlank()) {
			return "";
		}

		Matcher matcher = LEGACY_HEX_PATTERN.matcher(input);
		StringBuffer out = new StringBuffer();
		while (matcher.find()) {
			String hex = matcher.group(1).toLowerCase();
			String replacement = "&x"
				+ "&" + hex.charAt(0)
				+ "&" + hex.charAt(1)
				+ "&" + hex.charAt(2)
				+ "&" + hex.charAt(3)
				+ "&" + hex.charAt(4)
				+ "&" + hex.charAt(5);
			matcher.appendReplacement(out, Matcher.quoteReplacement(replacement));
		}
		matcher.appendTail(out);
		return out.toString();
	}

	private MentionProcessing processMentions(Player sender, String rawMessage, List<Player> recipients) {
		VelocityMessengerConfig.MentionConfig mentionConfig = config.mentions();
		if (!mentionConfig.enabled() || rawMessage == null || rawMessage.isBlank()) {
			return new MentionProcessing(rawMessage == null ? "" : rawMessage, Set.of());
		}

		Map<String, Player> candidates = new HashMap<>();
		for (Player player : recipients) {
			candidates.putIfAbsent(player.getUsername().toLowerCase(), player);
		}

		Set<UUID> mentionedById = new HashSet<>();
		Matcher matcher = MENTION_PATTERN.matcher(rawMessage);
		StringBuffer output = new StringBuffer();
		while (matcher.find()) {
			String candidateName = matcher.group(1);
			Player target = candidates.get(candidateName.toLowerCase());
			if (target == null) {
				continue;
			}

			if (mentionConfig.exactUsernameOnly() && !target.getUsername().equalsIgnoreCase(candidateName)) {
				continue;
			}

			String replacement = render(mentionConfig.highlightFormat(), Map.of("name", target.getUsername()));
			matcher.appendReplacement(output, Matcher.quoteReplacement(replacement));
			if (!target.getUniqueId().equals(sender.getUniqueId())) {
				mentionedById.add(target.getUniqueId());
			}
		}
		matcher.appendTail(output);

		return new MentionProcessing(output.toString(), Set.copyOf(mentionedById));
	}

	private void notifyMentionTarget(String senderName, Player recipient, Set<UUID> mentionedById) {
		if (!mentionedById.contains(recipient.getUniqueId())) {
			return;
		}

		VelocityMessengerConfig.MentionConfig mentionConfig = config.mentions();
		String alert = render(mentionConfig.alertFormat(), Map.of(
			"sender_name", senderName,
			"target_name", recipient.getUsername()
		));
		Map<String, String> metadata = new HashMap<>();
		metadata.put("toast.enabled", String.valueOf(mentionConfig.toastEnabled()));
		metadata.put("toast.title", render(mentionConfig.toastTitle(), Map.of(
			"sender_name", senderName,
			"target_name", recipient.getUsername()
		)));
		metadata.put("toast.subtitle", render(mentionConfig.toastSubtitle(), Map.of(
			"sender_name", senderName,
			"target_name", recipient.getUsername()
		)));
		metadata.put("toast.fade-in-ms", String.valueOf(mentionConfig.toastFadeInMs()));
		metadata.put("toast.stay-ms", String.valueOf(mentionConfig.toastStayMs()));
		metadata.put("toast.fade-out-ms", String.valueOf(mentionConfig.toastFadeOutMs()));
		metadata.put("mention.sound", mentionConfig.sound() == null ? "" : mentionConfig.sound());
		sendResult(recipient, MessengerResultType.MENTION_ALERT, alert, null, metadata);
		playMentionSound(recipient, mentionConfig.sound());
	}

	private void playMentionSound(Player recipient, String soundName) {
		if (soundName == null || soundName.isBlank() || soundName.equalsIgnoreCase("none")) {
			return;
		}

		try {
			String normalized = soundName.trim().toLowerCase();
			if (!normalized.contains(":")) {
				normalized = normalized.replace('_', '.');
			}
			if (!normalized.contains(":")) {
				normalized = "minecraft:" + normalized;
			}
			recipient.playSound(Sound.sound(Key.key(normalized), Sound.Source.PLAYER, 1f, 1f));
		} catch (Exception exception) {
			logger.debug("Không thể phát sound mention cho " + recipient.getUsername() + ": " + soundName);
		}
	}

	private boolean checkMuted(Player sender, UUID correlationId) {
		MuteRecord record = mutedPlayers.get(sender.getUniqueId());
		if (record == null) {
			return false;
		}

		if (record.expiresAtEpochMs() != null) {
			long now = System.currentTimeMillis();
			if (now >= record.expiresAtEpochMs()) {
				mutedPlayers.remove(sender.getUniqueId());
				return false;
			}

			long remaining = record.expiresAtEpochMs() - now;
			sendError(sender, "<red>❌ Bạn đang bị mute chat toàn mạng. Còn lại: <white>" + Formatters.compactDuration(Duration.ofMillis(Math.max(0L, remaining))) + "</white>. Lý do: <white>" + escape(record.reason()) + "</white></red>", correlationId);
			return true;
		}

		sendError(sender, "<red>❌ Bạn đang bị mute chat toàn mạng. Lý do: <white>" + escape(record.reason()) + "</white></red>", correlationId);
		return true;
	}

	private boolean checkRateLimit(Player sender, UUID correlationId) {
		VelocityMessengerConfig.RateLimitConfig rateLimit = config.rateLimit();
		if (!rateLimit.enabled()) {
			return false;
		}

		String bypass = rateLimit.bypassPermission();
		if (bypass != null && !bypass.isBlank() && sender.hasPermission(bypass)) {
			return false;
		}

		long now = System.currentTimeMillis();
		int cooldownMs = Math.max(0, rateLimit.cooldownMs() == null ? 0 : rateLimit.cooldownMs());
		int windowMs = Math.max(1000, rateLimit.windowMs() == null ? 5000 : rateLimit.windowMs());
		int maxMessages = Math.max(1, rateLimit.maxMessages() == null ? 6 : rateLimit.maxMessages());

		UUID playerId = sender.getUniqueId();
		ArrayDeque<Long> window = rateLimitWindows.computeIfAbsent(playerId, ignored -> new ArrayDeque<>());
		synchronized (window) {
			long lastMessageAt = rateLimitLastMessageAt.getOrDefault(playerId, 0L);
			if (cooldownMs > 0 && lastMessageAt > 0) {
				long diff = now - lastMessageAt;
				if (diff < cooldownMs) {
					sendError(sender,
						"<red>❌ Bạn gửi chat quá nhanh. Hãy chờ <white>" + Formatters.compactDuration(Duration.ofMillis(Math.max(0L, cooldownMs - diff))) + "</white>.</red>",
						correlationId
					);
					return true;
				}
			}

			while (!window.isEmpty() && now - window.peekFirst() > windowMs) {
				window.removeFirst();
			}
			if (window.size() >= maxMessages) {
				sendError(sender,
					"<red>❌ Bạn đang chat quá nhiều trong thời gian ngắn. Vui lòng chậm lại.</red>",
					correlationId
				);
				return true;
			}

			window.addLast(now);
			rateLimitLastMessageAt.put(playerId, now);
		}
		return false;
	}

	private record MuteRecord(String actor, String reason, long mutedAtEpochMs, Long expiresAtEpochMs) {
	}

	private record SpySubscription(boolean allPlayers, UUID targetPlayerId, String targetPlayerName) {
		private static SpySubscription all() {
			return new SpySubscription(true, null, "");
		}

		private static SpySubscription player(UUID targetPlayerId, String targetPlayerName) {
			return new SpySubscription(false, targetPlayerId, targetPlayerName == null ? "" : targetPlayerName);
		}

		private boolean matches(UUID senderId, UUID receiverId) {
			if (allPlayers) {
				return true;
			}
			if (targetPlayerId == null) {
				return false;
			}
			return targetPlayerId.equals(senderId) || targetPlayerId.equals(receiverId);
		}
	}

	private record PresenceFingerprint(MessengerPresenceType type, String fromServer, String toServer, long atMillis) {
		private PresenceFingerprint(MessengerPresenceType type, String fromServer, String toServer) {
			this(type, fromServer, toServer, 0L);
		}

		private PresenceFingerprint withTimestamp(long atMillis) {
			return new PresenceFingerprint(type, fromServer, toServer, atMillis);
		}
	}

	private record PokeStreakKey(UUID senderId, UUID targetId) {
	}

	private record PokeStreakState(int streak, long lastPokeAtEpochMs) {
	}

	public record PersistedContext(String type, UUID directTargetId, String directTargetName) {
	}

	public record PersistedMute(String actor, String reason, long mutedAtEpochMs, Long expiresAtEpochMs) {
	}

	public record PersistentState(
		Map<UUID, PersistedContext> contexts,
		Map<UUID, UUID> lastReplyByPlayer,
		Map<UUID, PersistedMute> mutedPlayers,
		Set<UUID> seenPlayers
	) {
		public PersistentState {
			contexts = contexts == null ? Map.of() : Map.copyOf(contexts);
			lastReplyByPlayer = lastReplyByPlayer == null ? Map.of() : Map.copyOf(lastReplyByPlayer);
			mutedPlayers = mutedPlayers == null ? Map.of() : Map.copyOf(mutedPlayers);
			seenPlayers = seenPlayers == null ? Set.of() : Set.copyOf(seenPlayers);
		}
	}

	public record ModerationResult(boolean success, String message) {
	}

	private record MentionProcessing(String renderedMessage, Set<UUID> mentionedById) {
	}
}
