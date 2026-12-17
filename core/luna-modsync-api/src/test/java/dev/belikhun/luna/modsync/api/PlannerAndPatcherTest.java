package dev.belikhun.luna.modsync.api;

import dev.belikhun.luna.modsync.api.apply.Journal;
import dev.belikhun.luna.modsync.api.apply.OptionsFile;
import dev.belikhun.luna.modsync.api.apply.Patcher;
import dev.belikhun.luna.modsync.api.crypto.Hashes;
import dev.belikhun.luna.modsync.api.format.ManifestFile;
import dev.belikhun.luna.modsync.api.format.ModsyncJson;
import dev.belikhun.luna.modsync.api.format.PackManifest;
import dev.belikhun.luna.modsync.api.format.RetiredPath;
import dev.belikhun.luna.modsync.api.launch.WindowsCommandLine;
import dev.belikhun.luna.modsync.api.plan.HashCache;
import dev.belikhun.luna.modsync.api.plan.UpdatePlan;
import dev.belikhun.luna.modsync.api.plan.UpdatePlanner;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PlannerAndPatcherTest {
	@Test
	void reconcilesFromAnyStartingPoint(@TempDir Path game) throws IOException {
		String a1 = sha("a1");
		String a2 = sha("a2");
		String seedOld = sha("seed-old");
		String seedNew = sha("seed-new");
		String gone = sha("gone");

		write(game, "mods/a.jar", "a1");                  // older build of a replace file
		write(game, "config/untouched.toml", "seed-old");  // an older shipped seed: follows the pack
		write(game, "config/edited.toml", "player's own"); // a seed the player changed: kept
		write(game, "mods/gone.jar", "gone");              // retired, and the pack's own: deleted
		write(game, "mods/mine.jar", "player's mod");      // retired path, player's content: kept
		write(game, "options.txt", "fov:0.5\npauseOnLostFocus:true\n");

		PackManifest manifest = new PackManifest(1, "p", 3, "forge", "1.20.1", "47", "now",
			List.of(
				file("mods/a.jar", a2, "replace", a1),
				file("config/untouched.toml", seedNew, "seed", seedOld),
				file("config/edited.toml", seedNew, "seed", seedOld),
				file("config/new.toml", seedNew, "seed")
			),
			Map.of("pauseOnLostFocus", "false", "fov", "0.5"),
			List.of(new RetiredPath("mods/gone.jar", List.of(gone)), new RetiredPath("mods/mine.jar", List.of(gone)))
		);

		ModsyncJson.readManifest(ModsyncJson.write(manifest));

		UpdatePlan plan = UpdatePlanner.plan(game, manifest, HashCache.load(null));

		assertEquals(List.of("mods/a.jar", "config/untouched.toml", "config/new.toml"), plan.place().stream().map(ManifestFile::path).toList());
		assertEquals(List.of("mods/gone.jar"), plan.delete());
		assertEquals(List.of("config/edited.toml"), plan.kept());
		assertEquals(Map.of("pauseOnLostFocus", "false"), plan.options());
	}

	@Test
	void aReleaseShippingTheModRemovesEveryOtherCopy(@TempDir Path dir) throws IOException {
		Path game = dir.resolve("game");
		String build = sha("modsync 0.2");

		write(game, "mods/luna-modsync-forge-1.20.1-0.1.0.jar", "modsync 0.1"); // as downloaded from the page
		write(game, "mods/Luna-Modsync (1).jar", "modsync 0.1");                 // a second download
		write(game, "mods/renamed-by-player.jar", "modsync 0.1");                // the running jar, renamed
		write(game, "mods/other.jar", "someone else's mod");

		PackManifest manifest = new PackManifest(1, "p", 2, "forge", "1.20.1", "47", "now",
			List.of(file("mods/luna-modsync-forge-1.20.1.jar", build, "replace")),
			Map.of(),
			List.of()
		);

		UpdatePlan plan = UpdatePlanner.plan(game, manifest, HashCache.load(null), game.resolve("mods/renamed-by-player.jar"));

		assertEquals(List.of("mods/luna-modsync-forge-1.20.1.jar"), plan.place().stream().map(ManifestFile::path).toList());
		assertEquals(List.of("mods/Luna-Modsync (1).jar", "mods/luna-modsync-forge-1.20.1-0.1.0.jar", "mods/renamed-by-player.jar"), plan.delete().stream().sorted().toList());

		// a release without the mod leaves every copy alone
		PackManifest without = new PackManifest(1, "p", 2, "forge", "1.20.1", "47", "now", List.of(), Map.of(), List.of());

		assertTrue(UpdatePlanner.plan(game, without, HashCache.load(null), game.resolve("mods/renamed-by-player.jar")).delete().isEmpty());
	}

	@Test
	void patcherAppliesAndResumes(@TempDir Path game) throws IOException {
		Path staging = game.resolve(".luna-modsync/staging");
		String jar = sha("new jar");

		write(staging, jar, "new jar");
		write(staging, "state.json", "{}");
		write(game, "mods/old.jar", "old");
		write(game, "mods/twin.jar", "x");
		write(game, "options.txt", "fov:0.5\nlang:vi_vn\n");

		Journal journal = new Journal(-1, 2, List.of(
			Journal.Step.delete("mods/old.jar"),
			Journal.Step.place(jar, "mods/new jar\tweird.jar"),
			Journal.Step.place(jar, "mods/twin.jar"),
			Journal.Step.option("lang", "en_us"),
			Journal.Step.option("narrator", "0"),
			Journal.Step.place("state.json", ".luna-modsync/state.json")
		), "/tmp", List.of("java", "-jar", "x y.jar", "--name\tz"));

		journal.write(game.resolve(".luna-modsync/journal.tsv"));
		assertEquals(journal, Journal.read(game.resolve(".luna-modsync/journal.tsv")));

		// a run that already did the first step and was killed
		Files.writeString(game.resolve(".luna-modsync/journal.done"), "0\n");
		Files.delete(game.resolve("mods/old.jar"));

		assertTrue(Patcher.applyNow(game));
		assertEquals("new jar", Files.readString(game.resolve("mods/new jar\tweird.jar")));
		assertEquals("new jar", Files.readString(game.resolve("mods/twin.jar")));
		assertEquals("{}", Files.readString(game.resolve(".luna-modsync/state.json")));
		assertEquals(Map.of("fov", "0.5", "lang", "en_us", "narrator", "0"), OptionsFile.read(game.resolve("options.txt")));
		assertEquals(List.of("fov:0.5", "lang:en_us", "narrator:0"), Files.readAllLines(game.resolve("options.txt")));
		assertFalse(Files.exists(staging));
		assertFalse(Files.exists(game.resolve(".luna-modsync/journal.tsv")));
	}

	@Test
	void splitsWindowsCommandLines() {
		assertEquals(
			List.of("C:\\Program Files\\Java\\bin\\javaw.exe", "-Dx=a b", "--gameDir", "C:\\Users\\Nguyễn Văn A\\game", "say \"hi\"", "back\\\\slash\\", ""),
			WindowsCommandLine.split("\"C:\\Program Files\\Java\\bin\\javaw.exe\" \"-Dx=a b\" --gameDir \"C:\\Users\\Nguyễn Văn A\\game\" \"say \\\"hi\\\"\" back\\\\slash\\ \"\"")
		);
	}

	static ManifestFile file(String path, String sha, String policy, String... previous) {
		return new ManifestFile(path, sha, 1, policy, List.of("https://dl.example/blobs/sha512/" + sha), List.of(previous));
	}

	static String sha(String content) {
		return Hashes.sha512(content.getBytes(StandardCharsets.UTF_8));
	}

	static void write(Path root, String path, String content) throws IOException {
		Path file = root.resolve(path);

		Files.createDirectories(file.getParent());
		Files.writeString(file, content);
	}
}
