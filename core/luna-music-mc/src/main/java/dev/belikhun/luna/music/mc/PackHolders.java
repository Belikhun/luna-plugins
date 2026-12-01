package dev.belikhun.luna.music.mc;

import dev.belikhun.luna.core.api.messaging.PluginMessageBus;
import dev.belikhun.luna.core.api.messaging.PluginMessageChannel;
import dev.belikhun.luna.core.api.messaging.PluginMessageDispatchResult;
import dev.belikhun.luna.core.api.messaging.PluginMessageReader;
import net.minecraft.server.level.ServerPlayer;

import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Who has the lyrics effects pack loaded, as luna-pack on the proxy reports it
 * over {@code luna:pack_loaded}. The effects draw with marker colours and glyphs
 * that only the pack's shaders and font make sense of, so a player is shown
 * them only once the proxy says the pack finished loading for them; everyone
 * else, and everyone while there is no proxy to ask, keeps the plain lyrics.
 */
final class PackHolders {
	static final PluginMessageChannel CHANNEL = PluginMessageChannel.of("luna:pack_loaded");

	private final Set<UUID> holders = ConcurrentHashMap.newKeySet();
	private volatile String pack;
	private PluginMessageBus<ServerPlayer, ServerPlayer> bus;

	PackHolders(String pack) {
		this.pack = normalize(pack);
	}

	/** The pack's name as luna-pack lists it; blank turns the effects off for everybody. */
	void pack(String name) {
		String next = normalize(name);

		if (!next.equals(pack)) {
			holders.clear();
		}

		pack = next;
	}

	void attach(PluginMessageBus<ServerPlayer, ServerPlayer> messagingBus) {
		if (messagingBus == null || bus != null) {
			return;
		}

		bus = messagingBus;
		bus.registerIncoming(CHANNEL, context -> {
			if (context.payload() == null) {
				return PluginMessageDispatchResult.HANDLED;
			}

			update(context.payload());
			return PluginMessageDispatchResult.HANDLED;
		});
	}

	void detach() {
		if (bus != null) {
			bus.unregisterIncoming(CHANNEL);
			bus = null;
		}

		holders.clear();
	}

	boolean has(UUID player) {
		return holders.contains(player);
	}

	void forget(UUID player) {
		holders.remove(player);
	}

	private void update(byte[] payload) {
		try {
			PluginMessageReader reader = PluginMessageReader.of(payload);
			UUID player = reader.readUuid();
			int count = reader.readInt();
			boolean loaded = false;

			for (int index = 0; index < count; index++) {
				String name = normalize(reader.readUtf());

				if (!pack.isEmpty() && name.equals(pack)) {
					loaded = true;
				}
			}

			if (loaded) {
				holders.add(player);
			} else {
				holders.remove(player);
			}
		} catch (RuntimeException exception) {
			// a frame from a newer proxy build: leave what we knew
		}
	}

	private static String normalize(String name) {
		return name == null ? "" : name.strip().toLowerCase(Locale.ROOT);
	}
}
