package dev.belikhun.luna.modsync.api.paths;

import dev.belikhun.luna.modsync.api.crypto.Hashes;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * The mod's own jar inside a pack. A release carries the server's build under one
 * name per loader and game version, so a client updates itself like any other mod;
 * every other {@code mods/luna-modsync*.jar} is a copy that has to go, or the loader
 * finds the mod twice and refuses to start.
 */
public final class SelfJar {
	private static final Pattern JAR = Pattern.compile("mods/luna-modsync[^/]*\\.jar");

	private SelfJar() {
	}

	/**
	 * The name a release ships the mod under.
	 *
	 * @param loader    loader id
	 * @param minecraft game version
	 * @return a file name such as {@code luna-modsync-forge-1.20.1.jar}
	 */
	public static String fileName(String loader, String minecraft) {
		return "luna-modsync-" + loader + "-" + minecraft + ".jar";
	}

	/**
	 * Whether a pack path is a copy of this mod.
	 *
	 * @param path forward-slash path relative to the game directory
	 * @return true for {@code mods/luna-modsync*.jar}, in any case
	 */
	public static boolean isModsyncJar(String path) {
		return JAR.matcher(path.toLowerCase(Locale.ROOT)).matches();
	}

	/**
	 * Puts the running build into a client tree under its release name and removes
	 * any other copy there.
	 *
	 * @param clientTree the pack's client tree
	 * @param jar        the running mod's jar; a directory (a development run) is ignored
	 * @param fileName   from {@link #fileName(String, String)}
	 * @return what changed, one line each; empty when the tree already held this build
	 * @throws IOException when the tree cannot be written
	 */
	public static List<String> install(Path clientTree, Path jar, String fileName) throws IOException {
		List<String> changes = new ArrayList<>();

		if (jar == null || !Files.isRegularFile(jar)) {
			return changes;
		}

		Path mods = Files.createDirectories(clientTree.resolve("mods"));
		Path target = mods.resolve(fileName);

		try (Stream<Path> files = Files.list(mods)) {
			for (Path file : files.toList()) {
				String name = file.getFileName().toString();

				if (!name.equals(fileName) && isModsyncJar("mods/" + name) && Files.isRegularFile(file)) {
					Files.delete(file);
					changes.add("removed mods/" + name);
				}
			}
		}

		if (Files.isRegularFile(target) && Hashes.sha512(target).equals(Hashes.sha512(jar))) {
			return changes;
		}

		Path part = mods.resolve(fileName + ".part");

		Files.copy(jar, part, StandardCopyOption.REPLACE_EXISTING);
		Files.move(part, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
		changes.add("installed mods/" + fileName);

		return changes;
	}
}
