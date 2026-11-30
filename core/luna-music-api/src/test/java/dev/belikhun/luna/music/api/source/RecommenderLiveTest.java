package dev.belikhun.luna.music.api.source;

import dev.belikhun.luna.core.api.config.YamlConfigFile;
import dev.belikhun.luna.music.api.MusicConfig;
import dev.belikhun.luna.music.api.model.Track;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

class RecommenderLiveTest {
	@TempDir
	Path temp;

	@Test
	void followsATrackWithItsRadio() throws Exception {
		assumeTrue("1".equals(System.getenv("LUNA_MUSIC_LIVE")));

		YamlConfigFile yaml = YamlConfigFile.empty(temp.resolve("config.yml"));
		String ytDlpPath = System.getenv("LUNA_MUSIC_YTDLP");

		if (ytDlpPath != null && !ytDlpPath.isBlank()) {
			yaml.set("tools.yt-dlp", ytDlpPath);
		}

		YtDlp ytDlp = new YtDlp(MusicConfig.from(yaml, temp, temp));
		Recommender recommender = new Recommender(ytDlp);
		Track seed = new Track("youtube:dQw4w9WgXcQ", "Never Gonna Give You Up", "Rick Astley", 213, "https://www.youtube.com/watch?v=dQw4w9WgXcQ", false, false, "", "");

		List<Track> related = recommender.related(seed, 10);
		System.out.println("related: " + related.stream().map(Track::title).toList());
		assertFalse(related.isEmpty());

		for (Track track : related) {
			assertFalse(track.key().equals(seed.key()));
			assertTrue(track.url().startsWith("https://www.youtube.com/"), track.url());
		}

		// a track from outside YouTube is matched to a video first
		Track local = new Track("local:song.mp3", "Rick Astley - Together Forever", "", 200, "/tmp/song.mp3", false, true, "", "");
		assertFalse(recommender.related(local, 5).isEmpty());
	}
}
