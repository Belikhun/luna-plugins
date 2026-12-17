package dev.belikhun.luna.modsync.api.format;

import java.util.List;

/**
 * The small document a client polls to learn whether its pack has a newer release.
 *
 * @param format        format version
 * @param pack          pack id
 * @param name          display name
 * @param loader        loader id
 * @param minecraft     game version
 * @param loaderVersion loader build
 * @param latest        newest release number, the one servers require
 * @param hosts         server addresses the pack is played on, lower case
 * @param keyId         fingerprint of the signing key
 * @param page          the page that explains how to install the pack
 * @param published     ISO-8601 instant of the latest release
 * @param upstream      the published pack players start from, or null
 * @param upstreamUrl   where it is published, or null
 */
public record PackChannel(
	int format,
	String pack,
	String name,
	String loader,
	String minecraft,
	String loaderVersion,
	int latest,
	List<String> hosts,
	String keyId,
	String page,
	String published,
	String upstream,
	String upstreamUrl
) {
	/**
	 * Hosts, never null.
	 *
	 * @return {@link #hosts()} or an empty list
	 */
	public List<String> hostList() {
		return hosts == null
			? List.of()
			: hosts;
	}
}
