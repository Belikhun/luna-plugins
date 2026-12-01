package dev.belikhun.luna.pack.config;

import dev.belikhun.luna.core.api.logging.LunaLogger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PackRepositoryTest {
	@TempDir
	Path dir;

	private PackRepository repository() {
		PackRepository repository = new PackRepository(dir, LunaLogger.forLogger(Logger.getLogger("test"), false));
		repository.setPacksDirectory(dir);
		return repository;
	}

	private void write(String file, String content) throws IOException {
		Files.writeString(dir.resolve(file), content);
	}

	@Test
	void idComesFromTheFileNotTheDisplayName() throws IOException {
		write("christmas-1.20.1.yml", "name: \"Giáng Sinh (1.20.1)\"\nfilename: \"c.zip\"\nservers:\n  - \"*\"\n");

		PackDefinition definition = repository().load().definitions().get("christmas-1-20-1");

		assertEquals("christmas-1-20-1", definition.id());
		assertEquals("Giáng Sinh (1.20.1)", definition.name());
	}

	@Test
	void anExplicitIdWins() throws IOException {
		write("whatever.yml", "id: luna-lyrics-fx\nname: \"Luna Lyrics FX\"\nfilename: \"f.zip\"\nservers:\n  - \"*\"\n");

		assertTrue(repository().load().definitions().containsKey("luna-lyrics-fx"));
	}

	@Test
	void togglingFindsAPackByIdOrDisplayNameAndKeepsTheRestOfTheFile() throws IOException {
		String original = "# kept\nid: lyrics\nname: \"Luna Lyrics FX\"\nfilename: \"f.zip\"\nenabled: true\nservers:\n  - \"apocalypssia\"\n";
		write("lyrics.yml", original);

		assertTrue(repository().setEnabled("Lyrics", false).isUpdated());
		assertEquals(original.replace("enabled: true", "enabled: false"), Files.readString(dir.resolve("lyrics.yml")));
		assertFalse(repository().load().definitions().get("lyrics").enabled());
	}

	@Test
	void enabledIsAppendedWhenTheFileHasNone() {
		assertEquals("name: x\r\nenabled: false\r\n", PackRepository.withEnabled("name: x\r\n", false));
		assertEquals("name: x\nenabled: true\n", PackRepository.withEnabled("name: x", true));
	}
}
