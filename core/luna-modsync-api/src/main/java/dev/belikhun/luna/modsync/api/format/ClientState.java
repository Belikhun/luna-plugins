package dev.belikhun.luna.modsync.api.format;

import java.util.List;

/**
 * What a client knows about the pack its game directory belongs to, kept in
 * {@code .luna-modsync/state.json}. A game directory belongs to one pack.
 *
 * @param format    format version
 * @param pack      pack id
 * @param name      display name
 * @param version   release installed, 0 while the first install is pending
 * @param base      the file host the pack is served from, e.g. {@code https://dl.mc.belikhun.dev}
 * @param publicKey the pinned signing key, base64 X.509
 * @param hosts     server addresses that trigger an update check before joining
 * @param updated   ISO-8601 instant of the last change
 */
public record ClientState(int format, String pack, String name, int version, String base, String publicKey, List<String> hosts, String updated) {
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

	/**
	 * The same state at another version.
	 *
	 * @param newVersion the release now installed
	 * @param newHosts   the hosts the latest channel names
	 * @param now        ISO-8601 instant
	 * @return a copy
	 */
	public ClientState at(int newVersion, List<String> newHosts, String now) {
		return new ClientState(format, pack, name, newVersion, base, publicKey, newHosts, now);
	}
}
