package dev.belikhun.luna.music.api.lyrics;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Reads LRC, the "[mm:ss.xx] line" format every synced-lyrics source speaks.
 *
 * Also reads the enhanced form, where words carry their own {@code <mm:ss.xx>}
 * tags. Plain LRC has none, so its word times are estimated: the line's span is
 * shared out by word length, which for a language of one-syllable words (most
 * of what this server plays is Vietnamese) follows the singing closely on
 * ordinary lines and drifts only on held notes.
 */
public final class LrcParser {
	private static final Pattern LINE_TAG = Pattern.compile("\\[(\\d{1,3}):(\\d{1,2})(?:[.:](\\d{1,3}))?]");
	private static final Pattern WORD_TAG = Pattern.compile("<(\\d{1,3}):(\\d{1,2})(?:[.:](\\d{1,3}))?>");

	/** A line never counts as "being sung" for longer than this without measured word times. */
	private static final long MAX_LINE_MILLIS = 9000;

	/** Estimated singing pace when the next line is far away: per word, plus a little. */
	private static final long MILLIS_PER_WORD = 520;

	private LrcParser() {
	}

	private record Raw(long start, String body) {
	}

	/** @return null when the text holds no timed line at all */
	public static Lyrics parse(String lrc) {
		List<Raw> raws = new ArrayList<>();

		for (String source : lrc.split("\\R")) {
			Matcher matcher = LINE_TAG.matcher(source);
			List<Long> starts = new ArrayList<>();
			int bodyStart = 0;

			// one line of text can carry several tags: a chorus written once
			while (matcher.find() && matcher.start() == bodyStart) {
				starts.add(millis(matcher));
				bodyStart = matcher.end();
			}

			if (starts.isEmpty()) {
				continue;
			}

			String body = source.substring(bodyStart).strip();

			for (long start : starts) {
				raws.add(new Raw(start, body));
			}
		}

		if (raws.isEmpty()) {
			return null;
		}

		raws.sort(Comparator.comparingLong(Raw::start));

		List<Lyrics.Line> lines = new ArrayList<>();
		boolean wordTimed = false;

		for (int index = 0; index < raws.size(); index++) {
			Raw raw = raws.get(index);
			long nextStart = index + 1 < raws.size() ? raws.get(index + 1).start() : raw.start() + MAX_LINE_MILLIS;

			// an empty line is how LRC marks "the previous line is over"
			if (WORD_TAG.matcher(raw.body()).replaceAll("").isBlank()) {
				continue;
			}

			List<Lyrics.Word> measured = measuredWords(raw, nextStart);

			if (measured != null) {
				wordTimed = true;
				long end = measured.get(measured.size() - 1).endMillis();
				lines.add(new Lyrics.Line(raw.start(), end, join(measured), measured));
				continue;
			}

			String[] words = raw.body().split("\\s+");
			long span = Math.min(nextStart - raw.start(), Math.min(MAX_LINE_MILLIS, words.length * MILLIS_PER_WORD + 600));
			long end = raw.start() + Math.max(400, span);
			lines.add(new Lyrics.Line(raw.start(), end, raw.body(), spread(words, raw.start(), end)));
		}

		return lines.isEmpty() ? null : new Lyrics(lines, wordTimed);
	}

	/** Words with their own tags, or null when the line has none. */
	private static List<Lyrics.Word> measuredWords(Raw raw, long nextStart) {
		Matcher matcher = WORD_TAG.matcher(raw.body());
		List<Long> times = new ArrayList<>();
		List<String> texts = new ArrayList<>();
		int cursor = 0;
		long current = raw.start();
		boolean any = false;

		while (matcher.find()) {
			any = true;
			String before = raw.body().substring(cursor, matcher.start()).strip();

			if (!before.isEmpty()) {
				times.add(current);
				texts.add(before);
			}

			current = millis(matcher);
			cursor = matcher.end();
		}

		if (!any) {
			return null;
		}

		String rest = raw.body().substring(cursor).strip();
		long lineEnd = Math.min(nextStart, current + MAX_LINE_MILLIS);

		if (!rest.isEmpty()) {
			times.add(current);
			texts.add(rest);
		} else {
			// a trailing tag is the end time of the last word
			lineEnd = current;
		}

		if (texts.isEmpty()) {
			return null;
		}

		List<Lyrics.Word> words = new ArrayList<>();

		for (int index = 0; index < texts.size(); index++) {
			long end = index + 1 < times.size() ? times.get(index + 1) : Math.max(times.get(index) + 150, lineEnd);
			words.add(new Lyrics.Word(times.get(index), end, texts.get(index)));
		}

		return words;
	}

	private static List<Lyrics.Word> spread(String[] texts, long start, long end) {
		int total = 0;

		for (String text : texts) {
			total += weight(text);
		}

		List<Lyrics.Word> words = new ArrayList<>();
		long cursor = start;
		int seen = 0;

		for (String text : texts) {
			seen += weight(text);
			long wordEnd = start + (end - start) * seen / Math.max(1, total);
			words.add(new Lyrics.Word(cursor, wordEnd, text));
			cursor = wordEnd;
		}

		return words;
	}

	/** Longer words take longer to sing, but never proportionally: a floor keeps short ones visible. */
	private static int weight(String word) {
		return 2 + Math.min(6, word.codePointCount(0, word.length()));
	}

	private static String join(List<Lyrics.Word> words) {
		StringBuilder text = new StringBuilder();

		for (Lyrics.Word word : words) {
			if (text.length() > 0) {
				text.append(' ');
			}

			text.append(word.text());
		}

		return text.toString();
	}

	private static long millis(Matcher matcher) {
		long minutes = Long.parseLong(matcher.group(1));
		long seconds = Long.parseLong(matcher.group(2));
		String fraction = matcher.group(3);
		long millis = 0;

		if (fraction != null) {
			// "5" is 500 ms, "50" is 500 ms, "500" is 500 ms
			millis = Long.parseLong((fraction + "00").substring(0, 3));
		}

		return minutes * 60_000 + seconds * 1000 + millis;
	}
}
