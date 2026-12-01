package dev.belikhun.luna.music.api.source;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.belikhun.luna.music.api.MusicConfig;
import dev.belikhun.luna.music.api.model.Track;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * Everything luna-music asks of yt-dlp: search, describe one URL, download one track.
 *
 * yt-dlp is the source layer on purpose. It covers every site StreamBot does
 * (YouTube, Twitch live and VODs, any direct media URL through its generic
 * extractor) and a thousand more, and when YouTube changes something the fix is
 * a new yt-dlp, not a new luna-music. It is called as a process with
 * {@code --ignore-config} so a stray config file on the host cannot change what
 * a request does.
 */
public final class YtDlp {
	private final MusicConfig config;

	public YtDlp(MusicConfig config) {
		this.config = config;
	}

	/**
	 * Search the configured provider.
	 *
	 * Flat extraction: one request to the site for the result page, rather than
	 * one per result to read each video's formats.
	 */
	public List<Track> search(String query, int limit) throws SourceException, InterruptedException {
		String target = config.searchPrefix() + Math.max(1, limit) + ":" + query.strip();
		JsonObject root = dump(List.of("--flat-playlist"), target);
		List<Track> tracks = new ArrayList<>();
		JsonArray entries = root.has("entries") && root.get("entries").isJsonArray()
			? root.getAsJsonArray("entries")
			: new JsonArray();

		for (JsonElement element : entries) {
			if (!element.isJsonObject()) {
				continue;
			}

			Track track = toTrack(element.getAsJsonObject());

			if (track != null) {
				tracks.add(track);
			}
		}

		return tracks;
	}

	/**
	 * The first entries of a playlist, flat: one request for the whole list.
	 * Entries without an id (deleted, private) are left out.
	 */
	public List<Track> playlist(String url, int limit) throws SourceException, InterruptedException {
		JsonObject root = dump(List.of("--flat-playlist", "--playlist-end", Integer.toString(Math.max(1, limit))), url);
		List<Track> tracks = new ArrayList<>();
		JsonArray entries = root.has("entries") && root.get("entries").isJsonArray()
			? root.getAsJsonArray("entries")
			: new JsonArray();

		for (JsonElement element : entries) {
			if (!element.isJsonObject()) {
				continue;
			}

			Track track = toTrack(element.getAsJsonObject());

			if (track != null) {
				tracks.add(track);
			}
		}

		return tracks;
	}

	/**
	 * The songs section of a YouTube Music search: releases, not videos. Flat
	 * entries carry only an id and a name; describe the one that is wanted.
	 */
	public List<Track> songs(String query, int limit) throws SourceException, InterruptedException {
		String encoded = java.net.URLEncoder.encode(query.strip(), java.nio.charset.StandardCharsets.UTF_8);
		return playlist("https://music.youtube.com/search?q=" + encoded + "#songs", limit);
	}

	/**
	 * Where a video's automatic captions in its own language can be fetched as
	 * json3 (the "-orig" track: speech recognition, timed word by word), or
	 * null when it has none. The URL is signed and short-lived: fetch it now.
	 */
	public String autoCaptionUrl(String url) throws SourceException, InterruptedException {
		JsonObject root = dump(List.of("--no-playlist", "--skip-download"), url);
		JsonElement captions = root.get("automatic_captions");

		if (captions == null || !captions.isJsonObject()) {
			return null;
		}

		for (java.util.Map.Entry<String, JsonElement> entry : captions.getAsJsonObject().entrySet()) {
			if (!entry.getKey().endsWith("-orig") || !entry.getValue().isJsonArray()) {
				continue;
			}

			for (JsonElement format : entry.getValue().getAsJsonArray()) {
				if (!format.isJsonObject() || !"json3".equals(string(format.getAsJsonObject(), "ext"))) {
					continue;
				}

				String link = string(format.getAsJsonObject(), "url");

				if (!link.isEmpty()) {
					return link;
				}
			}
		}

		return null;
	}

	/** Describe one URL. A playlist is refused rather than expanded. */
	public Track describe(String url) throws SourceException, InterruptedException {
		JsonObject root = dump(List.of("--no-playlist"), url);
		String type = string(root, "_type");

		if ("playlist".equals(type) || "multi_video".equals(type)) {
			throw new SourceException(SourceException.Kind.PLAYLIST, "danh sách phát");
		}

		Track track = toTrack(root);

		if (track == null) {
			throw new SourceException(SourceException.Kind.NOT_FOUND, "không có gì để phát");
		}

		return track;
	}

	/**
	 * Download a track's best audio into the cache.
	 *
	 * {@code --print after_move:filepath} is what names the file: the extension
	 * is the site's choice (webm, m4a, mp3, or a whole video when a site has no
	 * audio-only format), so it cannot be predicted, and it is a late print
	 * stage, so it does not imply {@code --simulate} the way plain {@code --print} does.
	 *
	 * @param stem the cache file name without extension
	 */
	public Path download(Track track, Path directory, String stem) throws SourceException, InterruptedException {
		List<String> command = base();
		// no --no-part here: the .part name is what keeps a download that died
		// halfway from being found by the cache as a finished file
		command.add("--no-playlist");
		command.add("-f");
		command.add("bestaudio/best[height<=480]/best");
		command.add("--max-filesize");
		command.add(config.maxFileSize());
		command.add("-o");
		command.add(directory.resolve(stem + ".%(ext)s").toString());
		command.add("--print");
		command.add("after_move:filepath");
		command.add("--");
		command.add(track.url());

		ProcessRunner.Result result = run(command, config.downloadTimeoutSeconds());

		if (!result.ok()) {
			throw new SourceException(SourceException.Kind.FAILED, result.reason());
		}

		String[] lines = result.stdout().strip().split("\\R");
		String last = lines.length == 0 ? "" : lines[lines.length - 1].strip();

		if (last.isEmpty()) {
			// --max-filesize skips quietly with exit 0 and prints nothing
			throw new SourceException(SourceException.Kind.FAILED, "tệp quá lớn (giới hạn " + config.maxFileSize() + ")");
		}

		return Path.of(last);
	}

	/**
	 * The command that streams a track's audio to stdout, for live streams,
	 * which have no file to download.
	 */
	public List<String> streamCommand(Track track) {
		List<String> command = base();
		command.add("--no-playlist");
		command.add("--no-part");
		command.add("-f");
		command.add("bestaudio/best");
		command.add("-o");
		command.add("-");
		command.add("--");
		command.add(track.url());
		return command;
	}

	private JsonObject dump(List<String> extra, String target) throws SourceException, InterruptedException {
		List<String> command = base();
		command.add("-J");
		command.addAll(extra);
		command.add("--");
		command.add(target);

		ProcessRunner.Result result = run(command, config.resolveTimeoutSeconds());

		if (!result.ok()) {
			String reason = result.reason();
			SourceException.Kind kind = reason.contains("Unsupported URL") || reason.contains("is not a valid URL")
				? SourceException.Kind.NOT_FOUND
				: SourceException.Kind.FAILED;
			throw new SourceException(kind, reason);
		}

		try {
			JsonElement parsed = JsonParser.parseString(result.stdout());

			if (!parsed.isJsonObject()) {
				throw new SourceException(SourceException.Kind.FAILED, "yt-dlp trả về dữ liệu lạ");
			}

			return parsed.getAsJsonObject();
		} catch (RuntimeException exception) {
			throw new SourceException(SourceException.Kind.FAILED, "không đọc được dữ liệu yt-dlp");
		}
	}

	private List<String> base() {
		List<String> command = new ArrayList<>();
		command.add(config.ytDlp());
		command.add("--ignore-config");
		command.add("--no-warnings");
		command.add("--no-progress");
		command.add("--socket-timeout");
		command.add("15");
		command.addAll(config.ytDlpArgs());
		return command;
	}

	private ProcessRunner.Result run(List<String> command, long timeoutSeconds) throws SourceException, InterruptedException {
		try {
			return ProcessRunner.run(command, timeoutSeconds);
		} catch (IOException exception) {
			throw new SourceException(SourceException.Kind.FAILED, "không chạy được yt-dlp (" + exception.getMessage() + ")");
		}
	}

	/**
	 * Read a track out of one info dict, full or flat. Null when it carries no
	 * id or URL, which is what a deleted or private search result looks like.
	 */
	static Track toTrack(JsonObject info) {
		String id = string(info, "id");
		String url = firstNonBlank(string(info, "webpage_url"), string(info, "original_url"), string(info, "url"));

		if (id.isEmpty() || url.isEmpty()) {
			return null;
		}

		String extractor = firstNonBlank(string(info, "extractor_key"), string(info, "ie_key"), string(info, "extractor"));
		String liveStatus = string(info, "live_status");
		boolean live = bool(info, "is_live") || "is_live".equals(liveStatus);
		String uploader = firstNonBlank(string(info, "uploader"), string(info, "channel"), string(info, "artist"));
		// fulltitle first: for a live stream, "title" carries the date and time of
		// the extraction appended, which reads as part of the name
		String title = firstNonBlank(string(info, "fulltitle"), string(info, "title"));

		long duration = number(info, "duration");
		return new Track(
			Track.key(extractor, id),
			title,
			uploader,
			live ? 0 : duration,
			url,
			live,
			false,
			string(info, "artist"),
			string(info, "track")
		);
	}

	private static String string(JsonObject object, String key) {
		JsonElement element = object.get(key);

		if (element == null || element.isJsonNull() || !element.isJsonPrimitive()) {
			return "";
		}

		return element.getAsString().strip();
	}

	private static long number(JsonObject object, String key) {
		JsonElement element = object.get(key);

		if (element == null || !element.isJsonPrimitive() || !element.getAsJsonPrimitive().isNumber()) {
			return 0;
		}

		return Math.round(element.getAsDouble());
	}

	private static boolean bool(JsonObject object, String key) {
		JsonElement element = object.get(key);
		return element != null && element.isJsonPrimitive() && element.getAsJsonPrimitive().isBoolean() && element.getAsBoolean();
	}

	private static String firstNonBlank(String... values) {
		for (String value : values) {
			if (value != null && !value.isBlank()) {
				return value;
			}
		}

		return "";
	}
}
