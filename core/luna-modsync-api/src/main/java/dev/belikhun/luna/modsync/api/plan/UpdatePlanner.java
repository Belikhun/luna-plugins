package dev.belikhun.luna.modsync.api.plan;

import dev.belikhun.luna.modsync.api.apply.OptionsFile;
import dev.belikhun.luna.modsync.api.format.FilePolicy;
import dev.belikhun.luna.modsync.api.format.ManifestFile;
import dev.belikhun.luna.modsync.api.format.PackManifest;
import dev.belikhun.luna.modsync.api.format.RetiredPath;
import dev.belikhun.luna.modsync.api.paths.PackPaths;
import dev.belikhun.luna.modsync.api.paths.SelfJar;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;

/**
 * Reconciles a game directory against a manifest. Nothing here writes; the result is
 * a plan the downloader and the Patcher carry out.
 */
public final class UpdatePlanner {
	private UpdatePlanner() {
	}

	/**
	 * Plans the update of a game directory to a release.
	 *
	 * @param gameDir  the game directory
	 * @param manifest the release, already verified
	 * @param hashes   the hash cache, keyed by pack path
	 * @return the plan
	 * @throws IOException when a file cannot be read, or a path escapes the directory
	 */
	public static UpdatePlan plan(Path gameDir, PackManifest manifest, HashCache hashes) throws IOException {
		return plan(gameDir, manifest, hashes, null);
	}

	/**
	 * Plans the update of a game directory to a release that may carry the mod itself.
	 *
	 * @param gameDir  the game directory
	 * @param manifest the release, already verified
	 * @param hashes   the hash cache, keyed by pack path
	 * @param selfJar  the running mod's jar, or null; when the release ships the mod and
	 *                 this jar sits under another name, it is deleted
	 * @return the plan
	 * @throws IOException when a file cannot be read, or a path escapes the directory
	 */
	public static UpdatePlan plan(Path gameDir, PackManifest manifest, HashCache hashes, Path selfJar) throws IOException {
		List<ManifestFile> place = new ArrayList<>();
		List<String> delete = new ArrayList<>();
		List<String> kept = new ArrayList<>();
		Set<String> shipped = new HashSet<>();
		int unchanged = 0;
		long downloadBytes = 0;

		for (ManifestFile file : manifest.fileList()) {
			shipped.add(file.path().toLowerCase(Locale.ROOT));

			Path target = PackPaths.resolve(gameDir, file.path());
			String current = hashes.hash(file.path(), target);

			if (file.sha512().equals(current)) {
				unchanged++;

				continue;
			}

			boolean write = current == null
				|| file.filePolicy() == FilePolicy.REPLACE
				|| file.previousHashes().contains(current);

			if (!write) {
				kept.add(file.path());

				continue;
			}

			place.add(file);
			downloadBytes += file.size();
		}

		for (RetiredPath retired : manifest.retiredList()) {
			// a path shipped again is the file loop's business, whatever was retired there
			if (shipped.contains(retired.path().toLowerCase(Locale.ROOT))) {
				continue;
			}

			Path target = PackPaths.resolve(gameDir, retired.path());
			String current = hashes.hash(retired.path(), target);

			if (current != null && retired.hashes().contains(current)) {
				delete.add(retired.path());
			}
		}

		boolean shipsSelf = manifest.fileList().stream().anyMatch((file) -> SelfJar.isModsyncJar(file.path()));

		if (shipsSelf) {
			for (String stale : staleCopies(gameDir, selfJar, shipped)) {
				if (!delete.contains(stale)) {
					delete.add(stale);
				}
			}
		}

		Map<String, String> options = OptionsFile.pending(gameDir.resolve(PackPaths.OPTIONS_FILE), manifest.optionMap());

		return new UpdatePlan(manifest.version(), place, delete, options, kept, unchanged, downloadBytes);
	}

	// every copy of the mod the release does not ship: the running jar under another
	// name, and any other mods/luna-modsync*.jar, which the loader would load twice
	private static List<String> staleCopies(Path gameDir, Path selfJar, Set<String> shipped) throws IOException {
		List<String> stale = new ArrayList<>();
		Path mods = gameDir.resolve("mods");

		if (Files.isDirectory(mods)) {
			try (Stream<Path> files = Files.list(mods)) {
				for (Path file : files.toList()) {
					String path = "mods/" + file.getFileName();

					if (Files.isRegularFile(file) && SelfJar.isModsyncJar(path) && !shipped.contains(path.toLowerCase(Locale.ROOT))) {
						stale.add(path);
					}
				}
			}
		}

		if (selfJar != null && Files.isRegularFile(selfJar)) {
			Path absolute = selfJar.toAbsolutePath().normalize();
			Path game = gameDir.toAbsolutePath().normalize();

			if (absolute.startsWith(game)) {
				String path = game.relativize(absolute).toString().replace('\\', '/');

				if (PackPaths.isAllowed(path) && !shipped.contains(path.toLowerCase(Locale.ROOT)) && !stale.contains(path)) {
					stale.add(path);
				}
			}
		}

		return stale;
	}
}
