package dev.belikhun.luna.music.api.source;

import dev.belikhun.luna.music.api.model.Track;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;

/**
 * Turns whatever a player typed into one track: a library file, a URL, or the
 * best match for anything else, which is how StreamBot's {@code play} reads
 * its argument too.
 *
 * With {@code search.prefer-songs} on, the best match for a song is its own
 * release on YouTube Music rather than its music video: words are looked up
 * there first, a Spotify track link is read for the song it names, and a
 * YouTube link to a music video is swapped for the release when one clearly
 * is the same song.
 */
public final class TrackResolver {
	/** How many search hits a play looks through for one that is not a music video. */
	private static final int PLAY_CANDIDATES = 5;

	/** A release may be this much longer than its video and still be the same song. */
	private static final long LONGER_SECONDS = 20;

	/** Words that make a video a different recording from the studio release. */
	private static final Set<String> VERSION_WORDS = Set.of(
		"live", "cover", "remix", "acoustic", "karaoke", "instrumental", "lofi", "nightcore",
		"slowed", "sped", "reverb", "mashup", "concert", "piano", "version", "ver", "demo", "beat"
	);

	private final YtDlp ytDlp;
	private final LocalLibrary library;
	private final SongFinder songs;
	private final boolean preferSongs;

	public TrackResolver(YtDlp ytDlp, LocalLibrary library, boolean preferSongs) {
		this.ytDlp = ytDlp;
		this.library = library;
		this.songs = new SongFinder(ytDlp);
		this.preferSongs = preferSongs;
	}

	public Track resolve(String input) throws SourceException, InterruptedException {
		String trimmed = input == null ? "" : input.strip();

		if (trimmed.isEmpty()) {
			throw new SourceException(SourceException.Kind.NOT_FOUND, "chưa nhập gì");
		}

		if (LocalLibrary.isLocal(trimmed)) {
			return library.describe(trimmed);
		}

		if (SpotifyLinks.isTrack(trimmed)) {
			SpotifyLinks.Song song = SpotifyLinks.read(trimmed)
				.orElseThrow(() -> new SourceException(SourceException.Kind.NOT_FOUND, "không đọc được liên kết Spotify"));
			return byWords(song.query(), true);
		}

		if (isUrl(trimmed)) {
			Track track = ytDlp.describe(trimmed);
			return preferSongs ? releaseOf(track) : track;
		}

		return byWords(trimmed, preferSongs);
	}

	private Track byWords(String query, boolean songFirst) throws SourceException, InterruptedException {
		if (songFirst) {
			Optional<Track> song = songs.find(query);

			if (song.isPresent()) {
				return song.get();
			}
		}

		List<Track> hits = ytDlp.search(query, PLAY_CANDIDATES);

		if (hits.isEmpty()) {
			throw new SourceException(SourceException.Kind.NOT_FOUND, "không tìm thấy \"" + query + "\"");
		}

		// a music video only when every hit is one
		return hits.stream()
			.filter(hit -> !SongFinder.musicVideo(hit.title()))
			.findFirst()
			.orElse(hits.get(0));
	}

	/**
	 * A YouTube music video's own release, when there clearly is one: a
	 * release whose whole name is in what the video is called, credited to
	 * somebody the video names, and not longer than the video (a release that
	 * is, is another version). A link to a live take, a cover or a remix is
	 * that on purpose and is never swapped for the studio recording. Anything
	 * else plays as it was linked.
	 */
	private Track releaseOf(Track video) throws InterruptedException {
		boolean release = video.uploader().endsWith("- Topic");

		if (!video.key().startsWith("youtube:") || video.live() || release) {
			return video;
		}

		boolean tagged = !video.artist().isBlank() && !video.song().isBlank();
		String named = tagged
			? video.artist() + " " + video.song()
			: video.title().replaceAll("\\([^)]*\\)|\\[[^]]*\\]", " ").replaceAll("\\|.*$", " ").strip();

		if (named.isBlank()) {
			return video;
		}

		Optional<Track> found = songs.find(named);

		if (found.isEmpty() || found.get().key().equals(video.key())) {
			return video;
		}

		Track song = found.get();
		Set<String> videoWords = SongFinder.words(video.title() + " " + video.uploader() + " " + video.artist());
		Set<String> songWords = SongFinder.words(song.title());
		Set<String> credited = SongFinder.words(song.artist() + " " + song.uploader());
		boolean sameArtist = credited.stream().anyMatch(videoWords::contains);
		boolean sameLength = song.durationSeconds() <= video.durationSeconds() + LONGER_SECONDS
			&& song.durationSeconds() * 2 >= video.durationSeconds();
		boolean otherVersion = VERSION_WORDS.stream().anyMatch(word -> videoWords.contains(word) && !songWords.contains(word));

		return sameArtist && sameLength && !otherVersion ? song : video;
	}

	/**
	 * Search results to pick from: the song's own release first when there is
	 * one, then the videos, music videos last.
	 */
	public List<Track> search(String query, int limit) throws SourceException, InterruptedException {
		List<Track> hits = new ArrayList<>(ytDlp.search(query, limit));
		hits.sort(java.util.Comparator.comparing(hit -> SongFinder.musicVideo(hit.title())));

		if (!preferSongs) {
			return hits;
		}

		Optional<Track> song = songs.find(query);

		if (song.isPresent()) {
			hits.removeIf(hit -> hit.key().equals(song.get().key()));
			hits.add(0, song.get());
		}

		return hits;
	}

	public static boolean isUrl(String input) {
		String lower = input.toLowerCase(Locale.ROOT);
		return lower.startsWith("http://") || lower.startsWith("https://");
	}
}
