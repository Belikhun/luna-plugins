package dev.belikhun.luna.modsync.api.format;

import java.util.List;

/**
 * One file a release ships.
 *
 * @param path     path under the game directory, forward slashes
 * @param sha512   lower-case hex of the content
 * @param size     content length in bytes
 * @param policy   {@code replace} or {@code seed}
 * @param urls     where to download it, tried in order
 * @param previous every other hash the pack has shipped at this path, oldest first;
 *                 a {@code seed} file holding one of them is updated, and a client
 *                 several versions behind still recognises its copy as the pack's
 */
public record ManifestFile(String path, String sha512, long size, String policy, List<String> urls, List<String> previous) {
	/**
	 * The policy as an enum.
	 *
	 * @return the parsed policy
	 */
	public FilePolicy filePolicy() {
		return FilePolicy.parse(policy);
	}

	/**
	 * Hashes the pack has shipped here before, never null.
	 *
	 * @return {@link #previous()} or an empty list
	 */
	public List<String> previousHashes() {
		return previous == null
			? List.of()
			: previous;
	}

	/**
	 * Download sources, never null.
	 *
	 * @return {@link #urls()} or an empty list
	 */
	public List<String> sources() {
		return urls == null
			? List.of()
			: urls;
	}
}
