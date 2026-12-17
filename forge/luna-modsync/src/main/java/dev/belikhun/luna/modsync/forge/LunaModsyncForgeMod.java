package dev.belikhun.luna.modsync.forge;

import com.mojang.logging.LogUtils;
import dev.belikhun.luna.modsync.forge.server.ServerSide;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.fml.DistExecutor;
import net.minecraftforge.fml.IExtensionPoint;
import net.minecraftforge.fml.ModList;
import net.minecraftforge.fml.ModLoadingContext;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.loading.FMLEnvironment;
import net.minecraftforge.fml.loading.FMLLoader;
import net.minecraftforge.network.NetworkConstants;
import org.slf4j.Logger;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;

/**
 * luna-modsync for Forge 1.20.1. On a dedicated server it is the gate and the
 * authoring commands; in a player's game it is the updater. Both halves read the
 * client's pack version from {@link ModsyncChannel}.
 */
@Mod(LunaModsyncForgeMod.MOD_ID)
public final class LunaModsyncForgeMod {
	/** The mod id, which also names the channel. */
	public static final String MOD_ID = "lunamodsync";

	/** The loader id manifests use for this platform. */
	public static final String LOADER = "forge";

	/** The mod's log. */
	public static final Logger LOGGER = LogUtils.getLogger();

	/**
	 * Wires the half that belongs to this side.
	 */
	public LunaModsyncForgeMod() {
		// a client without the mod must still see the server as joinable in its list:
		// the gate, not FML's list check, is what turns it away, and with a message
		ModLoadingContext.get().registerExtensionPoint(IExtensionPoint.DisplayTest.class, () -> new IExtensionPoint.DisplayTest(
			() -> NetworkConstants.IGNORESERVERONLY,
			(remoteVersion, isServer) -> true
		));

		if (FMLEnvironment.dist == Dist.DEDICATED_SERVER) {
			ModsyncChannel.register(ModsyncChannel.SERVER_VERSION);
			MinecraftForge.EVENT_BUS.register(new ServerSide());

			return;
		}

		DistExecutor.unsafeRunWhenOn(Dist.CLIENT, () -> () -> dev.belikhun.luna.modsync.forge.client.ClientSide.init());
	}

	/**
	 * The mod's own version.
	 *
	 * @return the version from mods.toml
	 */
	public static String version() {
		return ModList.get()
			.getModContainerById(MOD_ID)
			.map(container -> container.getModInfo().getVersion().toString())
			.orElse("unknown");
	}

	/**
	 * Sent with every request this mod makes.
	 *
	 * @param side {@code client} or {@code server}
	 * @return the user agent
	 */
	public static String userAgent(String side) {
		return "luna-modsync/" + version() + " (" + LOADER + " " + minecraft() + "; " + side + ")";
	}

	/**
	 * The running game version.
	 *
	 * @return e.g. {@code 1.20.1}
	 */
	public static String minecraft() {
		return FMLLoader.versionInfo().mcVersion();
	}

	/**
	 * The running Forge build.
	 *
	 * @return e.g. {@code 47.4.21}
	 */
	public static String loaderVersion() {
		return FMLLoader.versionInfo().forgeVersion();
	}

	/**
	 * The mod's jar, which the Patcher runs from.
	 *
	 * @return the jar (a directory in development)
	 */
	public static Path jar() {
		return ModList.get().getModFileById(MOD_ID).getFile().getFilePath();
	}

	/**
	 * The file host's download key, built into the jar; blobs on luna-dl are closed
	 * without it.
	 *
	 * @return the key, or null when this build carries none
	 */
	public static String downloadKey() {
		try (InputStream in = LunaModsyncForgeMod.class.getResourceAsStream("/lunamodsync/download.key")) {
			if (in == null) {
				return null;
			}

			String key = new String(in.readAllBytes(), StandardCharsets.US_ASCII).trim();

			return key.isEmpty()
				? null
				: key;
		} catch (IOException e) {
			return null;
		}
	}
}
