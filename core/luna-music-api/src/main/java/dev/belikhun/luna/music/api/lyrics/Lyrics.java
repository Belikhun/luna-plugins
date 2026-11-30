package dev.belikhun.luna.music.api.lyrics;

import java.util.List;

/**
 * A song's lyrics with a time on every line and every word.
 *
 * @param wordTimed whether the word times were measured (an enhanced LRC, an
 *                  aligner) rather than spread evenly across each line
 * @param source the service they came from, as its own name; blank when unknown
 */
public record Lyrics(List<Line> lines, boolean wordTimed, String source) {
	public Lyrics(List<Line> lines, boolean wordTimed) {
		this(lines, wordTimed, "");
	}

	/** The same lyrics, credited. */
	public Lyrics from(String source) {
		return new Lyrics(lines, wordTimed, source);
	}

	/**
	 * @param endMillis when the line stops being the one sung: the next line's
	 *                  start, or sooner when a long instrumental gap follows
	 */
	public record Line(long startMillis, long endMillis, String text, List<Word> words) {
		public Line {
			text = HtmlEntities.decode(text);
		}
	}

	public record Word(long startMillis, long endMillis, String text) {
		public Word {
			text = HtmlEntities.decode(text);
		}
	}

	public Lyrics {
		lines = List.copyOf(lines);
		source = source == null ? "" : source.strip();
	}

	/** Index of the first line starting at or after a moment; {@code lines.size()} past the end. */
	public int firstLineFrom(long millis) {
		for (int index = 0; index < lines.size(); index++) {
			if (lines.get(index).startMillis() >= millis) {
				return index;
			}
		}

		return lines.size();
	}
}
