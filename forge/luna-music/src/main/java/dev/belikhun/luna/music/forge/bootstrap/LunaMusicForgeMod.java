package dev.belikhun.luna.music.forge.bootstrap;

import dev.belikhun.luna.core.api.dependency.DependencyManager;
import dev.belikhun.luna.core.api.messaging.PluginMessageBus;
import dev.belikhun.luna.core.api.logging.LunaLogger;
import dev.belikhun.luna.core.api.profile.PermissionService;
import dev.belikhun.luna.core.mc.LunaCore;
import dev.belikhun.luna.core.mc.logging.LunaLoggers;
import dev.belikhun.luna.core.mc.ui.ChatPrompts;
import dev.belikhun.luna.music.mc.MusicCommands;
import dev.belikhun.luna.music.mc.MusicRuntime;
import net.minecraft.server.level.ServerPlayer;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.event.RegisterCommandsEvent;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.event.entity.player.PlayerEvent;
import net.minecraftforge.event.server.ServerStartedEvent;
import net.minecraftforge.event.server.ServerStoppingEvent;
import net.minecraftforge.eventbus.api.EventPriority;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.ModList;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.loading.FMLPaths;

import java.nio.file.Path;

/**
 * Luna Music as a Forge mod: the event wiring around the shared trunk.
 */
@Mod(LunaMusicForgeMod.MOD_ID)
public final class LunaMusicForgeMod {
	public static final String MOD_ID = "lunamusic";

	private final LunaLogger logger;
	private final MusicCommands commands;
	private volatile MusicRuntime runtime;

	public LunaMusicForgeMod() {
		this.logger = LunaLoggers.create("LunaMusic", true);
		this.commands = new MusicCommands(() -> runtime);
		MinecraftForge.EVENT_BUS.register(this);
	}

	@SubscribeEvent(priority = EventPriority.LOWEST)
	public void onServerStarted(ServerStartedEvent event) {
		if (!LunaCore.isReady()) {
			logger.error("LunaCore chưa sẵn sàng. LunaMusic sẽ không khởi động.");
			return;
		}

		if (!ModList.get().isLoaded("voicechat")) {
			logger.warn("Không có Simple Voice Chat. LunaMusic vẫn nhận yêu cầu nhưng không ai nghe được.");
		}

		DependencyManager dependencies = LunaCore.services().dependencyManager();
		PermissionService permissions = dependencies.resolveOptional(PermissionService.class).orElse(null);
		ChatPrompts prompts = dependencies.resolveOptional(ChatPrompts.class).orElse(null);
		Path configDirectory = FMLPaths.CONFIGDIR.get().resolve(MOD_ID);
		Path gameDirectory = FMLPaths.GAMEDIR.get();

		try {
			runtime = MusicRuntime.start(event.getServer(), logger, configDirectory, gameDirectory, permissions, prompts);
			runtime.attachPackReports(packReports(dependencies));
			logger.success("LunaMusic đã sẵn sàng.");
		} catch (RuntimeException exception) {
			logger.error("Không khởi động được LunaMusic.", exception);
		}
	}

	/** The proxy messaging bus luna-core runs, through which luna-pack says who loaded the lyrics pack. */
	@SuppressWarnings("unchecked")
	static PluginMessageBus<ServerPlayer, ServerPlayer> packReports(DependencyManager dependencies) {
		return (PluginMessageBus<ServerPlayer, ServerPlayer>) dependencies.resolveOptional(PluginMessageBus.class).orElse(null);
	}

	@SubscribeEvent
	public void onRegisterCommands(RegisterCommandsEvent event) {
		commands.register(event.getDispatcher());
	}

	@SubscribeEvent
	public void onServerTick(TickEvent.ServerTickEvent event) {
		// 1.20.1 fires one event with a phase; END is neoforge's Post
		if (event.phase != TickEvent.Phase.END) {
			return;
		}

		MusicRuntime current = runtime;

		if (current != null) {
			current.tick();
		}
	}

	@SubscribeEvent
	public void onPlayerLoggedIn(PlayerEvent.PlayerLoggedInEvent event) {
		MusicRuntime current = runtime;

		if (current != null && event.getEntity() instanceof ServerPlayer player) {
			current.playerJoined(player);
		}
	}

	@SubscribeEvent
	public void onPlayerLoggedOut(PlayerEvent.PlayerLoggedOutEvent event) {
		MusicRuntime current = runtime;

		if (current != null && event.getEntity() instanceof ServerPlayer player) {
			current.playerLeft(player);
		}
	}

	@SubscribeEvent
	public void onServerStopping(ServerStoppingEvent event) {
		MusicRuntime current = runtime;
		runtime = null;

		if (current != null) {
			current.close();
		}
	}
}
