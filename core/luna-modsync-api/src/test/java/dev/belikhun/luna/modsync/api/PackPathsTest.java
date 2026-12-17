package dev.belikhun.luna.modsync.api;

import dev.belikhun.luna.modsync.api.format.FormatException;
import dev.belikhun.luna.modsync.api.paths.PackPaths;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PackPathsTest {
	@Test
	void acceptsOrdinaryPackPaths() {
		assertDoesNotThrow(() -> PackPaths.validate("mods/create-1.20.1-0.5.1.jar"));
		assertDoesNotThrow(() -> PackPaths.validate("config/jei/jei-client.ini"));
		assertDoesNotThrow(() -> PackPaths.validate("resourcepacks/Apocalypssia Pack.zip"));
		assertDoesNotThrow(() -> PackPaths.validate("config/Nguyễn.toml"));
	}

	@Test
	void refusesEscapesAndForbiddenPlaces() {
		for (String path : new String[] {
			"../evil.jar",
			"mods/../../evil.jar",
			"/etc/passwd",
			"C:/Windows/x.dll",
			"mods\\x.jar",
			"mods//x.jar",
			"./mods/x.jar",
			"options.txt",
			".luna-modsync/state.json",
			".LUNA-MODSYNC/state.json",
			"mods/con.jar",
			"mods/x.jar.",
			"mods/a|b.jar",
			""
		}) {
			assertThrows(FormatException.class, () -> PackPaths.validate(path), path);
		}
	}

	@Test
	void confineRefusesSymlinkedParents(@TempDir Path dir) throws IOException {
		Path game = Files.createDirectories(dir.resolve("game"));
		Path outside = Files.createDirectories(dir.resolve("outside"));

		Files.createSymbolicLink(game.resolve("mods"), outside);

		assertThrows(IOException.class, () -> PackPaths.resolve(game, "mods/x.jar"));
		assertTrue(PackPaths.resolve(game, "config/x.toml").startsWith(game));
		assertFalse(PackPaths.isAllowed(".luna-modsync/x"));
	}

	@Test
	void anyOtherFileInTheGameDirectoryIsFair() {
		for (String path : new String[] {
			"mods/luna-modsync-forge-1.20.1.jar",
			"saves/world/datapacks/pack.zip",
			"versions/1.20.1/1.20.1.json",
			"servers.dat",
			"tacz/maxstuff/gunpack.meta.json"
		}) {
			assertTrue(PackPaths.isAllowed(path), path);
		}
	}
}
