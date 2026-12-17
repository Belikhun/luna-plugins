package dev.belikhun.luna.modsync.forge;

import dev.belikhun.luna.modsync.api.format.ClientState;
import dev.belikhun.luna.modsync.api.format.ModsyncJson;
import net.minecraft.resources.ResourceLocation;
import net.minecraftforge.network.NetworkRegistry;
import net.minecraftforge.network.simple.SimpleChannel;

import java.lang.reflect.Field;
import java.util.Optional;

/**
 * How a client tells the server which release it has, with no packet of its own.
 *
 * <p>Every Forge client sends the server its channels and their version strings in
 * the login handshake (the mod list reply), whatever proxy sits between them, and a
 * server can read them from the connection before letting the player in. So the
 * client registers this channel with its pack and release as the version:
 * {@code ms1|apocalypssia|7}, or {@code ms1|-} with no pack yet. A client without the
 * mod has no such channel. Both sides accept any version, so FML never refuses a
 * connection over it: the gate decides, and says why.
 *
 * <p>Forge reads a channel's version once, at registration. A client's release
 * changes across the restart an update takes, so that is normally right; the one
 * update that needs no restart rewrites it ({@link #refresh}).
 */
public final class ModsyncChannel {
	/** The channel's name. */
	public static final ResourceLocation NAME = new ResourceLocation(LunaModsyncForgeMod.MOD_ID, "state");

	/** What a dedicated server registers. */
	public static final String SERVER_VERSION = "ms1|server";

	private static final String PREFIX = "ms1|";
	private static final String NO_PACK = PREFIX + "-";

	private static SimpleChannel channel;

	/**
	 * What a client reported.
	 *
	 * @param hasMod  whether the channel was there at all
	 * @param pack    pack id, null without a pack
	 * @param version release, 0 without a pack
	 */
	public record Reported(boolean hasMod, String pack, int version) {
		/** A client without the mod. */
		public static final Reported MISSING = new Reported(false, null, 0);
	}

	private ModsyncChannel() {
	}

	/**
	 * Registers the channel with a version string.
	 *
	 * @param version what this side offers
	 */
	public static void register(String version) {
		channel = NetworkRegistry.newSimpleChannel(NAME, () -> version, remote -> true, remote -> true);
	}

	/**
	 * The version string a client offers for its state.
	 *
	 * @param state the pack this game directory has
	 * @return the version string
	 */
	public static String clientVersion(Optional<ClientState> state) {
		return state
			.map(value -> PREFIX + value.pack() + "|" + value.version())
			.orElse(NO_PACK);
	}

	/**
	 * Reads a client's version string.
	 *
	 * @param raw the string from the connection, null when the channel is absent
	 * @return what it says
	 */
	public static Reported parse(String raw) {
		if (raw == null || !raw.startsWith(PREFIX)) {
			return Reported.MISSING;
		}

		String[] parts = raw.split("\\|");

		if (parts.length != 3 || !ModsyncJson.isPackId(parts[1])) {
			return new Reported(true, null, 0);
		}

		try {
			return new Reported(true, parts[1], Integer.parseInt(parts[2]));
		} catch (NumberFormatException e) {
			return new Reported(true, null, 0);
		}
	}

	/**
	 * Rewrites the version the client offers, for an update that did not restart the
	 * game. Forge keeps it in a final field and exposes no setter; Forge's jar is an
	 * automatic module, so its packages are open to reflection.
	 *
	 * @param version the new version string
	 * @return true when it took; false means the game must restart for the server to see it
	 */
	public static boolean refresh(String version) {
		if (channel == null) {
			return false;
		}

		try {
			Field instanceField = SimpleChannel.class.getDeclaredField("instance");

			instanceField.setAccessible(true);

			Object instance = instanceField.get(channel);
			Field versionField = instance.getClass().getDeclaredField("networkProtocolVersion");

			versionField.setAccessible(true);
			versionField.set(instance, version);

			return true;
		} catch (ReflectiveOperationException | RuntimeException e) {
			LunaModsyncForgeMod.LOGGER.warn("cannot update the channel version in place: {}", e.toString());

			return false;
		}
	}
}
