package dev.belikhun.luna.modsync.api.format;

import java.util.List;
import java.util.Map;

/**
 * The whole managed state of a pack at one version. A client reconciles its game
 * directory against this, which gives the same result from any starting point.
 *
 * @param format        format version, {@link ModsyncJson#FORMAT}
 * @param pack          pack id
 * @param version       release number, counting up from 1
 * @param loader        {@code neoforge}, {@code forge} or {@code fabric}
 * @param minecraft     game version the pack runs on
 * @param loaderVersion loader build the pack was made with
 * @param created       ISO-8601 instant
 * @param files         every file the pack owns
 * @param options       {@code options.txt} keys the pack enforces
 * @param retired       paths the pack shipped once and no longer does
 */
public record PackManifest(
	int format,
	String pack,
	int version,
	String loader,
	String minecraft,
	String loaderVersion,
	String created,
	List<ManifestFile> files,
	Map<String, String> options,
	List<RetiredPath> retired
) {
	/**
	 * Files, never null.
	 *
	 * @return {@link #files()} or an empty list
	 */
	public List<ManifestFile> fileList() {
		return files == null
			? List.of()
			: files;
	}

	/**
	 * Enforced options, never null.
	 *
	 * @return {@link #options()} or an empty map
	 */
	public Map<String, String> optionMap() {
		return options == null
			? Map.of()
			: options;
	}

	/**
	 * Retired paths, never null.
	 *
	 * @return {@link #retired()} or an empty list
	 */
	public List<RetiredPath> retiredList() {
		return retired == null
			? List.of()
			: retired;
	}

	/**
	 * Total size of every file.
	 *
	 * @return bytes
	 */
	public long totalBytes() {
		long total = 0;

		for (ManifestFile file : fileList()) {
			total += file.size();
		}

		return total;
	}
}
