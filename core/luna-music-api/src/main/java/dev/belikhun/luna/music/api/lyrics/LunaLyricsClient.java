package dev.belikhun.luna.music.api.lyrics;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.belikhun.luna.music.api.MusicConfig;
import dev.belikhun.luna.music.api.model.Track;

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

/**
 * Luna Lyrics, the server's own lyrics store and sync editor.
 *
 * Reading is open and keyed by the track key, so what it serves was synced by
 * hand against the very audio that plays, with the tempo and the song's high
 * points marked. Everything else (a login code for a player, filing a song
 * for editing) presents the token from config.yml.
 */
public final class LunaLyricsClient {
	/** The name lyrics from here are credited to. */
	public static final String SOURCE = "Luna Lyrics";

	private static final String USER_AGENT = "luna-music";

	private final HttpClient http;

	public LunaLyricsClient(HttpClient http) {
		this.http = http;
	}

	/**
	 * What a lookup found.
	 *
	 * @param status 200 with a body, 304 when the cached revision still stands, 404 when the store has nothing
	 */
	public record Fetched(int status, String body) {
	}

	/** A one-time sign-in code for the editor. */
	public record LoginCode(String code, String url, long expiresInSeconds) {
	}

	/** A song filed for editing. */
	public record Filed(String url, boolean created, boolean audioSent) {
	}

	/** Whether lookups are on. */
	public static boolean reads(MusicConfig config) {
		return config.lunaLyricsEnabled() && !config.lunaLyricsUrl().isBlank();
	}

	/** Whether the token needed to file songs and ask for login codes is set. */
	public static boolean writes(MusicConfig config) {
		return reads(config) && !config.lunaLyricsToken().isBlank();
	}

	private static String encode(String value) {
		return URLEncoder.encode(value, StandardCharsets.UTF_8).replace("+", "%20");
	}

	/**
	 * The published lyrics for a track key.
	 *
	 * @param revision the revision already cached, 0 for none; answered with 304 when it is still current
	 */
	public Fetched fetch(MusicConfig config, String key, long revision) throws IOException, InterruptedException {
		HttpRequest.Builder request = HttpRequest.newBuilder(URI.create(config.lunaLyricsUrl() + "/api/v1/lyrics/" + encode(key)))
			// a slow store must not hold up a song: the other sources are right behind
			.timeout(Duration.ofSeconds(4))
			.header("User-Agent", USER_AGENT)
			.header("Accept", "application/json")
			.GET();

		if (revision > 0) {
			request.header("If-None-Match", "\"r" + revision + "\"");
		}

		HttpResponse<String> response = http.send(request.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
		return new Fetched(response.statusCode(), response.body());
	}

	/** The revision of a cached body, 0 when it cannot be read. */
	public static long revision(String body) {
		try {
			JsonObject root = JsonParser.parseString(body).getAsJsonObject();
			return root.has("revision") ? root.get("revision").getAsLong() : 0;
		} catch (RuntimeException exception) {
			return 0;
		}
	}

	/** Lyrics out of the store's JSON (no lines for an instrumental), or null when none of its lines can be shown. */
	public static Lyrics parse(String body) {
		JsonObject root;

		try {
			root = JsonParser.parseString(body).getAsJsonObject();
		} catch (RuntimeException exception) {
			return null;
		}

		List<Lyrics.Line> lines = new ArrayList<>();
		boolean wordTimed = false;
		JsonArray rawLines = array(root, "lines");

		for (int index = 0; index < rawLines.size(); index++) {
			JsonObject raw = rawLines.get(index).getAsJsonObject();
			String text = string(raw, "text");
			long start = number(raw, "start");
			long end = Math.max(start, number(raw, "end"));

			if (text.isBlank()) {
				continue;
			}

			// an unsynced line (the editor leaves it at zero) has no place in a timed display
			if (start == 0 && end == 0 && index > 0) {
				continue;
			}

			List<Lyrics.Word> words = new ArrayList<>();

			for (JsonElement element : array(raw, "words")) {
				JsonObject word = element.getAsJsonObject();
				String wordText = string(word, "text");

				if (!wordText.isBlank()) {
					long wordStart = number(word, "start");
					words.add(new Lyrics.Word(wordStart, Math.max(wordStart, number(word, "end")), wordText));
				}
			}

			if (words.isEmpty()) {
				words = LrcParser.spread(text.strip().split("\\s+"), start, end);
			} else {
				wordTimed = true;
			}

			lines.add(new Lyrics.Line(start, end, text, words));
		}

		// a song published with no lines at all is an instrumental: it keeps its beat and
		// kiai, and the lookup stops here instead of finding words for it elsewhere
		if (lines.isEmpty() && (!rawLines.isEmpty() || !root.has("lines"))) {
			return null;
		}

		List<Lyrics.TimingPoint> timing = new ArrayList<>();

		for (JsonElement element : array(root, "timing")) {
			JsonObject point = element.getAsJsonObject();
			double bpm = point.has("bpm") ? point.get("bpm").getAsDouble() : 0;
			int meter = (int) number(point, "meter");

			if (bpm >= 20 && bpm <= 1000) {
				timing.add(new Lyrics.TimingPoint(number(point, "time"), bpm, meter < 1 ? 4 : meter));
			}
		}

		List<Lyrics.Kiai> kiai = new ArrayList<>();

		for (JsonElement element : array(root, "kiai")) {
			JsonObject range = element.getAsJsonObject();
			long start = number(range, "start");
			long end = number(range, "end");

			if (end > start) {
				kiai.add(new Lyrics.Kiai(start, end));
			}
		}

		JsonObject metadata = root.has("metadata") && root.get("metadata").isJsonObject()
			? root.getAsJsonObject("metadata")
			: new JsonObject();
		List<String> languages = new ArrayList<>();

		// one tag by the editor's own rule, but a list typed into it ("vi, en") reads as one too
		for (String tag : string(metadata, "language").split("[,;/\\s]+")) {
			if (!tag.isBlank() && !languages.contains(tag)) {
				languages.add(tag);
			}
		}

		return new Lyrics(lines, wordTimed, SOURCE, timing, kiai, languages, string(metadata, "credits"));
	}

	/** Ask for a sign-in code on behalf of a player. */
	public LoginCode loginCode(MusicConfig config, UUID player, String name) throws IOException, InterruptedException {
		JsonObject body = new JsonObject();
		body.addProperty("uuid", player.toString());
		body.addProperty("name", name);
		JsonObject answer = post(config, "/api/v1/auth/codes", body);
		return new LoginCode(string(answer, "code"), string(answer, "url"), number(answer, "expiresInSeconds"));
	}

	/**
	 * File a track for editing: its metadata, the lyrics being shown (null for
	 * none) and its audio (null when there is no file to send).
	 *
	 * @param submitter the player who asked
	 */
	public Filed submit(MusicConfig config, Track track, Lyrics lyrics, Path audio, String submitter) throws IOException, InterruptedException {
		JsonObject metadata = new JsonObject();
		metadata.addProperty("title", track.song().isBlank() ? track.title() : track.song());
		metadata.addProperty("artist", track.artist().isBlank() ? track.uploader() : track.artist());
		metadata.addProperty("durationMillis", track.durationSeconds() * 1000L);
		metadata.addProperty("url", track.local() ? "" : track.url());

		JsonArray lines = new JsonArray();

		if (lyrics != null) {
			for (Lyrics.Line line : lyrics.lines()) {
				JsonObject entry = new JsonObject();
				entry.addProperty("start", line.startMillis());
				entry.addProperty("end", line.endMillis());
				entry.addProperty("text", line.text());
				JsonArray words = new JsonArray();

				// evenly spread words are a guess the editor can make again; only measured ones travel
				if (lyrics.wordTimed()) {
					for (Lyrics.Word word : line.words()) {
						JsonObject wordEntry = new JsonObject();
						wordEntry.addProperty("start", word.startMillis());
						wordEntry.addProperty("end", word.endMillis());
						wordEntry.addProperty("text", word.text());
						words.add(wordEntry);
					}
				}

				entry.add("words", words);
				lines.add(entry);
			}
		}

		JsonObject body = new JsonObject();
		body.addProperty("key", track.key());
		body.add("metadata", metadata);
		body.add("lines", lines);
		body.addProperty("source", lyrics == null ? "" : lyrics.source());
		body.addProperty("submitter", submitter);

		JsonObject answer = post(config, "/api/v1/submissions", body);
		boolean audioSent = false;

		boolean stored = answer.has("hasAudio") && answer.get("hasAudio").getAsBoolean();

		if (audio != null && !stored) {
			HttpRequest upload = HttpRequest.newBuilder(URI.create(string(answer, "audioUrl")))
				.timeout(Duration.ofMinutes(5))
				.header("User-Agent", USER_AGENT)
				.header("Authorization", "Bearer " + config.lunaLyricsToken())
				.header("Content-Type", mediaType(audio))
				.PUT(HttpRequest.BodyPublishers.ofFile(audio))
				.build();
			HttpResponse<String> response = http.send(upload, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));

			if (response.statusCode() != 200) {
				throw new IOException("audio upload answered " + response.statusCode() + ": " + shorten(response.body()));
			}

			audioSent = true;
		}

		return new Filed(string(answer, "url"), answer.has("created") && answer.get("created").getAsBoolean(), audioSent);
	}

	private JsonObject post(MusicConfig config, String path, JsonObject body) throws IOException, InterruptedException {
		HttpRequest request = HttpRequest.newBuilder(URI.create(config.lunaLyricsUrl() + path))
			.timeout(Duration.ofSeconds(15))
			.header("User-Agent", USER_AGENT)
			.header("Authorization", "Bearer " + config.lunaLyricsToken())
			.header("Content-Type", "application/json")
			.POST(HttpRequest.BodyPublishers.ofString(body.toString(), StandardCharsets.UTF_8))
			.build();
		HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));

		if (response.statusCode() != 200) {
			throw new IOException(path + " answered " + response.statusCode() + ": " + shorten(response.body()));
		}

		try {
			return JsonParser.parseString(response.body()).getAsJsonObject();
		} catch (RuntimeException exception) {
			throw new IOException(path + " did not answer JSON");
		}
	}

	/** What a browser will make of the file, from the container yt-dlp left it in. */
	static String mediaType(Path file) {
		String name = file.getFileName().toString().toLowerCase(Locale.ROOT);
		String extension = name.contains(".") ? name.substring(name.lastIndexOf('.') + 1) : "";

		return switch (extension) {
			case "webm", "weba" -> "audio/webm";
			case "m4a", "mp4", "aac" -> "audio/mp4";
			case "opus", "ogg", "oga" -> "audio/ogg";
			case "mp3" -> "audio/mpeg";
			case "flac" -> "audio/flac";
			case "wav" -> "audio/wav";
			default -> "audio/x-unknown";
		};
	}

	private static String shorten(String value) {
		String flat = value == null ? "" : value.replaceAll("\\s+", " ").strip();
		return flat.length() > 160 ? flat.substring(0, 160) : flat;
	}

	private static JsonArray array(JsonObject object, String key) {
		return object.has(key) && object.get(key).isJsonArray() ? object.getAsJsonArray(key) : new JsonArray();
	}

	private static String string(JsonObject object, String key) {
		return object.has(key) && object.get(key).isJsonPrimitive() ? object.get(key).getAsString() : "";
	}

	private static long number(JsonObject object, String key) {
		try {
			return object.has(key) && object.get(key).isJsonPrimitive() ? Math.round(object.get(key).getAsDouble()) : 0;
		} catch (RuntimeException exception) {
			return 0;
		}
	}
}
