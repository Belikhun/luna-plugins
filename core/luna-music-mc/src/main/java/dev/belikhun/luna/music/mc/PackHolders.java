package dev.belikhun.luna.music.mc;

import dev.belikhun.luna.core.api.messaging.PluginMessageBus;
import dev.belikhun.luna.core.api.messaging.PluginMessageChannel;
import dev.belikhun.luna.core.api.messaging.PluginMessageDispatchResult;
import dev.belikhun.luna.core.api.messaging.PluginMessageReader;
import net.minecraft.server.level.ServerPlayer;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.function.Consumer;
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
	private volatile Consumer<String> log = ignored -> {
	};

	PackHolders(String pack) {
		this.pack = normalize(pack);
	}

	/** Where a line goes each time a report changes what a player is shown. */
	void log(Consumer<String> sink) {
		log = sink;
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
		if (messagingBus == null) {
			log.accept("Không có plugin messaging bus: hiệu ứng lời bài hát tắt cho mọi người.");
			return;
		}

		if (bus != null) {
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
		log.accept("Đang nghe " + CHANNEL.value() + " để biết ai đã tải pack " + pack + ".");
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
			List<String> names = new ArrayList<>();

			for (int index = 0; index < count; index++) {
				String name = normalize(reader.readUtf());
				names.add(name);

				if (!pack.isEmpty() && name.equals(pack)) {
					loaded = true;
				}
			}

			if (loaded) {
				holders.add(player);
			} else {
				holders.remove(player);
			}

			log.accept("Báo cáo pack cho " + player + ": " + names + ", hiệu ứng lời bài hát " + (loaded ? "bật" : "tắt") + ".");
		} catch (RuntimeException exception) {
			log.accept("Không đọc được báo cáo pack từ proxy: " + exception);
		}
	}

	/**
	 * A pack id as luna-pack makes it (PackDefinition.slug): lowercase, accents
	 * dropped, every other run of characters one dash. The proxy reports ids
	 * already; the configured name goes through it so "Luna Lyrics FX" works too.
	 */
	private static String normalize(String name) {
		if (name == null) {
			return "";
		}

		String plain = Normalizer.normalize(name.replace('đ', 'd').replace('Đ', 'D'), Normalizer.Form.NFD)
			.replaceAll("\\p{M}+", "");

		return plain.toLowerCase(Locale.ROOT)
			.replaceAll("[^a-z0-9]+", "-")
			.replaceAll("^-+|-+$", "");
	}
}
