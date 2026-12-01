package dev.belikhun.luna.music.mc;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;

/**
 * How far the client's default font moves the pen for each character, so the
 * server can size things to a word it is about to show (the highlight behind
 * the word being sung). The table is generated from the 1.20.1 client's own
 * font bitmaps by tools/font-widths/build.py; a character it does not know
 * (one only the client's unifont draws) is counted at {@link #FALLBACK}.
 */
final class FontWidths {
	/** Unifont's usual advance at the default font's scale. */
	static final int FALLBACK = 6;

	private static final String RESOURCE = "/lunamusic/default-font-widths.txt";
	private static final Map<Integer, Integer> ADVANCES = load();

	private FontWidths() {
	}

	/** The pen advance of one code point, in font pixels. */
	static int advance(int codePoint) {
		return ADVANCES.getOrDefault(codePoint, FALLBACK);
	}

	/** Every pen advance of a piece of text added up, in font pixels. */
	static int advance(String text) {
		return text.codePoints().map(FontWidths::advance).sum();
	}

	/** The pixels a piece of text covers when drawn: every advance, less the gap after the last glyph. */
	static int drawnWidth(String text) {
		int total = text.codePoints().map(FontWidths::advance).sum();
		return Math.max(0, total - 1);
	}

	private static Map<Integer, Integer> load() {
		Map<Integer, Integer> advances = new HashMap<>();

		try (InputStream stream = FontWidths.class.getResourceAsStream(RESOURCE)) {
			if (stream == null) {
				return advances;
			}

			BufferedReader reader = new BufferedReader(new InputStreamReader(stream, StandardCharsets.UTF_8));
			String line;

			while ((line = reader.readLine()) != null) {
				int tab = line.indexOf('\t');

				if (line.startsWith("#") || tab < 0) {
					continue;
				}

				int advance = Integer.parseInt(line.substring(0, tab));
				String characters = unescape(line.substring(tab + 1));
				characters.codePoints().forEach(codePoint -> advances.put(codePoint, advance));
			}
		} catch (IOException | NumberFormatException exception) {
			// a missing or broken table only makes highlights approximate
		}

		return advances;
	}

	private static String unescape(String text) {
		StringBuilder out = new StringBuilder(text.length());

		for (int index = 0; index < text.length(); index++) {
			char current = text.charAt(index);

			if (current != '\\' || index + 1 >= text.length()) {
				out.append(current);
				continue;
			}

			char next = text.charAt(++index);

			switch (next) {
				case 'n' -> out.append('\n');
				case 't' -> out.append('\t');
				default -> out.append(next);
			}
		}

		return out.toString();
	}
}
