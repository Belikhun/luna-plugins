package dev.belikhun.luna.music.api.source;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Reads what a Spotify track link names, so the same song can be played from
 * somewhere playable. Spotify's audio is DRM-protected and yt-dlp does not
 * fetch it; the link is only a way of saying which song.
 *
 * The public embed page (the player a blog post shows) carries the track's
 * name, artists and length without a login.
 */
public final class SpotifyLinks {
	private static final Pattern TRACK = Pattern.compile("^https?://open\\.spotify\\.com/(?:intl-[a-z-]+/)?track/([A-Za-z0-9]+)");
	private static final Pattern NAME = Pattern.compile("\"name\":\"((?:[^\"\\\\]|\\\\.)*)\"");
	private static final Pattern ARTIST = Pattern.compile("\"artists\":\\[\\{\"name\":\"((?:[^\"\\\\]|\\\\.)*)\"");
	private static final Pattern DURATION = Pattern.compile("\"duration\":(\\d+)");

	private static final HttpClient HTTP = HttpClient.newBuilder()
		.connectTimeout(Duration.ofSeconds(8))
		.followRedirects(HttpClient.Redirect.NORMAL)
		.build();

	/**
	 * @param durationSeconds 0 when the page does not say
	 */
	public record Song(String name, String artist, long durationSeconds) {
		public String query() {
			return (artist + " " + name).strip();
		}
	}

	private SpotifyLinks() {
	}

	public static boolean isTrack(String url) {
		return url != null && TRACK.matcher(url).find();
	}

	public static Optional<Song> read(String url) throws InterruptedException {
		Matcher track = TRACK.matcher(url);

		if (!track.find()) {
			return Optional.empty();
		}

		HttpRequest request = HttpRequest.newBuilder(URI.create("https://open.spotify.com/embed/track/" + track.group(1)))
			.timeout(Duration.ofSeconds(12))
			.header("User-Agent", "Mozilla/5.0")
			.GET()
			.build();

		try {
			HttpResponse<String> response = HTTP.send(request, HttpResponse.BodyHandlers.ofString());

			if (response.statusCode() != 200) {
				return Optional.empty();
			}

			return parse(response.body());
		} catch (IOException exception) {
			return Optional.empty();
		}
	}

	static Optional<Song> parse(String page) {
		Matcher artist = ARTIST.matcher(page);

		if (!artist.find()) {
			return Optional.empty();
		}

		// the track's own name is the one nearest before its artists; the page
		// names other things (the embed, related entities) elsewhere
		Matcher name = NAME.matcher(page);
		String found = null;

		while (name.find() && name.start() < artist.start()) {
			found = name.group(1);
		}

		if (found == null || found.isBlank()) {
			return Optional.empty();
		}

		Matcher duration = DURATION.matcher(page);
		long seconds = duration.find() ? Long.parseLong(duration.group(1)) / 1000 : 0;
		return Optional.of(new Song(unescape(found), unescape(artist.group(1)), seconds));
	}

	private static String unescape(String json) {
		return com.google.gson.JsonParser.parseString("\"" + json + "\"").getAsString();
	}
}
