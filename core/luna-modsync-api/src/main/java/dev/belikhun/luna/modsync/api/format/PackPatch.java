package dev.belikhun.luna.modsync.api.format;

import java.util.List;

/**
 * What one release changed against the one before it: the record an operator reads,
 * the update screen lists and the history keeps. Clients apply manifests, not
 * patches, so a patch is never needed to update.
 *
 * @param format        format version
 * @param pack          pack id
 * @param from          previous release, 0 for the first
 * @param to            this release
 * @param notes         what the author wrote about it
 * @param created       ISO-8601 instant
 * @param downloadBytes bytes a client at {@code from} downloads to reach {@code to}
 * @param ops           the changes
 */
public record PackPatch(int format, String pack, int from, int to, String notes, String created, long downloadBytes, List<PatchOp> ops) {
	/**
	 * Operations, never null.
	 *
	 * @return {@link #ops()} or an empty list
	 */
	public List<PatchOp> opList() {
		return ops == null
			? List.of()
			: ops;
	}
}
