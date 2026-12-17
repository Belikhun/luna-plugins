package dev.belikhun.luna.modsync.api.format;

/**
 * How a client treats one file the pack ships.
 */
public enum FilePolicy {
	/** Kept exactly as shipped: a different file at the path is replaced. */
	REPLACE,

	/**
	 * Written when missing, or when the file on disk is a version the pack shipped
	 * earlier. A file the player edited is left alone, which is what keybinds and
	 * client-side configs need.
	 */
	SEED;

	/**
	 * Reads a policy from its manifest spelling.
	 *
	 * @param value {@code replace} or {@code seed}, any case
	 * @return the policy, {@link #REPLACE} when the value is null
	 * @throws FormatException when the value names no policy
	 */
	public static FilePolicy parse(String value) {
		if (value == null) {
			return REPLACE;
		}

		for (FilePolicy policy : values()) {
			if (policy.name().equalsIgnoreCase(value)) {
				return policy;
			}
		}

		throw new FormatException("unknown file policy: " + value);
	}

	/**
	 * The spelling used in manifests and pack definitions.
	 *
	 * @return the lower-case name
	 */
	public String id() {
		return name().toLowerCase(java.util.Locale.ROOT);
	}
}
