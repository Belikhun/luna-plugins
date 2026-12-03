package dev.belikhun.luna.messenger.mc.share;

import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;

import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

/**
 * What the messenger runtime asks of the chat share support, when a loader
 * supplies it.
 *
 * The runtime is compiled by every loader and every game line, and showing an
 * item in chat touches the parts of the game that moved the most between them
 * (hover events, tooltips, item serialization). So the runtime only knows this
 * interface, and a loader whose game line the implementation is written for
 * installs one. Where none is installed the share keywords that need a backend
 * stay as the player typed them, and everything else works as before.
 */
public interface ChatShareHooks {
	AtomicReference<ChatShareHooks> ACTIVE = new AtomicReference<>();

	/**
	 * Take the share config if that is what this result carries.
	 *
	 * @return true when it was the config, and so is not a line to show anyone
	 */
	boolean acceptConfig(Map<String, String> metadata);

	/** The values this message needs from the backend, to send along with it. */
	Map<String, String> capture(ServerPlayer player, String message);

	/** Render a line from the proxy, hovers and clicks included; null to use the plain renderer. */
	Component render(String miniMessage);
}
