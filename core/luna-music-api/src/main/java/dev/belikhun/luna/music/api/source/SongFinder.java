package dev.belikhun.luna.music.api.source;

import dev.belikhun.luna.music.api.model.Track;

import java.text.Normalizer;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;

/**
 * Finds a song's own release on YouTube Music: the audio as the label
 * published it, where the music video of the same song often opens with a
 * scene, pauses for dialogue and runs on after the last note.
 *
 * The songs section of a YouTube Music search is asked, and a hit is taken
 * only when every word of its title is in what was asked for. That is what
 * keeps a search for something that is not a song (a stream, a podcast, a
 * meme) from being answered with whatever song sits nearest: such a query
 * simply finds nothing here and the caller falls back to a plain search.
 */
public final class SongFinder {
	/** How many song hits are looked at for one whose title fits. */
	private static final int CANDIDATES = 3;

	private final YtDlp ytDlp;

	public SongFinder(YtDlp ytDlp) {
		this.ytDlp = ytDlp;
	}

	/**
	 * The song release for a query, fully described; empty when none fits.
	 * Never fails: any trouble is "no song found".
	 */
	public Optional<Track> find(String query) throws InterruptedException {
		try {
			for (Track hit : ytDlp.songs(query, CANDIDATES)) {
				if (titleFits(hit.title(), query)) {
					return Optional.of(tidy(ytDlp.describe(hit.url())));
				}
			}
		} catch (SourceException ignored) {
			// the caller has a plain search to fall back on
		}

		return Optional.empty();
	}

	/**
	 * Titles that name a music video: the video cut usually opens with a scene,
	 * stops for dialogue or runs past the song, so a search avoids them. Matched
	 * as whole words of the folded title, so "MVP" or "Video" alone do not count.
	 */
	private static final List<String> MUSIC_VIDEO_PHRASES = List.of(
		"mv", "m v", "music video", "official video", "video official", "video clip", "videoclip",
		"official clip", "clip official", "teaser", "trailer"
	);

	/** Whether a title says it is a music video (MV, M/V, Official Music Video, Video Clip...). */
	public static boolean musicVideo(String title) {
		String padded = " " + fold(title) + " ";

		for (String phrase : MUSIC_VIDEO_PHRASES) {
			if (padded.contains(" " + phrase + " ")) {
				return true;
			}
		}

		return false;
	}

	/** Whether every word of a song's title (brackets aside) was asked for. */
	static boolean titleFits(String title, String query) {
		String bare = title.replaceAll("\\([^)]*\\)|\\[[^]]*\\]", " ");
		Set<String> asked = words(query);
		Set<String> named = words(bare);

		return !named.isEmpty() && asked.containsAll(named);
	}

	static Set<String> words(String value) {
		String folded = fold(value);
		return folded.isEmpty() ? Set.of() : new HashSet<>(Arrays.asList(folded.split(" ")));
	}

	/** Lower-case, accents off, punctuation to spaces: how two spellings of one name compare. */
	static String fold(String value) {
		String decomposed = Normalizer.normalize(value == null ? "" : value, Normalizer.Form.NFD).replaceAll("\\p{M}+", "");
		return decomposed
			.replace('đ', 'd')
			.replace('Đ', 'D')
			.toLowerCase(Locale.ROOT)
			.replaceAll("[^\\p{L}\\p{N}]+", " ")
			.strip();
	}

	/**
	 * A song release as players should read it: YouTube files these under an
	 * auto-generated "Artist - Topic" channel with the bare song name as the
	 * title, and links them on music.youtube.com.
	 */
	private static Track tidy(Track track) {
		String uploader = track.uploader().replaceFirst("\\s+-\\s+Topic$", "");
		String artist = track.artist().isBlank() ? uploader : track.artist();
		String title = track.title();

		if (!artist.isBlank() && !fold(title).contains(fold(artist))) {
			title = artist + " - " + title;
		}

		return new Track(
			track.key(),
			title,
			uploader,
			track.durationSeconds(),
			track.url().replace("://music.youtube.com/", "://www.youtube.com/"),
			track.live(),
			track.local(),
			track.artist(),
			track.song()
		);
	}
}
