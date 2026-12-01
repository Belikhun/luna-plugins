package dev.belikhun.luna.pack.config;

import java.nio.file.Path;
import java.text.Normalizer;
import java.util.List;
import java.util.Locale;

public record PackDefinition(
	String name,
	String filename,
	int priority,
	boolean required,
	boolean enabled,
	List<String> servers,
	Path sourceFile
) {
	public String normalizedName() {
		return name.toLowerCase(Locale.ROOT);
	}

	/** The pack's id as backends know it: a slug of its name, "Luna Lyrics FX" → "luna-lyrics-fx". */
	public String id() {
		return slug(name);
	}

	/**
	 * Lowercase, accents dropped, every run of anything else turned into one
	 * dash: "Giáng Sinh (1.20.1)" → "giang-sinh-1-20-1". Backends apply the same
	 * rule to the names they are configured with, so either spelling matches.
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
