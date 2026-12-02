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
import static org.junit.jupiter.api.Assertions.assertNull;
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

	@Test
	void lunaLyricsInstrumentalKeepsItsBeat() {
		Lyrics lyrics = LunaLyricsClient.parse("""
			{"revision":1,"timing":[{"time":1562,"bpm":128,"meter":4}],"kiai":[{"start":16562,"end":31562}],"lines":[]}
			""");

		assertTrue(lyrics.lines().isEmpty());
		assertTrue(lyrics.hasTiming());
		assertTrue(lyrics.kiaiAt(20000));
		assertNull(LunaLyricsClient.parse("{\"revision\":1,\"lines\":[{\"start\":0,\"end\":0,\"text\":\" \"}]}"));
		assertNull(LunaLyricsClient.parse("{\"error\":\"nope\"}"));
	}

	@Test
	void lunaLyricsCarryTimingAndKiai() {
		Lyrics lyrics = LunaLyricsClient.parse("""
			{"revision":3,"timing":[{"time":100,"bpm":120,"meter":4},{"time":10100,"bpm":60,"meter":3}],
			"kiai":[{"start":4000,"end":8000}],
			"lines":[{"start":1000,"end":3000,"text":"hello world","words":[{"start":1000,"end":1500,"text":"hello"},{"start":1500,"end":3000,"text":"world"}]},
			{"start":4000,"end":6000,"text":"plain &amp; simple","words":[]},
			{"start":0,"end":0,"text":"never synced","words":[]}]}
			""");

		assertEquals(2, lyrics.lines().size());
		assertTrue(lyrics.wordTimed());
		assertEquals(LunaLyricsClient.SOURCE, lyrics.source());
		assertEquals("plain & simple", lyrics.lines().get(1).text());
		assertEquals(3, lyrics.lines().get(1).words().size());
		assertEquals(3, LunaLyricsClient.revision("{\"revision\":3}"));

		assertTrue(lyrics.kiaiAt(4000));
		assertFalse(lyrics.kiaiAt(8000));
		assertEquals(0, lyrics.beatAt(100).inBar());
		assertEquals(2, lyrics.beatAt(1100).inBar());
		assertTrue(lyrics.beatAt(2100).downbeat());
		assertEquals(0.5, lyrics.beatAt(350).phase(), 1.0e-9);
		// before the first point the grid runs backwards
		assertEquals(3, lyrics.beatAt(-300).inBar());
		// the second section counts on its own, and never repeats an index of the first
		assertEquals(1, lyrics.beatAt(11100).inBar());
		assertTrue(lyrics.beatAt(11100).index() > lyrics.beatAt(10000).index());
		assertNull(new Lyrics(lyrics.lines(), true).beatAt(0));
	}

	@Test
	void youtubeAutoCaptionsBecomeWordTimedLines() {
		String json3 = """
			{"events":[
			{"tStartMs":0,"dDurationMs":284120,"id":1},
			{"tStartMs":760,"dDurationMs":10999,"wWinId":1,"segs":[{"utf8":"[âm nhạc]"}]},
			{"tStartMs":8549,"dDurationMs":3210,"wWinId":1,"aAppend":1,"segs":[{"utf8":"\\n"}]},
			{"tStartMs":8559,"dDurationMs":6681,"wWinId":1,"segs":[{"utf8":"có"},{"utf8":" những","tOffsetMs":281},{"utf8":" nói","tOffsetMs":521}]},
			{"tStartMs":11759,"dDurationMs":5561,"wWinId":1,"segs":[{"utf8":"với"},{"utf8":" những","tOffsetMs":521}]}
			]}
			""";
		String lrc = YoutubeCaptions.toLrc(json3);
		assertNotNull(lrc);

		Lyrics lyrics = LrcParser.parse(lrc);
		assertNotNull(lyrics);
		assertTrue(lyrics.wordTimed());
		assertEquals(2, lyrics.lines().size());

		Lyrics.Line first = lyrics.lines().get(0);
		assertEquals("có những nói", first.text());
		assertEquals(8559, first.words().get(0).startMillis());
		assertEquals(8840, first.words().get(1).startMillis());
		assertEquals(9080, first.words().get(2).startMillis());
		// rolling captions overlap: the line ends where the next starts, or a held last word stops
		assertTrue(first.words().get(2).endMillis() <= 11759);
	}

	@Test
	void captionsTimedOnlyByLineAreRefused() {
		assertNull(YoutubeCaptions.toLrc("{\"events\":[{\"tStartMs\":0,\"dDurationMs\":2000,\"segs\":[{\"utf8\":\"hello world\"}]}]}"));
		assertNull(YoutubeCaptions.toLrc("not json"));
	}

	@Test
	void kanaRunsOnAndKeepsTheSpacesItWasWrittenWith() {
		Lyrics.Line line = new Lyrics.Line(0, 1000, "今も残る この心に", List.of(
			new Lyrics.Word(0, 1, "今"), new Lyrics.Word(1, 2, "も"), new Lyrics.Word(2, 3, "残"), new Lyrics.Word(3, 4, "る"),
			new Lyrics.Word(4, 5, "こ"), new Lyrics.Word(5, 6, "の"), new Lyrics.Word(6, 7, "心"), new Lyrics.Word(7, 8, "に")));
		boolean[] joins = line.joins();

		assertTrue(joins[0]);
		assertFalse(joins[3]);
		assertTrue(joins[4]);
		assertFalse(joins[7]);

		// words that no longer spell the text: kana into kana runs on, Latin is spaced
		Lyrics.Line edited = new Lyrics.Line(0, 1000, "something else", List.of(
			new Lyrics.Word(0, 1, "So"), new Lyrics.Word(1, 2, "high!"), new Lyrics.Word(2, 3, "「こ"), new Lyrics.Word(3, 4, "こ」"), new Lyrics.Word(4, 5, "oh-"), new Lyrics.Word(5, 6, "oh")));
		boolean[] guessed = edited.joins();

		assertFalse(guessed[0]);
		assertFalse(guessed[1]);
		assertTrue(guessed[2]);
		assertFalse(guessed[3]);
		assertTrue(guessed[4]);
	}
}
