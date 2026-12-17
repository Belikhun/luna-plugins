package dev.belikhun.luna.modsync.api.plan;

import dev.belikhun.luna.modsync.api.format.ManifestFile;

import java.util.List;
import java.util.Map;

/**
 * What it takes to bring a game directory to a release.
 *
 * @param version       the release planned for
 * @param place         files to download and put in place
 * @param delete        retired files to remove, each verified as the pack's own
 * @param options       options to set in {@code options.txt}
 * @param kept          seed files the player changed, left as they are
 * @param unchanged     how many managed files already match
 * @param downloadBytes total size of {@link #place()}
 */
public record UpdatePlan(
	int version,
	List<ManifestFile> place,
	List<String> delete,
	Map<String, String> options,
	List<String> kept,
	int unchanged,
	long downloadBytes
) {
	/**
	 * Whether anything on disk would change.
	 *
	 * @return true when the directory already matches the release
	 */
	public boolean isEmpty() {
		return place.isEmpty() && delete.isEmpty() && options.isEmpty();
	}

	/**
	 * Whether applying needs the game closed: true whenever a file changes, because
	 * every loaded jar is locked on Windows and configs are read at startup.
	 *
	 * @return true when files change
	 */
	public boolean needsRestart() {
		return !place.isEmpty() || !delete.isEmpty() || !options.isEmpty();
	}
}
