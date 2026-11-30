package dev.belikhun.luna.music.api.source;

import dev.belikhun.luna.music.api.model.Track;

import java.util.ArrayList;
import java.util.List;

/**
 * What to play after a track when nobody has asked for anything: YouTube's own
 * radio for it.
 *
 * YouTube Music's radio ({@code list=RDAMVM<id>}) stays on songs, so it is
 * asked first; the plain Mix ({@code list=RD<id>}) answers for videos Music does
 * not know. Both are one flat yt-dlp call of about two seconds. A track from
 * anywhere else (a local file, another site) is first matched to a YouTube
 * video by searching its name, and that video's radio is used.
 */
public final class Recommender {
	private static final String YOUTUBE_PREFIX = "youtube:";

	private final YtDlp ytDlp;

	public Recommender(YtDlp ytDlp) {
		this.ytDlp = ytDlp;
	}

	/**
	 * Tracks to follow the seed, best first, the seed itself left out.
	 */
	public List<Track> related(Track seed, int limit) throws SourceException, InterruptedException {
		String videoId = youtubeId(seed);

		if (videoId == null) {
			videoId = matchOnYoutube(seed);
		}

		if (videoId == null) {
			return List.of();
		}

		List<Track> found = radio("https://music.youtube.com/watch?v=" + videoId + "&list=RDAMVM" + videoId, limit);

		if (found.size() <= 1) {
			found = radio("https://www.youtube.com/watch?v=" + videoId + "&list=RD" + videoId, limit);
		}

		List<Track> related = new ArrayList<>();

		for (Track track : found) {
			if (track.key().equals(seed.key()) || track.key().equals(YOUTUBE_PREFIX + videoId)) {
				continue;
			}

			related.add(onWatchPage(track));
		}

		return related;
	}

	private List<Track> radio(String url, int limit) throws InterruptedException {
		try {
			return ytDlp.playlist(url, limit + 1);
		} catch (SourceException exception) {
			return List.of();
		}
	}

	private String matchOnYoutube(Track seed) throws InterruptedException {
		String query = !seed.artist().isBlank() && !seed.song().isBlank()
			? seed.artist() + " " + seed.song()
			: seed.title();

		try {
			for (Track hit : ytDlp.search(query, 1)) {
				String id = youtubeId(hit);

				if (id != null) {
					return id;
				}
			}
		} catch (SourceException ignored) {
			// no match is no recommendation, not an error
		}

		return null;
	}

	static String youtubeId(Track track) {
		if (track.local() || !track.key().startsWith(YOUTUBE_PREFIX)) {
			return null;
		}

		String id = track.key().substring(YOUTUBE_PREFIX.length());
		return id.isBlank() ? null : id;
	}

	/**
	 * The radio hands out music.youtube.com links; the same video's watch page
	 * is what a request for it would have stored, and what a player sees in a
	 * favorites list.
	 */
	private static Track onWatchPage(Track track) {
		String url = track.url().replace("://music.youtube.com/", "://www.youtube.com/");

		return new Track(
			track.key(),
			track.title(),
			track.uploader(),
			track.durationSeconds(),
			url,
			track.live(),
			track.local(),
			track.artist(),
			track.song()
		);
	}
}
