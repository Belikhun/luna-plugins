package dev.belikhun.luna.music.api.lyrics;

import java.util.List;

/**
 * A song's lyrics with a time on every line and every word.
 *
 * @param wordTimed whether the word times were measured (an enhanced LRC, an
 *                  aligner) rather than spread evenly across each line
 * @param source the service they came from, as its own name; blank when unknown
 * @param timing the song's tempo sections, in order; empty when nobody measured them
 * @param kiai the song's high points, in order; empty likewise
 * @param languages BCP 47 tags of the sung languages; empty when nobody said
 * @param credits who wrote or synced them, free text; blank when nobody said
 */
public record Lyrics(List<Line> lines, boolean wordTimed, String source, List<TimingPoint> timing, List<Kiai> kiai, List<String> languages, String credits) {
	public Lyrics(List<Line> lines, boolean wordTimed, String source, List<TimingPoint> timing, List<Kiai> kiai) {
		this(lines, wordTimed, source, timing, kiai, List.of(), "");
	}

	public Lyrics(List<Line> lines, boolean wordTimed, String source) {
		this(lines, wordTimed, source, List.of(), List.of());
	}

	public Lyrics(List<Line> lines, boolean wordTimed) {
		this(lines, wordTimed, "");
	}

	/** The same lyrics, credited. */
	public Lyrics from(String source) {
		return new Lyrics(lines, wordTimed, source, timing, kiai, languages, credits);
	}

	/**
	 * A tempo section, as osu's uninherited timing point: the beat grid starts
	 * at {@code timeMillis} and holds until the next point.
	 *
	 * @param meter beats in a bar
	 */
	public record TimingPoint(long timeMillis, double bpm, int meter) {
		public double beatMillis() {
			return 60_000.0 / bpm;
		}
	}

	/** A stretch of the song that is its high point (osu's kiai time). */
	public record Kiai(long startMillis, long endMillis) {
	}

	/** A moment on the beat grid. */
	public record Beat(long index, int inBar, double phase, TimingPoint point) {
		/** Whether this is the first beat of its bar. */
		public boolean downbeat() {
			return inBar == 0;
		}
	}

	/** Whether the tempo was measured, so effects can follow the grid instead of listening for beats. */
	public boolean hasTiming() {
		return !timing.isEmpty();
	}

	/**
	 * Where a moment falls on the grid: the last timing point at or before it,
	 * or the first one for anything earlier. Null without timing.
	 */
	public Beat beatAt(long millis) {
		if (timing.isEmpty()) {
			return null;
		}

		TimingPoint point = timing.get(0);

		for (TimingPoint candidate : timing) {
			if (candidate.timeMillis() > millis) {
				break;
			}

			point = candidate;
		}

		double beats = (millis - point.timeMillis()) / point.beatMillis();
		long whole = (long) Math.floor(beats);
		int inBar = (int) Math.floorMod(whole, (long) point.meter());
		// sections restart the count: fold the section into the index so it never repeats
		long index = whole + timing.indexOf(point) * 1_000_000L;
		return new Beat(index, inBar, beats - whole, point);
	}

	/** Whether a moment is inside a kiai range. */
	public boolean kiaiAt(long millis) {
		for (Kiai range : kiai) {
			if (millis >= range.startMillis() && millis < range.endMillis()) {
				return true;
			}
		}

		return false;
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
		timing = timing == null ? List.of() : List.copyOf(timing);
		kiai = kiai == null ? List.of() : List.copyOf(kiai);
		languages = languages == null ? List.of() : List.copyOf(languages);
		credits = credits == null ? "" : credits.strip();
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
