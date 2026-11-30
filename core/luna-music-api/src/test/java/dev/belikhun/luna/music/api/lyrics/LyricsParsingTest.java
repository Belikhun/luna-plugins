package dev.belikhun.luna.music.api.lyrics;

import dev.belikhun.luna.core.api.config.YamlConfigFile;
import dev.belikhun.luna.core.api.logging.LunaLogger;
import dev.belikhun.luna.music.api.MusicConfig;
import dev.belikhun.luna.music.api.model.Track;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

class LyricsParsingTest {
	@TempDir
	Path temp;

	@Test
	void plainLrcSpreadsWordsAcrossTheLine() {
		Lyrics lyrics = LrcParser.parse("[00:04.50] Dẫu nắng mưa gần xa\n[00:07.25] Thất bát, vang danh\n[00:10.00]\n");

		assertNotNull(lyrics);
		assertFalse(lyrics.wordTimed());
		assertEquals(2, lyrics.lines().size());

		Lyrics.Line first = lyrics.lines().get(0);
		assertEquals(4500, first.startMillis());
		assertEquals(5, first.words().size());
		assertEquals(4500, first.words().get(0).startMillis());
		assertTrue(first.words().get(4).endMillis() <= 7250, "words end before the next line starts");
	}

	@Test
	void enhancedLrcKeepsMeasuredWordTimes() {
		// SimpMusic's richSyncLyrics, both shapes seen in the wild
		Lyrics spaced = LrcParser.parse("[offset:-0.19]\n[00:18.59] <00:18.59> We're <00:18.81>   <00:18.86> no <00:18.95>   <00:19.01> strangers <00:19.73>\n");
		Lyrics tight = LrcParser.parse("[00:01.05] <00:01.05>Đường <00:01.54>về <00:01.84>nhà <00:02.26>\n");

		assertNotNull(spaced);
		assertTrue(spaced.wordTimed());
		assertEquals(List.of("We're", "no", "strangers"), spaced.lines().get(0).words().stream().map(Lyrics.Word::text).toList());
		assertEquals(18860, spaced.lines().get(0).words().get(1).startMillis());
		assertEquals(19730, spaced.lines().get(0).endMillis());

		assertNotNull(tight);
		assertEquals(List.of("Đường", "về", "nhà"), tight.lines().get(0).words().stream().map(Lyrics.Word::text).toList());
		assertEquals(1540, tight.lines().get(0).words().get(1).startMillis());
		assertEquals("Đường về nhà", tight.lines().get(0).text());
	}

	@Test
	void lyricsfileReadsWordTimes() {
		String yaml = """
			version: '1.0'
			lines:
			- text: Đường về nhà
			  start_ms: 1460
			  end_ms: 3879
			  words:
			  - text: 'Đường '
			    start_ms: 1460
			  - text: 'về '
			    start_ms: 1930
			  - text: nhà
			    start_ms: 2160
			""";
		Lyrics lyrics = LyricsfileParser.parse(yaml);

		assertNotNull(lyrics);
		assertTrue(lyrics.wordTimed());
		assertEquals(1930, lyrics.lines().get(0).words().get(1).startMillis());
		assertEquals(2160, lyrics.lines().get(0).words().get(1).endMillis());
		assertEquals(3879, lyrics.lines().get(0).words().get(2).endMillis());
	}

	@Test
	void titlesAreCleanedForSearch() {
		Track video = new Track("youtube:x", "SƠN TÙNG M-TP | CHÚNG TA CỦA HIỆN TẠI | OFFICIAL MUSIC VIDEO", "Sơn Tùng M-TP Official", 891, "u", false, false, "", "");
		Track dash = new Track("youtube:y", "Đen x JustaTee - Đi Về Nhà (M/V)", "Đen Vâu Official", 206, "u", false, false, "", "");

		assertEquals("SƠN TÙNG M-TP CHÚNG TA CỦA HIỆN TẠI", TitleCleaner.queries(video).get(0));
		assertEquals("Đen x JustaTee Đi Về Nhà", TitleCleaner.queries(dash).get(0));
		assertTrue(TitleCleaner.queries(dash).contains("Đi Về Nhà"));
		assertEquals("di ve nha", LyricsService.fold("Đi Về Nhà"));
	}

	@Test
	void liveLookupFindsWordTimedLyrics() throws Exception {
		assumeTrue("1".equals(System.getenv("LUNA_MUSIC_LIVE")));

		MusicConfig config = MusicConfig.from(YamlConfigFile.empty(temp.resolve("config.yml")), temp, temp);
		LyricsService service = new LyricsService(LunaLogger.forLogger(Logger.getLogger("test"), false), config, Executors.newFixedThreadPool(2));

		Track rick = new Track("youtube:dQw4w9WgXcQ", "Rick Astley - Never Gonna Give You Up (Official Video) (4K Remaster)", "Rick Astley", 213, "u", false, false, "", "");
		Track den = new Track("youtube:vTJdVE_gjI0", "Đen x JustaTee - Đi Về Nhà (M/V)", "Đen Vâu Official", 206, "u", false, false, "", "");
		Track sonTung = new Track("youtube:psZ1g9fMfeo", "SƠN TÙNG M-TP | CHÚNG TA CỦA HIỆN TẠI | OFFICIAL MUSIC VIDEO", "Sơn Tùng M-TP Official", 891, "u", false, false, "", "");
		// not on youtube: exercises the LRCLIB path alone
		Track album = new Track("soundcloud:1", "Đen - Đi Về Nhà", "Đen", 200, "u", false, false, "", "");

		for (Track track : List.of(rick, den, sonTung, album)) {
			Optional<Lyrics> found = service.find(track).get(40, TimeUnit.SECONDS);
			System.out.println("lyrics " + track.key() + ": " + found.map(lyrics ->
				lyrics.lines().size() + " lines, wordTimed=" + lyrics.wordTimed() + ", first=" + lyrics.lines().get(0)).orElse("none"));
		}

		assertTrue(service.find(rick).get().orElseThrow().wordTimed());
		assertTrue(service.find(den).get().orElseThrow().wordTimed());
		assertTrue(service.find(album).get().orElseThrow().wordTimed());
		assertTrue(service.find(sonTung).get().isPresent());
	}

	@Test
	void decodesHtmlEntities() {
		Lyrics lyrics = LrcParser.parse("[00:01.00] <00:01.00>&quot;Please <00:01.50>don&#x27;t <00:02.00>go&amp;amp;quot; <00:02.50>&amp; stay&#39;\n");
		Lyrics.Line line = lyrics.lines().get(0);

		assertEquals("\"Please", line.words().get(0).text().strip());
		assertEquals("don't", line.words().get(1).text().strip());
		assertEquals("go\"", line.words().get(2).text().strip());
		assertEquals("\"Please don't go\" & stay'", line.text().strip());
	}
}
