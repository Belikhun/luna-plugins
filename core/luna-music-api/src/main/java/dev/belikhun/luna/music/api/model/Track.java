package dev.belikhun.luna.music.api.model;

import java.util.Locale;

/**
 * One playable thing, as a source described it.
 *
 * @param key stable identity across requests ({@code youtube:dQw4w9WgXcQ}, {@code local:song.mp3});
 *            what duplicate detection and the cache key on
 * @param title human title, never blank
 * @param uploader channel or artist, blank when the source names nobody
 * @param durationSeconds length, 0 when unknown or live
 * @param url what yt-dlp is handed to fetch it, or the absolute path of a local file
 * @param live whether it has no end
 * @param local whether {@link #url} is a file on this machine rather than something to fetch
 * @param artist the performer as the source tags it, blank when it only has a free-form title;
 *               what a lyrics lookup prefers over guessing from the title
 * @param song the song's own name as the source tags it, blank likewise
 */
public record Track(
	String key,
	String title,
	String uploader,
	long durationSeconds,
	String url,
	boolean live,
	boolean local,
	String artist,
	String song
) {
	public Track {
		title = title == null || title.isBlank() ? url : title.strip();
		uploader = uploader == null ? "" : uploader.strip();
		artist = artist == null ? "" : artist.strip();
		song = song == null ? "" : song.strip();
		durationSeconds = Math.max(0, durationSeconds);
	}

	/** Build the identity a source gives a track: extractor plus its own id. */
	public static String key(String extractor, String id) {
		String source = extractor == null || extractor.isBlank() ? "url" : extractor;
		return source.toLowerCase(Locale.ROOT) + ":" + id;
	}

	/** Whether the length is known, i.e. a progress bar can be drawn. */
	public boolean hasDuration() {
		return durationSeconds > 0 && !live;
	}
}
