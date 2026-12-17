package dev.belikhun.luna.modsync.api.release;

import dev.belikhun.luna.modsync.api.format.FilePolicy;
import dev.belikhun.luna.modsync.api.format.FormatException;
import dev.belikhun.luna.modsync.api.format.ManifestFile;
import dev.belikhun.luna.modsync.api.format.ModsyncJson;
import dev.belikhun.luna.modsync.api.format.PackManifest;
import dev.belikhun.luna.modsync.api.format.PackPatch;
import dev.belikhun.luna.modsync.api.format.PatchOp;
import dev.belikhun.luna.modsync.api.format.RetiredPath;
import dev.belikhun.luna.modsync.api.paths.PackPaths;
import dev.belikhun.luna.modsync.api.plan.HashCache;

import java.io.IOException;
import java.nio.file.FileVisitOption;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.stream.Stream;

/**
 * Turns the server's client tree into a release: the manifest players reconcile
 * against, and the patch that records what changed since the release before.
 */
public final class ReleaseBuilder {
	/**
	 * What a scan found.
	 *
	 * @param files   files to ship, sorted by path
	 * @param skipped paths left out, with the reason
	 */
	public record Scan(List<LocalFile> files, Map<String, String> skipped) {
		/**
		 * Total bytes of {@link #files()}.
		 *
		 * @return bytes
		 */
		public long totalBytes() {
			long total = 0;

			for (LocalFile file : files) {
				total += file.size();
			}

			return total;
		}
	}

	/**
	 * A built release.
	 *
	 * @param manifest the new manifest
	 * @param patch    what it changed
	 */
	public record Release(PackManifest manifest, PackPatch patch) {
	}

	private ReleaseBuilder() {
	}

	/**
	 * Hashes every file of a client tree and gives each its policy. Symbolic links
	 * and paths a pack may not name are skipped, with the reason.
	 *
	 * @param tree       the client tree
	 * @param definition the pack definition
	 * @param hashes     hash cache, keyed by pack path
	 * @return the scan
	 * @throws IOException when the tree cannot be read
	 */
	public static Scan scan(Path tree, PackDefinition definition, HashCache hashes) throws IOException {
		List<LocalFile> files = new ArrayList<>();
		Map<String, String> skipped = new TreeMap<>();

		if (!Files.isDirectory(tree)) {
			return new Scan(files, skipped);
		}

		List<Path> paths;

		try (Stream<Path> walk = Files.walk(tree)) {
			paths = walk.filter(path -> !path.equals(tree)).sorted().toList();
		}

		for (Path path : paths) {
			String relative = PackPaths.relative(tree, path);

			if (Files.isSymbolicLink(path)) {
				skipped.put(relative, "symbolic link");

				continue;
			}

			if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) {
				continue;
			}

			try {
				PackPaths.validate(relative);
			} catch (FormatException e) {
				skipped.put(relative, e.getMessage());

				continue;
			}

			FilePolicy policy = definition.policyFor(relative);

			if (policy == null) {
				skipped.put(relative, "excluded by a rule");

				continue;
			}

			String sha512 = hashes.hash(relative, path);

			files.add(new LocalFile(relative, path, sha512, Files.size(path), policy));
		}

		files.sort(Comparator.comparing(LocalFile::path));

		return new Scan(files, skipped);
	}

	/**
	 * Builds the next release.
	 *
	 * @param definition the pack definition
	 * @param files      the scanned files
	 * @param urls       download sources per content hash; every file needs one
	 * @param previous   the release before, or null for the first
	 * @param notes      what the author wrote, may be empty
	 * @param now        release time
	 * @return the manifest and the patch
	 */
	public static Release build(PackDefinition definition, List<LocalFile> files, Map<String, List<String>> urls, PackManifest previous, String notes, Instant now) {
		Map<String, ManifestFile> before = new LinkedHashMap<>();
		Map<String, RetiredPath> retiredBefore = new LinkedHashMap<>();

		if (previous != null) {
			for (ManifestFile file : previous.fileList()) {
				before.put(file.path(), file);
			}

			for (RetiredPath retired : previous.retiredList()) {
				retiredBefore.put(retired.path(), retired);
			}
		}

		List<ManifestFile> manifestFiles = new ArrayList<>();
		List<PatchOp> ops = new ArrayList<>();
		Set<String> shipped = new LinkedHashSet<>();
		long downloadBytes = 0;

		for (LocalFile local : files) {
			List<String> sources = urls.get(local.sha512());

			if (sources == null || sources.isEmpty()) {
				throw new IllegalArgumentException("no download source for " + local.path());
			}

			ManifestFile old = before.get(local.path());
			Set<String> history = new LinkedHashSet<>();

			if (old != null) {
				history.addAll(old.previousHashes());
				history.add(old.sha512());
			} else if (retiredBefore.containsKey(local.path())) {
				history.addAll(retiredBefore.get(local.path()).hashes());
			}

			history.remove(local.sha512());

			ManifestFile entry = new ManifestFile(local.path(), local.sha512(), local.size(), local.policy().id(), List.copyOf(sources), List.copyOf(history));

			manifestFiles.add(entry);
			shipped.add(local.path());

			if (old == null) {
				ops.add(PatchOp.add(entry));
				downloadBytes += entry.size();
			} else if (!old.sha512().equals(entry.sha512()) || old.filePolicy() != entry.filePolicy()) {
				ops.add(PatchOp.replace(entry));

				if (!old.sha512().equals(entry.sha512())) {
					downloadBytes += entry.size();
				}
			}
		}

		Map<String, RetiredPath> retired = new LinkedHashMap<>();

		for (RetiredPath old : retiredBefore.values()) {
			if (!shipped.contains(old.path())) {
				retired.put(old.path(), old);
			}
		}

		for (ManifestFile old : before.values()) {
			if (shipped.contains(old.path())) {
				continue;
			}

			Set<String> hashes = new LinkedHashSet<>(old.previousHashes());

			hashes.add(old.sha512());
			retired.put(old.path(), new RetiredPath(old.path(), List.copyOf(hashes)));
			ops.add(PatchOp.delete(old.path()));
		}

		Map<String, String> optionsBefore = previous == null
			? Map.of()
			: previous.optionMap();
		Map<String, String> options = new TreeMap<>(definition.optionMap());

		for (Map.Entry<String, String> entry : options.entrySet()) {
			if (!Objects.equals(optionsBefore.get(entry.getKey()), entry.getValue())) {
				ops.add(PatchOp.option(entry.getKey(), entry.getValue()));
			}
		}

		for (String key : optionsBefore.keySet()) {
			if (!options.containsKey(key)) {
				ops.add(PatchOp.option(key, null));
			}
		}

		int version = previous == null
			? 1
			: previous.version() + 1;
		String created = now.toString();
		PackManifest manifest = new PackManifest(
			ModsyncJson.FORMAT,
			definition.pack(),
			version,
			definition.loader(),
			definition.minecraft(),
			definition.loaderVersion(),
			created,
			manifestFiles,
			options,
			new ArrayList<>(retired.values())
		);
		int from = previous == null
			? 0
			: previous.version();
		PackPatch patch = new PackPatch(ModsyncJson.FORMAT, definition.pack(), from, version, notes == null ? "" : notes, created, downloadBytes, ops);

		return new Release(manifest, patch);
	}
}
