package dev.belikhun.luna.music.api.lyrics;

import dev.belikhun.luna.music.api.model.Track;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/**
 * Turns a video title into something a lyrics database knows.
 *
 * "SƠN TÙNG M-TP | CHÚNG TA CỦA HIỆN TẠI | OFFICIAL MUSIC VIDEO" is a title to
 * YouTube and noise to a lyrics search; the song is the middle third. When the
 * source tags the artist and song itself (YouTube Music uploads do), those are
 * used and nothing is guessed.
 */
public final class TitleCleaner {
	private static final Pattern BRACKETS = Pattern.compile("\\([^)]*\\)|\\[[^\\]]*]|【[^】]*】|「[^」]*」");
	private static final Pattern SEPARATOR = Pattern.compile("\\s+[-–—|:]\\s+|\\s*\\|\\s*|\\s+//\\s+");
	private static final Pattern NOISE = Pattern.compile(
		"(?i)\\b(official|music video|lyric video|lyrics?|video|audio|visuali[sz]er|mv|m/v|hd|4k|remaster(ed)?|full|karaoke|live|performance|teaser|trailer)\\b"
	);
	private static final Pattern FEATURING = Pattern.compile("(?i)\\s+(ft\\.?|feat\\.?|featuring|x)\\s+.*$");
	private static final Pattern TOPIC = Pattern.compile("(?i)\\s+-\\s+topic$|\\s*(official|vevo)$");

	private TitleCleaner() {
	}

	/**
	 * Search strings to try, best first. Never empty.
	 */
	public static List<String> queries(Track track) {
		List<String> queries = new ArrayList<>();

		if (!track.song().isBlank()) {
			queries.add((track.artist() + " " + track.song()).strip());
		}

		String stripped = BRACKETS.matcher(track.title()).replaceAll(" ").strip();
		List<String> parts = new ArrayList<>();

		for (String part : SEPARATOR.split(stripped)) {
			String cleaned = NOISE.matcher(part).replaceAll(" ").replaceAll("\\s+", " ").strip();

			if (!cleaned.isEmpty()) {
				parts.add(cleaned);
			}
		}

		String uploader = TOPIC.matcher(track.uploader()).replaceAll("").strip();

		if (parts.size() >= 2) {
			// "Artist - Song" is the convention; keep both, drop guest credits from the song
			String song = FEATURING.matcher(parts.get(1)).replaceAll("").strip();
			queries.add(parts.get(0) + " " + (song.isEmpty() ? parts.get(1) : song));
			queries.add(song.isEmpty() ? parts.get(1) : song);
		} else if (parts.size() == 1) {
			queries.add((uploader + " " + parts.get(0)).strip());
			queries.add(parts.get(0));
		}

		if (queries.isEmpty()) {
			queries.add(track.title());
		}

		return queries.stream().distinct().toList();
	}
}
