package dev.belikhun.luna.pack.config;

import java.nio.file.Path;
import java.text.Normalizer;
import java.util.List;
import java.util.Locale;

/**
 * One pack the proxy can send.
 *
 * @param id   what every lookup, session, command and backend uses: a slug,
 *             "luna-lyrics-fx". Set by the definition's {@code id:}, else the
 *             slug of its file's name.
 * @param name what people are shown: "Luna Lyrics FX". Free to change.
 */
public record PackDefinition(
	String id,
	String name,
	String filename,
	int priority,
	boolean required,
	boolean enabled,
	List<String> servers,
	Path sourceFile
) {
	/** A definition with no file of its own (a plugin's, a merged stack): its id is the slug of its name. */
	public PackDefinition(String name, String filename, int priority, boolean required, boolean enabled, List<String> servers, Path sourceFile) {
		this(slug(name), name, filename, priority, required, enabled, servers, sourceFile);
	}

	/**
	 * Lowercase, accents dropped, every run of anything else turned into one
	 * dash: "Giáng Sinh (1.20.1)" → "giang-sinh-1-20-1". Every pack argument a
	 * command takes goes through it, so an id, a file name or a display name
	 * finds the same pack; backends apply it to the names they are configured with.
	 */
	public static String slug(String text) {
		if (text == null) {
			return "";
		}

		String plain = Normalizer.normalize(text.replace('đ', 'd').replace('Đ', 'D'), Normalizer.Form.NFD)
			.replaceAll("\\p{M}+", "");

		return plain.toLowerCase(Locale.ROOT)
			.replaceAll("[^a-z0-9]+", "-")
			.replaceAll("^-+|-+$", "");
	}

	public boolean matchesServer(String serverName) {
		String normalized = serverName == null ? "" : serverName.trim().toLowerCase(Locale.ROOT);
		boolean included = false;
		for (String server : servers) {
			String normalizedRule = normalizeServerRule(server);
			if (normalizedRule == null) {
				continue;
			}

			boolean excluded = normalizedRule.startsWith("!");
			String rule = excluded ? normalizedRule.substring(1) : normalizedRule;
			if (!matchesRule(rule, normalized)) {
				continue;
			}

			if (excluded) {
				return false;
			}

			included = true;
		}
		return included;
	}

	public static String normalizeServerRule(String value) {
		if (value == null) {
			return null;
		}

		String normalized = value.trim().toLowerCase(Locale.ROOT);
		if (normalized.isBlank()) {
			return null;
		}

		boolean excluded = normalized.startsWith("!");
		String rule = excluded ? normalized.substring(1).trim() : normalized;
		if (rule.isBlank()) {
			return null;
		}
		if (rule.equals("all")) {
			rule = "*";
		}

		return excluded ? "!" + rule : rule;
	}

	private boolean matchesRule(String rule, String serverName) {
		return rule.equals("*") || rule.equals("all") || rule.equals(serverName);
	}
}
