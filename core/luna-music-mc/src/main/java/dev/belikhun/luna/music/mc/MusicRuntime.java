package dev.belikhun.luna.music.mc;

import dev.belikhun.luna.core.api.config.YamlConfigFile;
import dev.belikhun.luna.core.api.logging.LunaLogger;
import dev.belikhun.luna.core.api.messaging.PluginMessageBus;
import dev.belikhun.luna.core.api.profile.PermissionService;
import dev.belikhun.luna.core.mc.ui.ChatPrompts;
import dev.belikhun.luna.music.api.lyrics.LyricView;
import dev.belikhun.luna.music.api.MusicConfig;
import dev.belikhun.luna.music.api.MusicEngine;
import dev.belikhun.luna.music.api.model.Requester;
import dev.belikhun.luna.music.api.model.TrackRequest;
import dev.belikhun.luna.music.api.session.SessionKey;
import dev.belikhun.luna.music.api.voice.VoiceStatus;
import dev.belikhun.luna.music.mc.voice.MusicVoiceBridge;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;

import java.nio.file.Path;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.UUID;

/**
 * Luna Music on one running server: the engine, the text, the screens and the
 * permission checks, shared by every mod loader. A loader's bootstrap builds
 * one when the server has started, feeds it players and ticks, and closes it
 * when the server stops.
 */
public final class MusicRuntime implements AutoCloseable {
	public static final String CONFIG_RESOURCE = "lunamusic/config.yml";
	public static final String MESSAGES_RESOURCE = "lunamusic/messages.yml";

	/** Skip limits, skip and remove anything, pause, stop, volume, reload. */
	public static final String ADMIN_PERMISSION = "lunamusic.admin";

	/** Request tracks. Everybody has it until a permission takes it away. */
	public static final String REQUEST_PERMISSION = "lunamusic.request";

	private final MinecraftServer server;
	private final LunaLogger logger;
	private final Path configDirectory;
	private final Path gameDirectory;
	private final PermissionService permissions;
	private final ChatPrompts prompts;
	private final MusicEngine engine;
	private final MusicBossBars bossBars;
	private final MusicMenu menu;
	private final MusicActions actions;
	private final LyricsStage stage;
	private volatile boolean stageFailed;
	private final PackHolders packHolders = new PackHolders("");
	private volatile LyricsStage.Settings stageSettings = new LyricsStage.Settings(true, true, 200, 120, 6.5f, 1.5f, 110, true, LyricView.DEFAULT_FOV);
	private volatile MusicMessages messages;
	private volatile boolean bossBarEnabled = true;
	private volatile int titleWidth = 32;
	private int ticks;

	private MusicRuntime(
		MinecraftServer server,
		LunaLogger logger,
		Path configDirectory,
		Path gameDirectory,
		PermissionService permissions,
		ChatPrompts prompts
	) {
		this.server = server;
		this.logger = logger;
		this.configDirectory = configDirectory;
		this.gameDirectory = gameDirectory;
		this.permissions = permissions;
		this.prompts = prompts;
		this.messages = loadMessages();
		this.engine = new MusicEngine(logger, loadConfig(), configDirectory, new MusicAnnouncer(this));
		this.bossBars = new MusicBossBars(this);
		this.menu = new MusicMenu(this);
		this.actions = new MusicActions(this);
		this.stage = new LyricsStage(this);
	}

	/**
	 * @param permissions null when no permission service is present; admin falls back to operator level 2
	 * @param prompts null when luna-core offers no chat prompts; the menu's search button then suggests a command
	 */
	public static MusicRuntime start(
		MinecraftServer server,
		LunaLogger logger,
		Path configDirectory,
		Path gameDirectory,
		PermissionService permissions,
		ChatPrompts prompts
	) {
		MusicRuntime runtime = new MusicRuntime(server, logger, configDirectory, gameDirectory, permissions, prompts);

		for (ServerPlayer player : server.getPlayerList().getPlayers()) {
			runtime.playerJoined(player);
		}

		MusicVoiceBridge.attach(runtime.engine);
		return runtime;
	}

	private MusicConfig loadConfig() {
		YamlConfigFile file = YamlConfigFile.load(configDirectory.resolve("config.yml"), MusicRuntime.class, CONFIG_RESOURCE);
		bossBarEnabled = file.getBoolean("bossbar.enabled", true);
		packHolders.pack(file.getString("lyrics.effects-pack", "luna-lyrics-fx"));
		titleWidth = Math.max(8, file.getInt("bossbar.title-width", 32));
		stageSettings = new LyricsStage.Settings(
			file.getBoolean("lyrics.enabled", true) && file.getBoolean("lyrics.in-world", true),
			file.getBoolean("particles.enabled", true),
			file.getLong("lyrics.lead-millis", 200),
			Math.max(0, Math.min(2000, file.getLong("lyrics.voice-delay-millis", 120))),
			(float) Math.max(3, Math.min(16, file.getDouble("lyrics.distance", 6.5))),
			(float) Math.max(0.4, Math.min(4, file.getDouble("lyrics.scale", 1.5))),
			Math.max(60, file.getInt("lyrics.line-width", 110)),
			file.getBoolean("lyrics.glow", true),
			Math.max(LyricView.MIN_FOV, Math.min(LyricView.MAX_FOV, file.getInt("lyrics.fov", LyricView.DEFAULT_FOV)))
		);
		return MusicConfig.from(file, gameDirectory, configDirectory);
	}

	private MusicMessages loadMessages() {
		return new MusicMessages(YamlConfigFile.load(configDirectory.resolve("messages.yml"), MusicRuntime.class, MESSAGES_RESOURCE));
	}

	public void reload() {
		messages = loadMessages();
		engine.reload(loadConfig());
		stageFailed = false;
	}

	public MinecraftServer server() {
		return server;
	}

	public LunaLogger logger() {
		return logger;
	}

	public MusicEngine engine() {
		return engine;
	}

	public MusicMessages messages() {
		return messages;
	}

	public MusicMenu menu() {
		return menu;
	}

	public MusicActions actions() {
		return actions;
	}

	/** Take a player's floating lyrics down at once; they switched them off. */
	public void clearLyrics(UUID player) {
		stage.clear(player);
	}

	public ChatPrompts prompts() {
		return prompts;
	}

	// ----- who is asking -----

	public boolean isAdmin(CommandSourceStack source) {
		ServerPlayer player = source.getPlayer();
		return player == null || isAdmin(player);
	}

	public boolean isAdmin(ServerPlayer player) {
		if (permissions != null && permissions.isAvailable() && permissions.hasPermission(player.getUUID(), ADMIN_PERMISSION)) {
			return true;
		}

		return player.hasPermissions(2);
	}

	/** Whether a player may queue tracks; console always may. */
	public boolean mayRequest(CommandSourceStack source) {
		ServerPlayer player = source.getPlayer();

		if (player == null || isAdmin(player)) {
			return true;
		}

		if (permissions == null || !permissions.isAvailable()) {
			return true;
		}

		return permissions.hasPermissionOrDefault(player.getUUID(), REQUEST_PERMISSION, true);
	}

	public Requester requester(CommandSourceStack source) {
		ServerPlayer player = source.getPlayer();
		return player == null ? Requester.console() : requester(player);
	}

	public Requester requester(ServerPlayer player) {
		return new Requester(player.getUUID(), player.getGameProfile().getName(), isAdmin(player));
	}

	public SessionKey contextOf(CommandSourceStack source) {
		ServerPlayer player = source.getPlayer();
		return player == null ? SessionKey.SERVER : engine.contextOf(player.getUUID());
	}

	/** "Đài chung" or "nhóm <name>", as MiniMessage. */
	public String sessionLabel(SessionKey key) {
		if (key.isServer()) {
			return messages.mini("session.server", null);
		}

		String group = engine.labelOf(key);

		if (group == null || group.isBlank()) {
			return messages.mini("session.group-unnamed", null);
		}

		return messages.mini("session.group", MusicMessages.Args.of("group", group));
	}

	// ----- talking to players -----

	/** Send on the server thread, whatever thread the caller is on. */
	public void send(CommandSourceStack source, Component message) {
		server.execute(() -> source.sendSystemMessage(message));
	}

	public void send(UUID player, Component message) {
		server.execute(() -> {
			ServerPlayer online = server.getPlayerList().getPlayer(player);

			if (online != null) {
				online.sendSystemMessage(message);
			}
		});
	}

	/** Everyone who hears a session, plus the requester even if they do not. */
	public void announce(SessionKey key, TrackRequest request, Component message) {
		Set<UUID> recipients = new LinkedHashSet<>(engine.snapshot(key).map(snapshot -> snapshot.listeners()).orElse(Set.of()));

		if (request != null && request.requester().id() != null) {
			recipients.add(request.requester().id());
		}

		announceTo(recipients, message);
	}

	public void announceTo(Collection<UUID> players, Component message) {
		Set<UUID> copy = Set.copyOf(players);

		server.execute(() -> {
			for (UUID player : copy) {
				ServerPlayer online = server.getPlayerList().getPlayer(player);

				if (online != null) {
					online.sendSystemMessage(message);
				}
			}
		});
	}

	/**
	 * Tell a player why they will not hear anything, if they will not.
	 *
	 * @return whether a warning was sent
	 */
	public boolean warnIfDeaf(ServerPlayer player) {
		if (!engine.listening(player.getUUID())) {
			player.sendSystemMessage(messages.chat("voice.music-off", null));
			return true;
		}

		VoiceStatus status = engine.voiceStatus(player.getUUID());
		String key = switch (status) {
			case NO_SERVER -> "voice.no-server";
			case NOT_INSTALLED -> "voice.not-installed";
			case NOT_CONNECTED -> "voice.not-connected";
			case DISABLED -> "voice.disabled";
			case OK -> null;
		};

		if (key == null) {
			return false;
		}

		player.sendSystemMessage(messages.chat(key, null));
		return true;
	}

	// ----- lifecycle the bootstrap drives -----

	public void playerJoined(ServerPlayer player) {
		engine.playerJoined(player.getUUID(), player.getGameProfile().getName());
	}

	public void playerLeft(ServerPlayer player) {
		engine.playerLeft(player.getUUID());
		stage.forget(player.getUUID());
		packHolders.forget(player.getUUID());
		bossBars.forget(player);
		menu.forget(player.getUUID());

		if (prompts != null) {
			prompts.cancel(player.getUUID());
		}
	}

	/** The in-world lyrics settings from config.yml. */
	public LyricsStage.Settings stageSettings() {
		return stageSettings;
	}

	/** Whether this player has the lyrics effects pack loaded, so the stage may draw its effects. */
	public boolean lyricEffects(UUID player) {
		return packHolders.has(player);
	}

	/** Hear luna-pack's reports of who loaded which pack; null leaves every player on plain lyrics. */
	public void attachPackReports(PluginMessageBus<ServerPlayer, ServerPlayer> bus) {
		packHolders.log(line -> logger.info("[LyricsFx] " + line));
		packHolders.attach(bus);
	}

	/** Whether lyrics are drawn in the world at all, by config. */
	public boolean lyricsShown() {
		return stageSettings.lyrics() && !stageFailed;
	}

	/** Hearts around these players, for a like; any thread. */
	public void hearts(Collection<UUID> players) {
		Set<UUID> copy = Set.copyOf(players);
		server.execute(() -> {
			if (stageSettings.particles()) {
				stage.hearts(copy);
			}
		});
	}

	/** Call once per server tick, on the server thread. */
	public void tick() {
		ticks++;
		tickStage();

		// five times a second, so a scrolling title moves smoothly; the game only
		// sends a boss bar what changed, so a still bar costs nothing
		if (ticks % MusicBossBars.UPDATE_TICKS == 0) {
			bossBars.update(bossBarEnabled, titleWidth);
		}

		if (ticks % 20 == 0) {
			menu.refresh();
		}
	}

	/**
	 * The lyrics are decoration running inside the server's tick: a fault in
	 * them must cost the lyrics, never the tick. One failure is logged and the
	 * stage is switched off until the next reload.
	 */
	private void tickStage() {
		if (stageFailed) {
			return;
		}

		try {
			stage.tick(stageSettings);
		} catch (RuntimeException | Error failure) {
			stageFailed = true;
			logger.error("Lời bài hát gặp lỗi và đã tắt cho tới lần tải lại.", failure);

			try {
				stage.clear();
			} catch (RuntimeException | Error ignored) {
				// already failing; the lines die with their players' sessions
			}
		}
	}

	/** "1:12/3:42" in the time colours, as MiniMessage; elapsed only for a track with no length. */
	public String timeMini(long elapsedSeconds, dev.belikhun.luna.music.api.model.Track track) {
		MusicMessages.Args args = MusicMessages.Args.of()
			.text("elapsed", MusicFormat.clock(elapsedSeconds))
			.text("duration", MusicFormat.duration(track));
		return messages.mini(track.hasDuration() ? "time.known" : "time.live", args);
	}

	@Override
	public void close() {
		MusicVoiceBridge.detach(engine);
		packHolders.detach();
		stage.clear();
		menu.closeAll();
		bossBars.close();
		engine.close();
	}
}
