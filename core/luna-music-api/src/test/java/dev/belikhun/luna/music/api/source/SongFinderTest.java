package dev.belikhun.luna.music.api.source;

import dev.belikhun.luna.core.api.config.YamlConfigFile;
import dev.belikhun.luna.music.api.MusicConfig;
import dev.belikhun.luna.music.api.model.Track;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

class SongFinderTest {
	@TempDir
	Path temp;

	@Test
	void musicVideoTitlesAreRecognised() {
		assertTrue(SongFinder.musicVideo("SƠN TÙNG M-TP | CHÚNG TA CỦA TƯƠNG LAI | OFFICIAL MV"));
		assertTrue(SongFinder.musicVideo("Hoàng Dũng - Nàng Thơ (M/V)"));
		assertTrue(SongFinder.musicVideo("Shawn Mendes - Treat You Better (Official Music Video)"));
		assertTrue(SongFinder.musicVideo("Mỹ Tâm - Đâu Chỉ Riêng Em | Official Video Clip"));
		assertTrue(SongFinder.musicVideo("ROSÉ - APT. (Teaser)"));
		assertFalse(SongFinder.musicVideo("Shawn Mendes - Treat You Better (Lyric Video)"));
		assertFalse(SongFinder.musicVideo("Hạt Mưa Vương Vấn (Minh Phùng Remix) - DungHoangPham"));
		assertFalse(SongFinder.musicVideo("MVP highlights"));
		assertFalse(SongFinder.musicVideo("Official Audio"));
	}

	@Test
	void aSongIsTakenOnlyWhenItsWholeTitleWasAskedFor() {
		assertTrue(SongFinder.titleFits("Treat You Better", "shawn mendes treat you better"));
		assertTrue(SongFinder.titleFits("Thêm Bao Nhiêu Lâu", "dat g them bao nhieu lau"));
		assertTrue(SongFinder.titleFits("Love Story (Taylor's Version)", "love story"));
		assertFalse(SongFinder.titleFits("In My Blood", "shawn mendes treat you better"));
		assertFalse(SongFinder.titleFits("Lofi Girl Theme", "lofi hip hop radio 24/7"));
		assertFalse(SongFinder.titleFits("(Intro)", "anything"));
	}

	@Test
	void readsASpotifyEmbedPage() {
		String page = "{\"props\":{\"pageProps\":{\"state\":{\"data\":{\"entity\":{\"type\":\"track\",\"name\":\"Treat You Better\","
			+ "\"uri\":\"spotify:track:x\",\"id\":\"x\",\"title\":\"Treat You Better\","
			+ "\"artists\":[{\"name\":\"Shawn Mendes\",\"uri\":\"spotify:artist:y\"}],\"duration\":187973}}}}}}";
		SpotifyLinks.Song song = SpotifyLinks.parse(page).orElseThrow();

		assertEquals("Treat You Better", song.name());
		assertEquals("Shawn Mendes", song.artist());
		assertEquals(187, song.durationSeconds());
		assertTrue(SpotifyLinks.isTrack("https://open.spotify.com/intl-vi/track/3QGsuHI8jO1Rx4JWLUh9jd?si=abc"));
		assertFalse(SpotifyLinks.isTrack("https://open.spotify.com/album/3QGsuHI8jO1Rx4JWLUh9jd"));
	}

	@Test
	void prefersTheReleaseOverTheMusicVideo() throws Exception {
		assumeTrue("1".equals(System.getenv("LUNA_MUSIC_LIVE")));

		YamlConfigFile yaml = YamlConfigFile.empty(temp.resolve("config.yml"));
		String ytDlpPath = System.getenv("LUNA_MUSIC_YTDLP");

		if (ytDlpPath != null && !ytDlpPath.isBlank()) {
			yaml.set("tools.yt-dlp", ytDlpPath);
		}

		MusicConfig config = MusicConfig.from(yaml, temp, temp);
		YtDlp ytDlp = new YtDlp(config);
		TrackResolver resolver = new TrackResolver(ytDlp, new LocalLibrary(config), true);

		Track video = ytDlp.describe("https://www.youtube.com/watch?v=lY2yjAdbvdQ");
		System.out.println("video:   " + video);

		Track byWords = resolver.resolve("shawn mendes treat you better");
		System.out.println("words:   " + byWords);
		assertFalse(byWords.key().equals(video.key()));
		assertTrue(byWords.durationSeconds() <= video.durationSeconds());

		Track byLink = resolver.resolve("https://www.youtube.com/watch?v=lY2yjAdbvdQ");
		System.out.println("link:    " + byLink);
		assertEquals(byWords.key(), byLink.key());

		Track bySpotify = resolver.resolve("https://open.spotify.com/track/3QGsuHI8jO1Rx4JWLUh9jd");
		System.out.println("spotify: " + bySpotify);
		assertEquals(byWords.key(), bySpotify.key());

		// not a song: falls back to the plain search, and plays what was linked
		Track stream = resolver.resolve("lofi hip hop radio beats to relax study to");
		System.out.println("other:   " + stream);
	}
}
