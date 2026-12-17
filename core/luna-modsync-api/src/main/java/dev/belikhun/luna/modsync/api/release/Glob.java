package dev.belikhun.luna.modsync.api.release;

import java.util.regex.Pattern;

/**
 * A path pattern as pack rules write them: {@code *} matches within one segment,
 * {@code **} across any number of segments (including none), {@code ?} one
 * character. Matching is case-sensitive, like the paths themselves.
 */
public final class Glob {
	private final String source;
	private final Pattern pattern;

	private Glob(String source, Pattern pattern) {
		this.source = source;
		this.pattern = pattern;
	}

	/**
	 * Compiles a pattern.
	 *
	 * @param glob the pattern
	 * @return the compiled glob
	 */
	public static Glob of(String glob) {
		StringBuilder regex = new StringBuilder();
		int i = 0;

		while (i < glob.length()) {
			char c = glob.charAt(i);

			if (c == '*') {
				boolean doubleStar = i + 1 < glob.length() && glob.charAt(i + 1) == '*';

				if (doubleStar) {
					boolean slashAfter = i + 2 < glob.length() && glob.charAt(i + 2) == '/';

					// "**/" may match nothing at all, so config/**/a.toml covers config/a.toml
					regex.append(slashAfter ? "(?:.*/)?" : ".*");
					i += slashAfter ? 3 : 2;

					continue;
				}

				regex.append("[^/]*");
			} else if (c == '?') {
				regex.append("[^/]");
			} else {
				regex.append(Pattern.quote(String.valueOf(c)));
			}

			i++;
		}

		return new Glob(glob, Pattern.compile(regex.toString()));
	}

	/**
	 * @param path a pack path
	 * @return true when the whole path matches
	 */
	public boolean matches(String path) {
		return pattern.matcher(path).matches();
	}

	@Override
	public String toString() {
		return source;
	}
}
