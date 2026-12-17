package dev.belikhun.luna.modsync.api.format;

/**
 * One change between two releases.
 *
 * @param op     {@code add}, {@code replace}, {@code delete} or {@code option}
 * @param path   file path, for file operations
 * @param sha512 new content hash, for {@code add}/{@code replace}
 * @param size   new content length, for {@code add}/{@code replace}
 * @param policy policy of the new file
 * @param key    option key, for {@code option}
 * @param value  option value, or null when the pack stops enforcing the key
 */
public record PatchOp(String op, String path, String sha512, Long size, String policy, String key, String value) {
	public static final String ADD = "add";
	public static final String REPLACE = "replace";
	public static final String DELETE = "delete";
	public static final String OPTION = "option";

	/**
	 * A new file.
	 *
	 * @param file the manifest entry
	 * @return the operation
	 */
	public static PatchOp add(ManifestFile file) {
		return new PatchOp(ADD, file.path(), file.sha512(), file.size(), file.policy(), null, null);
	}

	/**
	 * Changed content at an existing path.
	 *
	 * @param file the new manifest entry
	 * @return the operation
	 */
	public static PatchOp replace(ManifestFile file) {
		return new PatchOp(REPLACE, file.path(), file.sha512(), file.size(), file.policy(), null, null);
	}

	/**
	 * A path the pack no longer ships.
	 *
	 * @param path the path
	 * @return the operation
	 */
	public static PatchOp delete(String path) {
		return new PatchOp(DELETE, path, null, null, null, null, null);
	}

	/**
	 * An enforced option set, changed or dropped.
	 *
	 * @param key   option key
	 * @param value new value, null when no longer enforced
	 * @return the operation
	 */
	public static PatchOp option(String key, String value) {
		return new PatchOp(OPTION, null, null, null, null, key, value);
	}
}
