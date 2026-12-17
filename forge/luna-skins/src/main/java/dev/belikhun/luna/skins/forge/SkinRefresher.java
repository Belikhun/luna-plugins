package dev.belikhun.luna.skins.forge;

import com.mojang.authlib.properties.Property;
import com.mojang.authlib.properties.PropertyMap;
import dev.belikhun.luna.core.api.logging.LunaLogger;
import it.unimi.dsi.fastutil.ints.Int2ObjectMap;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.game.ClientboundPlayerInfoRemovePacket;
import net.minecraft.network.protocol.game.ClientboundPlayerInfoUpdatePacket;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ChunkMap;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.ServerPlayerConnection;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * Puts a new skin on a player who is already online, for everyone else.
 *
 * The sequence is the one SkinsRestorer runs on Paper, minus the self-respawn:
 * swap the textures property, rebuild the player's tab entry on every client
 * (that entry is where a client reads skins from), then make every client that
 * already has the player's entity spawned drop it and spawn it again so the
 * entity picks up the new entry.
 *
 * The player's own client keeps the entry it cached for itself; only a respawn
 * would replace it, and a respawn on a heavily modded server is not worth the
 * risk. They are told instead that their own view updates after a reconnect.
 */
final class SkinRefresher {
	private static final String TEXTURES = "textures";

	/** Tell the player that others see the new skin and they will after reconnecting. */
	static final boolean NOTIFY_SELF = true;

	// mojmap names first (dev), then SRG (a production 1.20.1 forge server)
	private static final String[] ENTITY_MAP = { "entityMap", "f_140150_" };
	private static final String[] SEEN_BY = { "seenBy", "f_140475_" };
	private static final String[] REMOVE_PLAYER = { "removePlayer", "m_140485_" };
	private static final String[] UPDATE_PLAYER = { "updatePlayer", "m_140497_" };

	private final MinecraftServer server;
	private final LunaLogger logger;

	private Field entityMapField;
	private Field seenByField;
	private Method removePlayerMethod;
	private Method updatePlayerMethod;
	private boolean trackerUnavailable;

	SkinRefresher(MinecraftServer server, LunaLogger logger) {
		this.server = server;
		this.logger = logger;
	}

	/** Must run on the server thread. */
	void refresh(UUID uuid, String value, String signature) {
		ServerPlayer player = server.getPlayerList().getPlayer(uuid);

		if (player == null || player.hasDisconnected()) {
			return;
		}

		PropertyMap properties = player.getGameProfile().getProperties();
		properties.removeAll(TEXTURES);
		properties.put(TEXTURES, new Property(TEXTURES, value, signature == null || signature.isEmpty() ? null : signature));

		// 1. rebuild the tab entry everywhere; the add must reach a client before
		// the entity respawn below, which looks the skin up in that entry
		server.getPlayerList().broadcastAll(new ClientboundPlayerInfoRemovePacket(List.of(uuid)));
		server.getPlayerList().broadcastAll(ClientboundPlayerInfoUpdatePacket.createPlayerInitializing(List.of(player)));

		// 2. respawn the entity for whoever has it spawned
		int viewers = respawnForTrackers(player);

		// 3. no self-respawn: just say why their own view has not changed
		if (NOTIFY_SELF) {
			player.sendSystemMessage(Component.literal(
				"Skin mới của bạn đã được cập nhật cho người chơi khác. Bạn sẽ thấy skin mới của mình sau khi kết nối lại."
			).withStyle(ChatFormatting.GRAY));
		}

		logger.info("Đã làm mới skin của " + player.getGameProfile().getName() + " cho " + viewers + " người chơi");
	}

	private int respawnForTrackers(ServerPlayer player) {
		if (!resolveTracker()) {
			return 0;
		}

		try {
			ChunkMap chunkMap = player.serverLevel().getChunkSource().chunkMap;
			Int2ObjectMap<?> entityMap = (Int2ObjectMap<?>) entityMapField.get(chunkMap);
			Object tracked = entityMap.get(player.getId());

			if (tracked == null) {
				return 0;
			}

			Set<?> seenBy = (Set<?>) seenByField.get(tracked);
			int viewers = 0;

			for (ServerPlayer viewer : server.getPlayerList().getPlayers()) {
				if (viewer == player) {
					continue;
				}

				ServerPlayerConnection connection = viewer.connection;

				if (connection == null || !seenBy.contains(connection)) {
					continue;
				}

				// removePlayer sends the remove packet and fires StopTracking;
				// updatePlayer re-pairs (spawn packet, metadata, equipment, and
				// forge's StartTracking so mods resync their own state)
				removePlayerMethod.invoke(tracked, viewer);
				updatePlayerMethod.invoke(tracked, viewer);
				viewers++;
			}

			return viewers;
		} catch (ReflectiveOperationException | RuntimeException failure) {
			logger.warn("Không thể gửi lại thực thể của " + player.getGameProfile().getName() + ": " + failure);
			return 0;
		}
	}

	/** Resolve the tracker members once; a miss disables the respawn step rather than retrying. */
	private boolean resolveTracker() {
		if (trackerUnavailable) {
			return false;
		}

		if (entityMapField != null) {
			return true;
		}

		try {
			Class<?> trackedEntity = Class.forName("net.minecraft.server.level.ChunkMap$TrackedEntity", false, ChunkMap.class.getClassLoader());

			entityMapField = field(ChunkMap.class, ENTITY_MAP);
			seenByField = field(trackedEntity, SEEN_BY);
			removePlayerMethod = method(trackedEntity, REMOVE_PLAYER);
			updatePlayerMethod = method(trackedEntity, UPDATE_PLAYER);

			return true;
		} catch (ReflectiveOperationException | RuntimeException failure) {
			trackerUnavailable = true;
			entityMapField = null;
			logger.warn("Không tìm thấy entity tracker của ChunkMap (" + failure.getMessage()
				+ "); chỉ làm mới danh sách tab, người chơi khác cần tải lại vùng để thấy skin mới.");

			return false;
		}
	}

	private static Field field(Class<?> owner, String... names) throws NoSuchFieldException {
		for (String name : names) {
			try {
				Field field = owner.getDeclaredField(name);
				field.setAccessible(true);

				return field;
			} catch (NoSuchFieldException ignored) {
				// try the next spelling
			}
		}

		throw new NoSuchFieldException(owner.getName() + "." + names[0]);
	}

	private static Method method(Class<?> owner, String... names) throws NoSuchMethodException {
		for (String name : names) {
			try {
				Method method = owner.getDeclaredMethod(name, ServerPlayer.class);
				method.setAccessible(true);

				return method;
			} catch (NoSuchMethodException ignored) {
				// try the next spelling
			}
		}

		throw new NoSuchMethodException(owner.getName() + "." + names[0] + "(ServerPlayer)");
	}
}
