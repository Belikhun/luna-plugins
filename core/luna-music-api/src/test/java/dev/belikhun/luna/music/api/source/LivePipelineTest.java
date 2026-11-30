package dev.belikhun.luna.music.api.source;

import dev.belikhun.luna.core.api.config.YamlConfigFile;
import dev.belikhun.luna.music.api.MusicConfig;
import dev.belikhun.luna.music.api.audio.AudioFrames;
import dev.belikhun.luna.music.api.audio.PcmDecoder;
import dev.belikhun.luna.music.api.cache.AudioCache;
import dev.belikhun.luna.music.api.model.Track;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * The real pipeline against the real network: search, download, decode. Off by
 * default; run with {@code LUNA_MUSIC_LIVE=1} on a host that has yt-dlp and ffmpeg.
 */
class LivePipelineTest {
	@TempDir
	Path temp;

	@Test
	void searchDownloadAndDecode() throws Exception {
		assumeTrue("1".equals(System.getenv("LUNA_MUSIC_LIVE")));

		YamlConfigFile yaml = YamlConfigFile.empty(temp.resolve("config.yml"));
		String ytDlpPath = System.getenv("LUNA_MUSIC_YTDLP");

		if (ytDlpPath != null && !ytDlpPath.isBlank()) {
			yaml.set("tools.yt-dlp", ytDlpPath);
		}

		MusicConfig config = MusicConfig.from(yaml, temp, temp);
		YtDlp ytDlp = new YtDlp(config);
		TrackResolver resolver = new TrackResolver(ytDlp, new LocalLibrary(config), false);

		List<Track> hits = resolver.search("rick astley never gonna give you up", 3);
		assertFalse(hits.isEmpty());
		System.out.println("search: " + hits);

		Track track = resolver.resolve(hits.get(0).url());
		System.out.println("resolved: " + track);
		assertTrue(track.durationSeconds() > 60);

		AudioCache cache = new AudioCache(config, ytDlp, Executors.newFixedThreadPool(2));
		long downloadStart = System.nanoTime();
		Path file = cache.fetch(track).get(5, TimeUnit.MINUTES);
		System.out.println("downloaded " + Files.size(file) + " bytes in " + (System.nanoTime() - downloadStart) / 1_000_000 + " ms: " + file);
		assertTrue(cache.has(track));

		long decodeStart = System.nanoTime();
		long frames = 0;
		long peak = 0;
		long firstFrameMillis = -1;

		try (PcmDecoder decoder = PcmDecoder.file(config, file.toString())) {
			while (!decoder.finished()) {
				short[] frame = decoder.poll();

				if (frame == null) {
					Thread.sleep(1);
					continue;
				}

				if (firstFrameMillis < 0) {
					firstFrameMillis = (System.nanoTime() - decodeStart) / 1_000_000;
				}

				frames++;

				for (short sample : frame) {
					peak = Math.max(peak, Math.abs(sample));
				}
			}

			System.out.println("decoder reason: " + decoder.reason());
		}

		long decodedSeconds = frames * AudioFrames.FRAME_MILLIS / 1000;
		System.out.println("decoded " + frames + " frames (" + decodedSeconds + " s of audio) in "
			+ (System.nanoTime() - decodeStart) / 1_000_000 + " ms, first frame after " + firstFrameMillis + " ms, peak " + peak);
		assertTrue(Math.abs(decodedSeconds - track.durationSeconds()) <= 3, "decoded length matches the metadata");
		assertTrue(peak > 1000, "not silence");
	}

	@Test
	void liveStreamDecodes() throws Exception {
		assumeTrue("1".equals(System.getenv("LUNA_MUSIC_LIVE")));
		String url = System.getenv("LUNA_MUSIC_LIVE_URL");
		assumeTrue(url != null && !url.isBlank());

		YamlConfigFile yaml = YamlConfigFile.empty(temp.resolve("config.yml"));
		String ytDlpPath = System.getenv("LUNA_MUSIC_YTDLP");

		if (ytDlpPath != null && !ytDlpPath.isBlank()) {
			yaml.set("tools.yt-dlp", ytDlpPath);
		}

		MusicConfig config = MusicConfig.from(yaml, temp, temp);
		YtDlp ytDlp = new YtDlp(config);
		Track track = ytDlp.describe(url);
		System.out.println("live resolved: " + track);
		assertTrue(track.live());

		long start = System.nanoTime();
		long frames = 0;
		long firstFrameMillis = -1;

		try (PcmDecoder decoder = PcmDecoder.stream(config, ytDlp.streamCommand(track))) {
			while (frames < 250 && (System.nanoTime() - start) < 60_000_000_000L) {
				short[] frame = decoder.poll();

				if (frame == null) {
					if (decoder.finished()) {
						break;
					}

					Thread.sleep(2);
					continue;
				}

				if (firstFrameMillis < 0) {
					firstFrameMillis = (System.nanoTime() - start) / 1_000_000;
				}

				frames++;
			}

			System.out.println("live: " + frames + " frames, first after " + firstFrameMillis + " ms, reason " + decoder.reason());
		}

		assertTrue(frames >= 250, "five seconds of live audio");
	}
}
