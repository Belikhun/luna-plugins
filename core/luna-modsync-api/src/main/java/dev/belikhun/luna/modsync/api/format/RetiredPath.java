package dev.belikhun.luna.modsync.api.format;

import java.util.List;

/**
 * A path the pack used to ship and no longer does. A client deletes the file there
 * only when its content is one of these hashes, so a mod the player put at the same
 * path is never taken away.
 *
 * @param path   path under the game directory
 * @param sha512 every hash the pack ever shipped there
 */
public record RetiredPath(String path, List<String> sha512) {
	/**
	 * The hashes, never null.
	 *
	 * @return {@link #sha512()} or an empty list
	 */
	public List<String> hashes() {
		return sha512 == null
			? List.of()
			: sha512;
	}
}
