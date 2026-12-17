package dev.belikhun.luna.modsync.api.client;

import java.util.List;

/**
 * What a server tells a joining client about its pack, during the handshake.
 *
 * @param pack      pack id
 * @param name      display name
 * @param version   the release the server requires
 * @param base      file host root
 * @param publicKey the pack's signing key, base64; pinned on first contact
 * @param page      the install page
 * @param hosts     addresses the pack is played on
 */
public record Hello(String pack, String name, int version, String base, String publicKey, String page, List<String> hosts) {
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
