package dev.belikhun.luna.music.mc;

import dev.belikhun.luna.music.api.model.Track;

import java.text.Normalizer;

/** How lengths read in chat, menus and the boss bar. */
public final class MusicFormat {
	private MusicFormat() {
	}

	/** 3:42, or 1:02:09 past an hour. */
	public static String clock(long seconds) {
		long safe = Math.max(0, seconds);
		long hours = safe / 3600;
		long minutes = (safe % 3600) / 60;
		long rest = safe % 60;

		if (hours > 0) {
			return hours + ":" + two(minutes) + ":" + two(rest);
		}

		return minutes + ":" + two(rest);
	}

	/** A track's length as shown: its clock, or a word for live and unknown. */
	public static String duration(Track track) {
		if (track.live()) {
			return "trực tiếp";
		}

		if (!track.hasDuration()) {
			return "?";
		}

		return clock(track.durationSeconds());
	}

	/** "15 phút", for limits and queue totals. */
	public static String words(long seconds) {
		if (seconds < 60) {
			return seconds + " giây";
		}

		long minutes = (seconds + 59) / 60;

		if (minutes < 60) {
			return minutes + " phút";
		}

		long hours = minutes / 60;
		long rest = minutes % 60;
		return rest == 0 ? hours + " giờ" : hours + " giờ " + rest + " phút";
	}

	/**
	 * A window of {@code width} characters onto {@code text}, scrolled
	 * {@code step} characters in, wrapping round through {@code gap}.
	 *
	 * Text that fits is returned whole and never moves. Each lap starts with
	 * {@code pauseSteps} steps at the beginning, so the start of a title can be
	 * read before it slides away. Counted in code points after NFC
	 * normalisation: a title written with combining diacritics would otherwise
	 * split a letter from its accent at the window's edge.
	 */
	public static String marquee(String text, int width, int step, int pauseSteps, String gap) {
		int[] chars = Normalizer.normalize(text, Normalizer.Form.NFC).codePoints().toArray();

		if (width <= 0 || chars.length <= width) {
			return Normalizer.normalize(text, Normalizer.Form.NFC);
		}

		int[] gapChars = gap.codePoints().toArray();
		int[] loop = new int[chars.length + gapChars.length];
		System.arraycopy(chars, 0, loop, 0, chars.length);
		System.arraycopy(gapChars, 0, loop, chars.length, gapChars.length);

		int cycle = loop.length + pauseSteps;
		int position = Math.floorMod(step, cycle);
		int offset = position < pauseSteps ? 0 : position - pauseSteps;
		StringBuilder window = new StringBuilder();

		for (int index = 0; index < width; index++) {
			window.appendCodePoint(loop[(offset + index) % loop.length]);
		}

		return window.toString();
	}

	private static String two(long value) {
		return value < 10 ? "0" + value : Long.toString(value);
	}
}
