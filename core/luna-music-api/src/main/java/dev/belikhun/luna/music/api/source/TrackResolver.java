package dev.belikhun.luna.music.api.source;

import dev.belikhun.luna.music.api.model.Track;

import java.util.List;
import java.util.Locale;

/**
 * Turns whatever a player typed into one track: a library file, a URL, or the
 * first search hit for anything else, which is how StreamBot's {@code play} reads
 * its argument too.
 */
public final class TrackResolver {
	private final YtDlp ytDlp;
	private final LocalLibrary library;

	public TrackResolver(YtDlp ytDlp, LocalLibrary library) {
		this.ytDlp = ytDlp;
		this.library = library;
	}

	public Track resolve(String input) throws SourceException, InterruptedException {
		String trimmed = input == null ? "" : input.strip();

		if (trimmed.isEmpty()) {
			throw new SourceException(SourceException.Kind.NOT_FOUND, "chưa nhập gì");
		}

		if (LocalLibrary.isLocal(trimmed)) {
			return library.describe(trimmed);
		}

		if (isUrl(trimmed)) {
			return ytDlp.describe(trimmed);
		}

		List<Track> hits = ytDlp.search(trimmed, 1);

		if (hits.isEmpty()) {
			throw new SourceException(SourceException.Kind.NOT_FOUND, "không tìm thấy \"" + trimmed + "\"");
		}

		return hits.get(0);
	}

	public List<Track> search(String query, int limit) throws SourceException, InterruptedException {
		return ytDlp.search(query, limit);
	}

	public static boolean isUrl(String input) {
		String lower = input.toLowerCase(Locale.ROOT);
		return lower.startsWith("http://") || lower.startsWith("https://");
	}
}
