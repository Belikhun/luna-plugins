package dev.belikhun.luna.music.forge.bootstrap;

import de.maxhenkel.voicechat.api.VoicechatServerApi;
import dev.belikhun.luna.core.api.dependency.DependencyManager;
import dev.belikhun.luna.core.api.logging.LunaLogger;
import dev.belikhun.luna.core.api.profile.PermissionService;
import dev.belikhun.luna.core.mc.LunaCore;
import dev.belikhun.luna.core.mc.logging.LunaLoggers;
import dev.belikhun.luna.core.mc.ui.ChatPrompts;
import dev.belikhun.luna.music.mc.MusicCommands;
import dev.belikhun.luna.music.mc.MusicRuntime;
import dev.belikhun.luna.music.mc.voice.LunaMusicVoicechatPlugin;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.event.RegisterCommandsEvent;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.event.entity.player.PlayerEvent;
import net.minecraftforge.event.server.ServerStoppingEvent;
import net.minecraftforge.eventbus.api.EventPriority;
import net.minecraftforge.fml.ModContainer;
import net.minecraftforge.fml.ModList;
import net.minecraftforge.fml.loading.FMLPaths;
import net.minecraftforge.server.ServerLifecycleHooks;

import java.lang.reflect.Field;
import java.nio.file.Path;
import java.util.Optional;
import java.util.concurrent.TimeUnit;

/**
 * Luna Music started inside a server that is already running, without FML.
 *
 * Reached from a java agent that loads this jar through a child of the game's
 * class loader, for the case where the mod is deployed but the server cannot be
 * restarted yet. It does by hand what the normal bootstrap gets from FML:
 * listeners go on the event bus as plain consumers (no annotation scan), the
 * commands go straight into the live dispatcher and the tree is resent to every
 * player, and voice chat's server API is borrowed from luna-core's own voice
 * plugin, because voice chat discovers plugins only at boot.
 *
 * The next real start loads the same jar through FML and none of this runs.
 */
public final class LunaMusicLive {
	private static volatile MusicRuntime runtime;

	private LunaMusicLive() {
	}

	/**
	 * Start Luna Music in the running server. Blocks until it has started on the
	 * server thread, then reports what it did.
	 *
	 * @return one line for the agent to print
	 */
	public static String inject() throws Exception {
		MinecraftServer server = ServerLifecycleHooks.getCurrentServer();

		if (server == null) {
			return "FAIL no running server";
		}

		if (runtime != null) {
			return "FAIL already injected";
		}

		return server.submit(() -> {
			String stopped = stopLoadedMod();
			String started = start(server);

			return stopped.isEmpty()
				? started
				: started + " (" + stopped + ")";
		}).get(60, TimeUnit.SECONDS);
	}

	/**
	 * Shut down the copy FML loaded at boot, if there is one. Its runtime is an
	 * instance field of its own mod object, a different class from ours, so the
	 * agent's static eject never reaches it and two engines would play at once.
	 * Its listeners check that field first, so clearing it quiets them; its
	 * command nodes are taken over by ours when we register.
	 */
	private static String stopLoadedMod() {
		try {
			Optional<? extends ModContainer> container = ModList.get().getModContainerById(LunaMusicForgeMod.MOD_ID);

			if (container.isEmpty()) {
				return "";
			}

			Object mod = container.get().getMod();

			if (mod == null) {
				return "";
			}

			Field field = mod.getClass().getDeclaredField("runtime");
			field.setAccessible(true);
			Object current = field.get(mod);

			if (current == null) {
				return "";
			}

			field.set(mod, null);
			current.getClass().getMethod("close").invoke(current);
			return "stopped the FML-loaded copy";
		} catch (ReflectiveOperationException | RuntimeException exception) {
			return "could not stop the FML-loaded copy: " + exception;
		}
	}

	/**
	 * Shut this copy down so a newer one can be injected over it. Its classes
	 * stay loaded and its listeners stay registered, but every one of them
	 * checks {@link #runtime} first, so they go quiet; the newer copy's commands
	 * replace this one's in the dispatcher, node by node.
	 *
	 * @return one line for the agent to print
	 */
	public static String eject() throws Exception {
		MinecraftServer server = ServerLifecycleHooks.getCurrentServer();
		MusicRuntime current = runtime;

		if (current == null) {
			return "nothing to eject";
		}

		runtime = null;

		if (server == null) {
			current.close();
			return "ejected (no server)";
		}

		return server.submit(() -> {
			current.close();
			return "ejected";
		}).get(60, TimeUnit.SECONDS);
	}

	private static String start(MinecraftServer server) {
		LunaLogger logger = LunaLoggers.create("LunaMusic", true);

		if (!LunaCore.isReady()) {
			return "FAIL LunaCore is not ready";
		}

		DependencyManager dependencies = LunaCore.services().dependencyManager();
		PermissionService permissions = dependencies.resolveOptional(PermissionService.class).orElse(null);
		ChatPrompts prompts = dependencies.resolveOptional(ChatPrompts.class).orElse(null);
		Path configDirectory = FMLPaths.CONFIGDIR.get().resolve(LunaMusicForgeMod.MOD_ID);
		Path gameDirectory = FMLPaths.GAMEDIR.get();
		MusicRuntime started = MusicRuntime.start(server, logger, configDirectory, gameDirectory, permissions, prompts);
		started.attachPackReports(LunaMusicForgeMod.packReports(dependencies));
		runtime = started;

		MinecraftForge.EVENT_BUS.addListener(EventPriority.NORMAL, false, TickEvent.ServerTickEvent.class, event -> {
			MusicRuntime current = runtime;

			if (event.phase == TickEvent.Phase.END && current != null) {
				current.tick();
			}
		});
		MinecraftForge.EVENT_BUS.addListener(EventPriority.NORMAL, false, PlayerEvent.PlayerLoggedInEvent.class, event -> {
			MusicRuntime current = runtime;

			if (current != null && event.getEntity() instanceof ServerPlayer player) {
				current.playerJoined(player);
			}
		});
		MinecraftForge.EVENT_BUS.addListener(EventPriority.NORMAL, false, PlayerEvent.PlayerLoggedOutEvent.class, event -> {
			MusicRuntime current = runtime;

			if (current != null && event.getEntity() instanceof ServerPlayer player) {
				current.playerLeft(player);
			}
		});
		MinecraftForge.EVENT_BUS.addListener(EventPriority.NORMAL, false, ServerStoppingEvent.class, event -> {
			MusicRuntime current = runtime;
			runtime = null;

			if (current != null) {
				current.close();
			}
		});

		new MusicCommands(() -> runtime).register(server.getCommands().getDispatcher());

		// /reload builds a fresh dispatcher and asks every listener for its
		// commands again; without this only the FML copy answers, and that copy
		// was stopped above, so /music would say it is not ready. LOWEST runs
		// after the FML copy, and the newest injected copy last, so its nodes win.
		MinecraftForge.EVENT_BUS.addListener(EventPriority.LOWEST, false, RegisterCommandsEvent.class, event -> {
			if (runtime != null) {
				new MusicCommands(() -> runtime).register(event.getDispatcher());
			}
		});

		for (ServerPlayer player : server.getPlayerList().getPlayers()) {
			server.getCommands().sendCommands(player);
		}

		String voice;

		try {
			VoicechatServerApi api = borrowVoiceApi();

			if (api == null) {
				voice = "voice chat not running";
			} else {
				LunaMusicVoicechatPlugin.attachLive(api);
				voice = "voice attached";
			}
		} catch (ReflectiveOperationException | RuntimeException exception) {
			logger.error("Không lấy được API voice chat từ LunaCore.", exception);
			voice = "voice FAILED: " + exception;
		}

		logger.success("LunaMusic đã được nạp nóng vào máy chủ đang chạy (" + voice + ").");
		return "OK started; " + server.getPlayerList().getPlayerCount() + " players; " + voice;
	}

	/**
	 * The server API luna-core's own voice plugin was handed at boot. Read by
	 * reflection because the holder is package-private in luna-core, which is
	 * fine for a one-off: luna-core's jar is an automatic module, open to us.
	 */
	private static VoicechatServerApi borrowVoiceApi() throws ReflectiveOperationException {
		Class<?> plugin = Class.forName("dev.belikhun.luna.core.mc.voicechat.SimpleVoiceChatPlugin", true, LunaMusicLive.class.getClassLoader());
		Field providerField = plugin.getDeclaredField("PROVIDER");
		providerField.setAccessible(true);
		Object provider = providerField.get(null);
		Field apiField = provider.getClass().getDeclaredField("serverApi");
		apiField.setAccessible(true);
		return (VoicechatServerApi) apiField.get(provider);
	}
}
