package dev.belikhun.luna.modsync.api;

import dev.belikhun.luna.modsync.api.format.FilePolicy;
import dev.belikhun.luna.modsync.api.format.ManifestFile;
import dev.belikhun.luna.modsync.api.format.ModsyncJson;
import dev.belikhun.luna.modsync.api.format.PackManifest;
import dev.belikhun.luna.modsync.api.format.PatchOp;
import dev.belikhun.luna.modsync.api.plan.HashCache;
import dev.belikhun.luna.modsync.api.release.Glob;
import dev.belikhun.luna.modsync.api.release.LocalFile;
import dev.belikhun.luna.modsync.api.release.PackDefinition;
import dev.belikhun.luna.modsync.api.release.ReleaseBuilder;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ReleaseBuilderTest {
	static final PackDefinition DEFINITION = new PackDefinition(
		"apocalypssia", "Apocalypssia", "forge", "1.20.1", "47.4.21",
		List.of("apocalypssia.mc.belikhun.dev"),
		List.of(new PackDefinition.Rule("config/server-enforced.toml", "replace"), new PackDefinition.Rule("mods/*.disabled", "exclude")),
		Map.of("pauseOnLostFocus", "false"),
		"Apocalypssia 4.2.9 (CurseForge)",
		null
	);

	@Test
	void globsMatchSegmentsAndDepth() {
		assertTrue(Glob.of("mods/**").matches("mods/a/b.jar"));
		assertTrue(Glob.of("config/**/*.toml").matches("config/a.toml"));
		assertTrue(Glob.of("config/**/*.toml").matches("config/x/y/a.toml"));
		assertFalse(Glob.of("mods/*.jar").matches("mods/sub/a.jar"));
		assertTrue(Glob.of("**/.DS_Store").matches(".DS_Store"));
	}

	@Test
	void policiesComeFromRulesThenDefaults() {
		assertEquals(FilePolicy.REPLACE, DEFINITION.policyFor("mods/a.jar"));
		assertEquals(FilePolicy.SEED, DEFINITION.policyFor("config/jei.toml"));
		assertEquals(FilePolicy.REPLACE, DEFINITION.policyFor("config/server-enforced.toml"));
		assertNull(DEFINITION.policyFor("mods/old.jar.disabled"));
		assertNull(DEFINITION.policyFor("config/.DS_Store"));
	}

	@Test
	void releasesTrackChangesHistoryAndRetiredPaths(@TempDir Path dir) throws IOException {
		Path tree = dir.resolve("client");

		write(tree, "mods/a.jar", "a1");
		write(tree, "mods/b.jar", "b1");
		write(tree, "config/c.toml", "c1");
		write(tree, "mods/x.jar.disabled", "ignored");

		ReleaseBuilder.Release one = build(tree, null, "first");

		assertEquals(1, one.manifest().version());
		assertEquals(3, one.manifest().fileList().size());
		assertEquals(3, one.patch().opList().stream().filter(op -> op.op().equals(PatchOp.ADD)).count());
		assertEquals(1, one.patch().opList().stream().filter(op -> op.op().equals(PatchOp.OPTION)).count());

		write(tree, "mods/a.jar", "a2");
		Files.delete(tree.resolve("mods/b.jar"));
		write(tree, "mods/d.jar", "d1");

		ReleaseBuilder.Release two = build(tree, one.manifest(), "second");
		Map<String, String> ops = new HashMap<>();

		two.patch().opList().forEach(op -> ops.put(op.path() == null ? op.key() : op.path(), op.op()));

		assertEquals(Map.of("mods/a.jar", PatchOp.REPLACE, "mods/b.jar", PatchOp.DELETE, "mods/d.jar", PatchOp.ADD), ops);
		assertEquals(2, two.patch().from() + 1);

		ManifestFile a = file(two.manifest(), "mods/a.jar");

		assertEquals(List.of(file(one.manifest(), "mods/a.jar").sha512()), a.previousHashes());
		assertEquals("mods/b.jar", two.manifest().retiredList().get(0).path());

		// b comes back: its old hashes move from retired into the file's history
		write(tree, "mods/b.jar", "b2");

		ReleaseBuilder.Release three = build(tree, two.manifest(), "");

		assertTrue(three.manifest().retiredList().isEmpty());
		assertEquals(List.of(file(one.manifest(), "mods/b.jar").sha512()), file(three.manifest(), "mods/b.jar").previousHashes());

		// the manifest survives its own validation
		ModsyncJson.readManifest(ModsyncJson.write(three.manifest()));
	}

	static ReleaseBuilder.Release build(Path tree, PackManifest previous, String notes) throws IOException {
		ReleaseBuilder.Scan scan = ReleaseBuilder.scan(tree, DEFINITION, HashCache.load(null));
		Map<String, List<String>> urls = new HashMap<>();

		for (LocalFile file : scan.files()) {
			urls.put(file.sha512(), List.of("https://dl.example/blobs/sha512/" + file.sha512()));
		}

		return ReleaseBuilder.build(DEFINITION, scan.files(), urls, previous, notes, Instant.now());
	}

	static ManifestFile file(PackManifest manifest, String path) {
		return manifest.fileList().stream().filter(f -> f.path().equals(path)).findFirst().orElseThrow();
	}

	static void write(Path root, String path, String content) throws IOException {
		Path file = root.resolve(path);

		Files.createDirectories(file.getParent());
		Files.writeString(file, content);
	}
}
