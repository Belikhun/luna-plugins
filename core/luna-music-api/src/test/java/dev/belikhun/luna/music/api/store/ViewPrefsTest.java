package dev.belikhun.luna.music.api.store;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ViewPrefsTest {
	@TempDir
	Path temp;

	@Test
	void aFovIsRememberedAcrossRestartsAndForgottenOnRequest() {
		Path file = temp.resolve("view.json");
		UUID player = UUID.randomUUID();
		ViewPrefs prefs = new ViewPrefs(file);

		assertEquals(0, prefs.fov(player));
		assertTrue(prefs.setFov(player, 90));
		assertFalse(prefs.setFov(player, 90));
		assertEquals(90, new ViewPrefs(file).fov(player));

		assertTrue(prefs.setFov(player, 0));
		assertFalse(prefs.setFov(player, 0));
		assertEquals(0, new ViewPrefs(file).fov(player));
	}
}
