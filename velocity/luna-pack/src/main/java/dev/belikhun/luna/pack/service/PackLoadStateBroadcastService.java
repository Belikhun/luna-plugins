package dev.belikhun.luna.pack.service;

import com.velocitypowered.api.proxy.Player;
import com.velocitypowered.api.proxy.ProxyServer;
import com.velocitypowered.api.proxy.server.RegisteredServer;
import dev.belikhun.luna.core.api.logging.LunaLogger;
import dev.belikhun.luna.core.api.messaging.PluginMessageBus;
import dev.belikhun.luna.pack.config.PackDefinition;
import dev.belikhun.luna.pack.messaging.PackLoadStateChannel;
import dev.belikhun.luna.pack.messaging.PackLoadStateMessage;
import dev.belikhun.luna.pack.messaging.PackLoadedChannel;
import dev.belikhun.luna.pack.model.PlayerPackSession;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.TimeUnit;

public final class PackLoadStateBroadcastService {
	private final ProxyServer server;
	private final LunaLogger logger;
	private final PluginMessageBus<Object, Object> messagingBus;
	private final Object plugin;
	private final PlayerPackSessionStore sessionStore;

	public PackLoadStateBroadcastService(Object plugin, ProxyServer server, LunaLogger logger, PluginMessageBus<Object, Object> messagingBus, PlayerPackSessionStore sessionStore) {
		this.plugin = plugin;
		this.server = server;
		this.logger = logger.scope("PackBroadcast");
		this.messagingBus = messagingBus;
		this.sessionStore = sessionStore;
		this.messagingBus.registerOutgoing(PackLoadStateChannel.CHANNEL);
		this.messagingBus.registerOutgoing(PackLoadedChannel.CHANNEL);
	}

	/**
	 * Tell the player's backend which packs they have finished loading, a moment
	 * from now: after a server switch the backend may not have the player yet.
	 */
	public void sendLoadedSoon(Player player) {
		server.getScheduler().buildTask(plugin, () -> sendLoaded(player)).delay(1, TimeUnit.SECONDS).schedule();
	}

	/** Tell the player's backend which packs they have finished loading. */
	public void sendLoaded(Player player) {
		RegisteredServer target = player.getCurrentServer().map(connection -> connection.getServer()).orElse(null);
		PlayerPackSession session = sessionStore.get(player.getUniqueId());

		if (target == null || session == null || !player.isActive()) {
			return;
		}

		Set<String> pending = new HashSet<>(session.pendingByPackId().values());
		List<String> loaded = new ArrayList<>();
		// an older client's packs ride in one merged pack, pending under the merged pack's name
		boolean mergedPending = session.legacyPack() != null && !pending.isEmpty();

		for (String name : session.loadedByName().keySet()) {
			if (!mergedPending && !pending.contains(name)) {
				// the session keys packs by lowercased name; the slug of that is the pack's id
				loaded.add(PackDefinition.slug(name));
			}
		}

		boolean sent = messagingBus.send(target, PackLoadedChannel.CHANNEL, writer -> {
			writer.writeUuid(player.getUniqueId());
			writer.writeInt(loaded.size());

			for (String name : loaded) {
				writer.writeUtf(name);
			}
		});
		logger.audit("pack_loaded -> " + target.getServerInfo().getName() + " cho " + player.getUsername() + ": " + loaded
			+ (mergedPending ? " (pack gộp đang tải)" : "") + (sent ? "" : " [KHÔNG GỬI ĐƯỢC]"));
	}

	public void broadcastStarted(Player player) {
		broadcast(PackLoadStateMessage.started(player.getUniqueId(), player.getUsername()));
	}

	public void broadcastCompleted(Player player) {
		broadcast(PackLoadStateMessage.completed(player.getUniqueId(), player.getUsername()));
		sendLoaded(player);
	}

	private void broadcast(PackLoadStateMessage message) {
		Collection<RegisteredServer> targets = server.getAllServers();
		for (RegisteredServer target : targets) {
			boolean sent = messagingBus.send(target, PackLoadStateChannel.CHANNEL, message::writeTo);
			if (!sent) {
				logger.debug("Không có kết nối phù hợp để gửi trạng thái pack tới backend " + target.getServerInfo().getName() + " cho " + message.playerName());
			}
		}
		logger.debug("Đã broadcast trạng thái pack " + message.state().name() + " cho " + message.playerName() + " tới " + targets.size() + " backend.");
	}
}
