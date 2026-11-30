package dev.belikhun.luna.music.api.lyrics;

import java.util.Map;

/**
 * Decodes the HTML character references some lyrics databases store verbatim
 * ({@code &quot;}, {@code &#x27;}, {@code &#39;}). SimpMusic's records come
 * from scraped pages and keep them, sometimes escaped twice
 * ({@code &amp;quot;}), so decoding repeats until the text stops changing.
 */
final class HtmlEntities {
	private static final int MAX_PASSES = 3;

	private static final Map<String, String> NAMED = Map.ofEntries(
		Map.entry("amp", "&"),
		Map.entry("quot", "\""),
		Map.entry("apos", "'"),
		Map.entry("lt", "<"),
		Map.entry("gt", ">"),
		Map.entry("nbsp", " "),
		Map.entry("hellip", "…"),
		Map.entry("ndash", "–"),
		Map.entry("mdash", "—"),
		Map.entry("lsquo", "‘"),
		Map.entry("rsquo", "’"),
		Map.entry("ldquo", "“"),
		Map.entry("rdquo", "”")
	);

	private HtmlEntities() {
	}

	static String decode(String text) {
		if (text == null || text.indexOf('&') < 0) {
			return text;
		}

		String current = text;

		for (int pass = 0; pass < MAX_PASSES; pass++) {
			String next = decodeOnce(current);

			if (next.equals(current)) {
				break;
			}

			current = next;
		}

		return current;
	}

	private static String decodeOnce(String text) {
		StringBuilder out = new StringBuilder(text.length());
		int index = 0;

		while (index < text.length()) {
			char c = text.charAt(index);
			int semicolon = c == '&'
				? text.indexOf(';', index + 1)
				: -1;

			// a reference is short; a lone '&' far from any ';' is just text
			if (semicolon < 0 || semicolon - index > 10) {
				out.append(c);
				index++;
				continue;
			}

			String replacement = resolve(text.substring(index + 1, semicolon));

			if (replacement == null) {
				out.append(c);
				index++;
				continue;
			}

			out.append(replacement);
			index = semicolon + 1;
		}

		return out.toString();
	}

	private static String resolve(String name) {
		if (name.startsWith("#")) {
			try {
				boolean hex = name.length() > 1 && (name.charAt(1) == 'x' || name.charAt(1) == 'X');
				int codePoint = hex
					? Integer.parseInt(name.substring(2), 16)
					: Integer.parseInt(name.substring(1));

				if (!Character.isValidCodePoint(codePoint)) {
					return null;
				}

				return new String(Character.toChars(codePoint));
			} catch (NumberFormatException ignored) {
				return null;
			}
		}

		return NAMED.get(name.toLowerCase(java.util.Locale.ROOT));
	}
}
