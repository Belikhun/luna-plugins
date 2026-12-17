package dev.belikhun.luna.modsync.forge.client;

import dev.belikhun.luna.modsync.api.client.Hello;
import dev.belikhun.luna.modsync.api.client.PackClient;
import dev.belikhun.luna.modsync.api.client.ReconnectTarget;
import dev.belikhun.luna.modsync.forge.HelloCodec;
import dev.belikhun.luna.modsync.forge.LunaModsyncForgeMod;
import dev.belikhun.luna.modsync.forge.ModsyncChannel;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.ConnectScreen;
import net.minecraft.client.gui.screens.DisconnectedScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.client.gui.screens.multiplayer.JoinMultiplayerScreen;
import net.minecraft.client.multiplayer.ServerData;
import net.minecraft.client.multiplayer.resolver.ServerAddress;
import net.minecraft.network.chat.Component;
import net.minecraftforge.client.event.ClientChatReceivedEvent;
import net.minecraftforge.client.event.ScreenEvent;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.loading.FMLPaths;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.Optional;

/**
 * The player's half. It never polls: the server's gate says which release it wants,
 * in a disconnect reason (enforce) or a chat line (warn), and this picks it up there.
 */
public final class ClientSide {
	private static PackClient client;
	private static boolean titleSeen;
	private static int promptedFor;

	private ClientSide() {
	}

	/**
	 * Registers the channel with this directory's pack and release, and the hooks.
	 */
	public static void init() {
		client = new PackClient(FMLPaths.GAMEDIR.get(), LunaModsyncForgeMod.LOADER, LunaModsyncForgeMod.minecraft(), LunaModsyncForgeMod.userAgent("client"), LunaModsyncForgeMod.downloadKey(), LunaModsyncForgeMod.jar());
		ModsyncChannel.register(ModsyncChannel.clientVersion(client.state()));
		MinecraftForge.EVENT_BUS.register(ClientSide.class);
	}

	static PackClient client() {
		return client;
	}

	@SubscribeEvent
	public static void onScreenOpening(ScreenEvent.Opening event) {
		Screen screen = event.getNewScreen();

		if (screen instanceof DisconnectedScreen disconnected) {
			Optional<Hello> hello = helloIn(disconnected);

			if (hello.isPresent()) {
				event.setNewScreen(new UpdateScreen(hello.get(), backTo(disconnected), false));
			}

			return;
		}

		if (screen instanceof TitleScreen title && !titleSeen) {
			titleSeen = true;

			Screen next = atStartup(title);

			if (next != null) {
				event.setNewScreen(next);
			}
		}
	}

	@SubscribeEvent
	public static void onChat(ClientChatReceivedEvent event) {
		Optional<Hello> hello = HelloCodec.find(event.getMessage());

		if (hello.isEmpty() || promptedFor == hello.get().version()) {
			return;
		}

		PackClient.Verdict verdict = client.judge(hello.get());

		if (verdict == PackClient.Verdict.UP_TO_DATE || verdict == PackClient.Verdict.AHEAD) {
			return;
		}

		// once per release a session: a warn-mode server repeats itself on every join
		promptedFor = hello.get().version();

		Minecraft minecraft = Minecraft.getInstance();

		minecraft.execute(() -> minecraft.setScreen(new UpdateScreen(hello.get(), null, true)));
	}

	/**
	 * Joins a server as the server list would.
	 *
	 * @param host address, with or without a port
	 */
	static void join(String host) {
		Minecraft minecraft = Minecraft.getInstance();
		ServerData data = new ServerData(host, host, false);

		ConnectScreen.startConnecting(new JoinMultiplayerScreen(new TitleScreen()), minecraft, ServerAddress.parseString(host), data, false);
	}

	// an unfinished update comes first; otherwise rejoin the server an update left
	private static Screen atStartup(TitleScreen title) {
		if (client.pending().isPresent()) {
			return UpdateScreen.unfinished(client.lastFailure().orElse(null));
		}

		Optional<ReconnectTarget> target = ReconnectTarget.take(client.stateDir());

		if (target.isPresent()) {
			String host = target.get().port() == 25565
				? target.get().host()
				: target.get().host() + ":" + target.get().port();

			Minecraft.getInstance().execute(() -> join(host));
		}

		return null;
	}

	// DisconnectedScreen keeps its reason private and offers no getter; it is the one
	// instance field of type Component that is not the button label, so every such
	// field is searched rather than relying on a name that differs between mappings
	private static Optional<Hello> helloIn(DisconnectedScreen screen) {
		for (Field field : DisconnectedScreen.class.getDeclaredFields()) {
			if (Modifier.isStatic(field.getModifiers()) || !Component.class.isAssignableFrom(field.getType())) {
				continue;
			}

			try {
				field.setAccessible(true);

				Optional<Hello> hello = HelloCodec.find((Component) field.get(screen));

				if (hello.isPresent()) {
					return hello;
				}
			} catch (ReflectiveOperationException | RuntimeException e) {
				LunaModsyncForgeMod.LOGGER.debug("cannot read a disconnect reason field", e);
			}
		}

		return Optional.empty();
	}

	private static Screen backTo(DisconnectedScreen screen) {
		for (Field field : DisconnectedScreen.class.getDeclaredFields()) {
			if (!Modifier.isStatic(field.getModifiers()) && Screen.class.isAssignableFrom(field.getType())) {
				try {
					field.setAccessible(true);

					Object parent = field.get(screen);

					if (parent instanceof Screen value) {
						return value;
					}
				} catch (ReflectiveOperationException | RuntimeException ignored) {
					// fall through to the server list
				}
			}
		}

		return new JoinMultiplayerScreen(new TitleScreen());
	}
}
