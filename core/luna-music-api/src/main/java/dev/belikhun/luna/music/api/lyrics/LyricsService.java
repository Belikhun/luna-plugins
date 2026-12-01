package dev.belikhun.luna.music.api.lyrics;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.belikhun.luna.core.api.logging.LunaLogger;
import dev.belikhun.luna.music.api.MusicConfig;
import dev.belikhun.luna.music.api.cache.AudioCache;
import dev.belikhun.luna.music.api.model.Track;

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.text.Normalizer;
import java.time.Duration;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;

/**
 * Finds a track's synced lyrics and keeps them beside the audio.
 *
 * Luna Lyrics, the server's own store, wins over everything. After it, the
 * sources are asked in the order that gives the best timing:
 *
 * YouTube's automatic captions in the video's own language, when the video has
 * them: speech recognition times every word against the very upload that is
 * playing. Recognition of singing is rough, but the timing is measured; the
 * owner prefers it to SimpMusic. It can be switched off in config.yml.
 *
 * SimpMusic Lyrics is keyed by YouTube video id, so what it returns was timed
 * against the very upload that is playing, music-video intro and all, and it
 * often carries word times. Its maintainers describe the read API as public,
 * for personal and non-commercial use, behind bot protection; it answers a
 * request that identifies itself the way their own app does, which is what the
 * configured user agent is for. It can be switched off in config.yml.
 *
 * LRCLIB is an open, keyless database searched by title. A title match is a
 * guess, so two checks keep a wrong one out, because wrong lyrics are worse
 * than none: the record must be about as long as what is playing (a music
 * video with a spoken intro is a different timing from the album cut), and its
 * song name must actually appear in the track's title.
 *
 * Measured word times beat line times whichever source has them. Answers are
 * cached on disk, misses included, so a song is asked about once.
 */
public final class LyricsService {
	private static final String USER_AGENT = "luna-music (https://github.com/Belikhun/luna-plugins)";

	/** A miss is asked again after this long: somebody may have uploaded lyrics since. */
	private static final long MISS_RETRY_MILLIS = 24 * 3600 * 1000L;

	/** With Luna Lyrics on, an answer in memory is asked again once it is this old. */
	private static final long MEMORY_REVALIDATE_MILLIS = 20_000L;

	private static final String SIMPMUSIC = "SimpMusic";
	private static final String YOUTUBE = "YouTube";

	/** Where a track's automatic captions can be fetched; null when it has none. */
	@FunctionalInterface
	public interface CaptionSource {
		String captionUrl(Track track) throws Exception;
	}

	private volatile CaptionSource captions = track -> null;
	private static final String LRCLIB = "LRCLIB";

	private final LunaLogger logger;
	private final Executor executor;
	private final HttpClient http;
	private final Map<String, CompletableFuture<Optional<Lyrics>>> memory = new ConcurrentHashMap<>();
	private final Map<String, Long> loadedAt = new ConcurrentHashMap<>();
	private final LunaLyricsClient luna;
	private volatile MusicConfig config;

	public LyricsService(LunaLogger logger, MusicConfig config, Executor executor) {
		this.logger = logger;
		this.config = config;
		this.executor = executor;
		this.http = HttpClient.newBuilder()
			.connectTimeout(Duration.ofSeconds(8))
			.followRedirects(HttpClient.Redirect.NORMAL)
			.build();
		this.luna = new LunaLyricsClient(http);
	}

	/** How automatic captions are found: the engine hands in its yt-dlp. */
	public void captions(CaptionSource source) {
		this.captions = source;
	}

	/** The server's own lyrics store: login codes and filing songs for editing. */
	public LunaLyricsClient luna() {
		return luna;
	}

	/** Forget what memory holds for a track, so the next lookup asks again. */
	public void forget(Track track) {
		memory.remove(track.key());
		loadedAt.remove(track.key());
	}

	public void config(MusicConfig next) {
		this.config = next;
	}

	private Path directory() {
		return config.cacheDirectory().resolve("lyrics");
	}

	/** The track's lyrics, from memory, disk or LRCLIB; empty when there are none worth showing. Never fails. */
	public CompletableFuture<Optional<Lyrics>> find(Track track) {
		if (!config.lyricsEnabled() || track.live() || !track.hasDuration()) {
			return CompletableFuture.completedFuture(Optional.empty());
		}

		// an edit published in the store should show on the next play, not after a
		// restart: an answer older than the gap between prefetch and play is asked again
		Long loaded = loadedAt.get(track.key());
		CompletableFuture<Optional<Lyrics>> held = memory.get(track.key());

		if (LunaLyricsClient.reads(config) && held != null && held.isDone() && loaded != null
			&& System.currentTimeMillis() - loaded > MEMORY_REVALIDATE_MILLIS) {
			memory.remove(track.key(), held);
		}

		return memory.computeIfAbsent(track.key(), ignored -> CompletableFuture
			.supplyAsync(() -> load(track), executor)
			.exceptionally(error -> {
				logger.warn("Không lấy được lời bài hát cho " + track.title() + ": " + error);
				return Optional.empty();
			}));
	}

	/** Drop lyric files nobody has used for as long as the audio cache keeps audio. */
	public void evict() {
		AudioCache.sweep(directory(), config.cacheMaxAgeSeconds(), Long.MAX_VALUE, java.util.Set.of());
		memory.entrySet().removeIf(entry -> entry.getValue().isDone() && memory.size() > 500);
	}

	/**
	 * Luna Lyrics' answer for a track: synced by hand against this very audio,
	 * so it wins over everything else. The body is kept beside the other cached
	 * lyrics and revalidated by revision; when the store cannot be reached the
	 * kept copy still plays. Empty when the store has nothing published.
	 */
	private Optional<Lyrics> lunaLyrics(Track track, String stem) {
		MusicConfig current = config;

		if (!LunaLyricsClient.reads(current)) {
			return Optional.empty();
		}

		Path file = directory().resolve(stem + ".luna.json");
		String cached = null;

		try {
			if (Files.isRegularFile(file)) {
				cached = Files.readString(file, StandardCharsets.UTF_8);
			}

			LunaLyricsClient.Fetched fetched = luna.fetch(current, track.key(), cached == null ? 0 : LunaLyricsClient.revision(cached));

			if (fetched.status() == 200) {
				Files.createDirectories(directory());
				Files.writeString(file, fetched.body(), StandardCharsets.UTF_8);
				cached = fetched.body();
			} else if (fetched.status() == 404) {
				// unpublished since: the copy must not outlive it
				Files.deleteIfExists(file);
				return Optional.empty();
			} else if (fetched.status() == 304 && cached != null) {
				touch(file);
			}
		} catch (IOException exception) {
			logger.debug("Luna Lyrics không trả lời cho " + track.title() + ": " + exception.getMessage());
		} catch (InterruptedException exception) {
			Thread.currentThread().interrupt();
			return Optional.empty();
		}

		return cached == null ? Optional.empty() : Optional.ofNullable(LunaLyricsClient.parse(cached));
	}

	private Optional<Lyrics> load(Track track) {
		String stem = AudioCache.stem(track);
		loadedAt.put(track.key(), System.currentTimeMillis());
		Optional<Lyrics> own = lunaLyrics(track, stem);

		if (own.isPresent()) {
			return own;
		}

		Path wordFile = directory().resolve(stem + ".yml");
		Path lineFile = directory().resolve(stem + ".lrc");
		Path missFile = directory().resolve(stem + ".none");
		Path sourceFile = directory().resolve(stem + ".src");

		try {
			if (Files.isRegularFile(wordFile)) {
				touch(wordFile);
				return credited(LyricsfileParser.parse(Files.readString(wordFile, StandardCharsets.UTF_8)), sourceFile, LRCLIB);
			}

			if (Files.isRegularFile(lineFile)) {
				touch(lineFile);
				return credited(LrcParser.parse(Files.readString(lineFile, StandardCharsets.UTF_8)), sourceFile, "");
			}

			if (Files.isRegularFile(missFile)
				&& System.currentTimeMillis() - Files.getLastModifiedTime(missFile).toMillis() < MISS_RETRY_MILLIS) {
				return Optional.empty();
			}

			Files.createDirectories(directory());

			String captionLrc = youtubeCaptions(track);
			Lyrics captioned = captionLrc == null ? null : LrcParser.parse(captionLrc);

			if (captioned != null && captioned.wordTimed()) {
				Files.writeString(lineFile, captionLrc, StandardCharsets.UTF_8);
				Files.writeString(sourceFile, YOUTUBE, StandardCharsets.UTF_8);
				Files.deleteIfExists(missFile);
				return Optional.of(captioned.from(YOUTUBE));
			}

			// best first: words timed against this very video, words timed against
			// the song, then lines in the same order
			String videoLrc = simpMusic(track);
			Lyrics video = videoLrc == null ? null : LrcParser.parse(videoLrc);

			if (video != null && video.wordTimed()) {
				Files.writeString(lineFile, videoLrc, StandardCharsets.UTF_8);
				Files.writeString(sourceFile, SIMPMUSIC, StandardCharsets.UTF_8);
				Files.deleteIfExists(missFile);
				return Optional.of(video.from(SIMPMUSIC));
			}

			JsonObject record = search(track);

			if (record != null && bool(record, "hasWordSync")) {
				String yaml = string(record, "lyricsfile");
				Lyrics lyrics = LyricsfileParser.parse(yaml);

				if (lyrics != null) {
					Files.writeString(wordFile, yaml, StandardCharsets.UTF_8);
					Files.writeString(sourceFile, LRCLIB, StandardCharsets.UTF_8);
					Files.deleteIfExists(missFile);
					return Optional.of(lyrics.from(LRCLIB));
				}
			}

			if (video != null) {
				Files.writeString(lineFile, videoLrc, StandardCharsets.UTF_8);
				Files.writeString(sourceFile, SIMPMUSIC, StandardCharsets.UTF_8);
				Files.deleteIfExists(missFile);
				return Optional.of(video.from(SIMPMUSIC));
			}

			String lrc = record == null ? "" : string(record, "syncedLyrics");
			Lyrics lyrics = lrc.isBlank() ? null : LrcParser.parse(lrc);

			if (lyrics == null) {
				Files.writeString(missFile, "", StandardCharsets.UTF_8);
				return Optional.empty();
			}

			Files.writeString(lineFile, lrc, StandardCharsets.UTF_8);
			Files.writeString(sourceFile, LRCLIB, StandardCharsets.UTF_8);
			Files.deleteIfExists(missFile);
			return Optional.of(lyrics.from(LRCLIB));
		} catch (IOException exception) {
			logger.warn("Không lấy được lời bài hát cho " + track.title() + ": " + exception.getMessage());
			return Optional.empty();
		} catch (InterruptedException exception) {
			Thread.currentThread().interrupt();
			return Optional.empty();
		}
	}

	/**
	 * Lyrics read back from the cache, with the service that supplied them:
	 * kept in a small file of its own, since neither cached format has a place
	 * for it. A file cached before sources were recorded gets the fallback.
	 */
	private static Optional<Lyrics> credited(Lyrics lyrics, Path sourceFile, String fallback) {
		if (lyrics == null) {
			return Optional.empty();
		}

		String source = fallback;

		try {
			if (Files.isRegularFile(sourceFile)) {
				touch(sourceFile);
				source = Files.readString(sourceFile, StandardCharsets.UTF_8).strip();
			}
		} catch (IOException ignored) {
			// the lyrics still play; they are just not credited
		}

		return Optional.of(lyrics.from(source));
	}

	/**
	 * A YouTube video's automatic captions as enhanced LRC, or null when the
	 * source is off, the track is not a YouTube video, or it has no captions
	 * timed word by word. Any failure is "none": the next source is asked.
	 */
	private String youtubeCaptions(Track track) throws InterruptedException {
		if (!config.youtubeCaptionsEnabled() || !track.key().startsWith("youtube:")) {
			return null;
		}

		try {
			String url = captions.captionUrl(track);

			if (url == null) {
				return null;
			}

			HttpRequest request = HttpRequest.newBuilder(URI.create(url))
				.timeout(Duration.ofSeconds(12))
				.header("User-Agent", USER_AGENT)
				.GET()
				.build();
			HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));

			return response.statusCode() == 200 ? YoutubeCaptions.toLrc(response.body()) : null;
		} catch (InterruptedException exception) {
			throw exception;
		} catch (Exception exception) {
			logger.debug("Không lấy được phụ đề tự động cho " + track.title() + ": " + exception.getMessage());
			return null;
		}
	}

	/**
	 * SimpMusic's lyrics for a YouTube video, as LRC: the word-timed form when a
	 * record has one, else the line-timed one. Null for anything that is not a
	 * YouTube track, when the source is off, and when it has nothing.
	 */
	private String simpMusic(Track track) throws IOException, InterruptedException {
		MusicConfig current = config;

		if (!current.simpMusicEnabled() || !track.key().startsWith("youtube:")) {
			return null;
		}

		String videoId = track.key().substring("youtube:".length());
		String url = current.simpMusicUrl() + "/v1/" + URLEncoder.encode(videoId, StandardCharsets.UTF_8);
		HttpRequest request = HttpRequest.newBuilder(URI.create(url))
			.timeout(Duration.ofSeconds(12))
			.header("User-Agent", current.simpMusicAgent())
			.header("Accept", "application/json")
			.GET()
			.build();
		HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));

		if (response.statusCode() != 200) {
			return null;
		}

		JsonElement parsed;

		try {
			parsed = JsonParser.parseString(response.body());
		} catch (RuntimeException exception) {
			// bot protection answers with a page, not JSON
			return null;
		}

		if (!parsed.isJsonObject() || !parsed.getAsJsonObject().has("data")) {
			return null;
		}

		JsonElement data = parsed.getAsJsonObject().get("data");
		JsonArray records = new JsonArray();

		if (data.isJsonArray()) {
			records = data.getAsJsonArray();
		} else if (data.isJsonObject()) {
			records.add(data);
		}

		String best = null;
		double bestScore = Double.NEGATIVE_INFINITY;

		for (JsonElement element : records) {
			if (!element.isJsonObject()) {
				continue;
			}

			JsonObject record = element.getAsJsonObject();
			String rich = string(record, "richSyncLyrics");
			String synced = string(record, "syncedLyrics");
			String lrc = !rich.isBlank() ? rich : synced;

			if (lrc.isBlank() || foreignScript(track.title(), lrc)) {
				continue;
			}

			// several people may have contributed for one video: words first, then the community's vote
			double score = (!rich.isBlank() ? 1000 : 0) + number(record, "vote");

			if (score > bestScore) {
				bestScore = score;
				best = lrc;
			}
		}

		return best;
	}

	/** The best LRCLIB record for a track, or null. */
	private JsonObject search(Track track) throws IOException, InterruptedException {
		String wanted = fold(track.title() + " " + track.song());
		JsonObject best = null;
		double bestScore = Double.NEGATIVE_INFINITY;

		for (String query : TitleCleaner.queries(track)) {
			String url = config.lyricsUrl() + "/api/search?q=" + URLEncoder.encode(query, StandardCharsets.UTF_8);
			HttpRequest request = HttpRequest.newBuilder(URI.create(url))
				.timeout(Duration.ofSeconds(12))
				.header("User-Agent", USER_AGENT)
				.header("Accept", "application/json")
				.GET()
				.build();
			HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));

			if (response.statusCode() != 200) {
				continue;
			}

			JsonElement parsed = JsonParser.parseString(response.body());

			if (!parsed.isJsonArray()) {
				continue;
			}

			JsonArray results = parsed.getAsJsonArray();

			for (JsonElement element : results) {
				if (!element.isJsonObject()) {
					continue;
				}

				JsonObject record = element.getAsJsonObject();
				boolean words = bool(record, "hasWordSync");

				if (!words && string(record, "syncedLyrics").isBlank()) {
					continue;
				}

				double difference = Math.abs(number(record, "duration") - track.durationSeconds());
				String name = fold(string(record, "trackName"));

				if (difference > config.lyricsToleranceSeconds() || name.isEmpty() || !wanted.contains(name)) {
					continue;
				}

				if (foreignScript(track.title(), words ? string(record, "plainLyrics") : string(record, "syncedLyrics"))) {
					continue;
				}

				// measured words beat everything; then the closest length
				double score = (words ? 100 : 0) - difference;

				if (score > bestScore) {
					bestScore = score;
					best = record;
				}
			}

			if (best != null && bool(best, "hasWordSync")) {
				break;
			}
		}

		return best;
	}

	/**
	 * Whether lyrics are a translation into another writing system: mostly Han,
	 * kana or hangul under a title that has none. Community databases hold
	 * translations filed under the original's id, and a Vietnamese song should
	 * not come up in Chinese.
	 */
	static boolean foreignScript(String title, String lyrics) {
		if (eastAsianShare(title) > 0.05) {
			return false;
		}

		return eastAsianShare(lyrics) > 0.4;
	}

	private static double eastAsianShare(String text) {
		int letters = 0;
		int eastAsian = 0;

		for (int index = 0; index < text.length(); ) {
			int point = text.codePointAt(index);
			index += Character.charCount(point);

			if (!Character.isLetter(point)) {
				continue;
			}

			letters++;
			Character.UnicodeScript script = Character.UnicodeScript.of(point);

			if (script == Character.UnicodeScript.HAN
				|| script == Character.UnicodeScript.HIRAGANA
				|| script == Character.UnicodeScript.KATAKANA
				|| script == Character.UnicodeScript.HANGUL) {
				eastAsian++;
			}
		}

		return letters == 0 ? 0 : eastAsian / (double) letters;
	}

	/** Lower-case, accents off, punctuation to spaces: how two spellings of one title compare. */
	static String fold(String value) {
		String decomposed = Normalizer.normalize(value, Normalizer.Form.NFD).replaceAll("\\p{M}+", "");
		return decomposed
			.replace('đ', 'd')
			.replace('Đ', 'D')
			.toLowerCase(Locale.ROOT)
			.replaceAll("[^\\p{L}\\p{N}]+", " ")
			.strip();
	}

	private static void touch(Path path) {
		try {
			Files.setLastModifiedTime(path, java.nio.file.attribute.FileTime.fromMillis(System.currentTimeMillis()));
		} catch (IOException ignored) {
			// only eviction order suffers
		}
	}

	private static String string(JsonObject object, String key) {
		JsonElement element = object.get(key);
		return element == null || element.isJsonNull() || !element.isJsonPrimitive() ? "" : element.getAsString();
	}

	private static double number(JsonObject object, String key) {
		JsonElement element = object.get(key);
		return element != null && element.isJsonPrimitive() && element.getAsJsonPrimitive().isNumber() ? element.getAsDouble() : 0;
	}

	private static boolean bool(JsonObject object, String key) {
		JsonElement element = object.get(key);
		return element != null && element.isJsonPrimitive() && element.getAsJsonPrimitive().isBoolean() && element.getAsBoolean();
	}
}
