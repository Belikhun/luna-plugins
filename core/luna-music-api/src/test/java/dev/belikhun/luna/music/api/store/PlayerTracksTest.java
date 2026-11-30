package dev.belikhun.luna.music.api.store;

import dev.belikhun.luna.music.api.model.Track;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PlayerTracksTest {
	@TempDir
	Path temp;

	private static Track track(String id) {
		return new Track("youtube:" + id, "Song " + id, "Someone", 200, "https://www.youtube.com/watch?v=" + id, false, false, "", "");
	}

	@Test
	void favoritesRefuseRepeatsAndStopAtTheLimit() {
		PlayerTracks favorites = new PlayerTracks(temp.resolve("favorites"), 2);
		UUID player = UUID.randomUUID();

		assertEquals(PlayerTracks.Outcome.ADDED, favorites.add(player, track("a")));
		assertEquals(PlayerTracks.Outcome.ALREADY, favorites.add(player, track("a")));
		assertEquals(PlayerTracks.Outcome.ADDED, favorites.add(player, track("b")));
		assertEquals(PlayerTracks.Outcome.FULL, favorites.add(player, track("c")));
		assertEquals("youtube:b", favorites.list(player).get(0).track().key());
	}

	@Test
	void historyMovesRepeatsUpAndDropsTheOldest() {
		PlayerTracks history = new PlayerTracks(temp.resolve("history"), 3);
		UUID player = UUID.randomUUID();

		for (String id : List.of("a", "b", "c", "a", "d")) {
			history.push(player, track(id));
		}

		List<String> keys = history.list(player).stream().map(entry -> entry.track().key()).toList();
		assertEquals(List.of("youtube:d", "youtube:a", "youtube:c"), keys);
	}

	@Test
	void survivesAReloadAndFindsByPositionOrId() {
		UUID player = UUID.randomUUID();
		new PlayerTracks(temp.resolve("favorites"), 10).add(player, track("x"));
		new PlayerTracks(temp.resolve("favorites"), 10).add(player, track("y"));

		PlayerTracks reloaded = new PlayerTracks(temp.resolve("favorites"), 10);
		assertEquals(2, reloaded.list(player).size());
		assertEquals("youtube:y", reloaded.find(player, "1").track().key());
		assertEquals("youtube:x", reloaded.find(player, PlayerTracks.idOf("youtube:x")).track().key());
		assertNull(reloaded.find(player, "9"));
		assertTrue(reloaded.remove(player, "youtube:x") != null);
		assertEquals(1, new PlayerTracks(temp.resolve("favorites"), 10).list(player).size());
	}
}
