package dev.belikhun.luna.music.api.lyrics;

import dev.belikhun.luna.core.api.config.LunaYamlConfig;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Reads LRCLIB's Lyricsfile: YAML with a start time on every line and, when
 * somebody measured them, on every word. This is where real word timing comes
 * from; plain LRC only has lines.
 *
 * <pre>
 * lines:
 * - text: Đường về nhà là vào tim ta
 *   start_ms: 1460
 *   end_ms: 3879
 *   words:
 *   - text: 'Đường '
 *     start_ms: 1460
 * </pre>
 *
 * A word ends where the next begins; the last one ends with its line.
 */
public final class LyricsfileParser {
	private LyricsfileParser() {
	}

	/** @return null when the document holds no timed line */
	public static Lyrics parse(String yaml) {
		Map<String, Object> root;

		try {
			root = LunaYamlConfig.loadMap(new ByteArrayInputStream(yaml.getBytes(StandardCharsets.UTF_8)));
		} catch (RuntimeException exception) {
			return null;
		}

		if (!(root.get("lines") instanceof List<?> rawLines)) {
			return null;
		}

		List<Lyrics.Line> lines = new ArrayList<>();
		boolean wordTimed = false;

		for (Object rawLine : rawLines) {
			if (!(rawLine instanceof Map<?, ?> line)) {
				continue;
			}

			String text = string(line.get("text"));
			long start = number(line.get("start_ms"), -1);

			if (text.isBlank() || start < 0) {
				continue;
			}

			long end = number(line.get("end_ms"), start + 4000);
			List<Lyrics.Word> words = words(line.get("words"), end);

			if (words.isEmpty()) {
				// a line somebody timed only as a whole: fall back to LRC's even spread
				Lyrics spread = LrcParser.parse(tag(start) + text + "\n" + tag(end));

				if (spread != null) {
					lines.addAll(spread.lines());
				}

				continue;
			}

			wordTimed = true;
			lines.add(new Lyrics.Line(start, Math.max(end, words.get(words.size() - 1).endMillis()), text, words));
		}

		return lines.isEmpty() ? null : new Lyrics(lines, wordTimed);
	}

	private static List<Lyrics.Word> words(Object raw, long lineEnd) {
		List<Lyrics.Word> words = new ArrayList<>();

		if (!(raw instanceof List<?> rawWords)) {
			return words;
		}

		List<String> texts = new ArrayList<>();
		List<Long> starts = new ArrayList<>();

		for (Object rawWord : rawWords) {
			if (!(rawWord instanceof Map<?, ?> word)) {
				continue;
			}

			String text = string(word.get("text")).strip();
			long start = number(word.get("start_ms"), -1);

			if (!text.isEmpty() && start >= 0) {
				texts.add(text);
				starts.add(start);
			}
		}

		for (int index = 0; index < texts.size(); index++) {
			long end = index + 1 < starts.size() ? starts.get(index + 1) : Math.max(starts.get(index) + 150, lineEnd);
			words.add(new Lyrics.Word(starts.get(index), end, texts.get(index)));
		}

		return words;
	}

	private static String tag(long millis) {
		return String.format("[%02d:%02d.%03d]", millis / 60_000, (millis / 1000) % 60, millis % 1000);
	}

	private static String string(Object value) {
		return value == null ? "" : String.valueOf(value);
	}

	private static long number(Object value, long fallback) {
		return value instanceof Number number ? number.longValue() : fallback;
	}
}
