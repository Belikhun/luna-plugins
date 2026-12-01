package dev.belikhun.luna.pack.messaging;

import dev.belikhun.luna.core.api.messaging.PluginMessageChannel;

/**
 * Which packs a player has finished loading, sent to the backend they are on.
 *
 * Payload: the player's UUID (utf), then a count (int) and that many pack ids
 * (utf): `PackDefinition.slug` of each pack's name, "luna-lyrics-fx". A pack still downloading is not in the list, and neither is
 * one the client declined or failed to load, so a backend can turn on features
 * that need a pack for exactly the players who have it.
 */
public final class PackLoadedChannel {
	public static final PluginMessageChannel CHANNEL = PluginMessageChannel.of("luna:pack_loaded");

	private PackLoadedChannel() {
	}
}
