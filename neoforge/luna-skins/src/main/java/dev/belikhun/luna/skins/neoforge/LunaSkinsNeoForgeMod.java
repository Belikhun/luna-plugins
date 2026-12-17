package dev.belikhun.luna.skins.neoforge;

import dev.belikhun.luna.core.api.logging.LunaLogger;
import dev.belikhun.luna.core.api.messaging.PluginMessageBus;
import dev.belikhun.luna.core.api.messaging.PluginMessageChannel;
import dev.belikhun.luna.core.api.messaging.PluginMessageContext;
import dev.belikhun.luna.core.api.messaging.PluginMessageDispatchResult;
import dev.belikhun.luna.core.api.messaging.PluginMessageReader;
import dev.belikhun.luna.core.mc.LunaCore;
import dev.belikhun.luna.core.mc.logging.LunaLoggers;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.Mod;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.server.ServerStartedEvent;
import net.neoforged.neoforge.event.server.ServerStoppingEvent;

import java.util.UUID;

/**
 * Live skin refresh for a neoforge backend behind the proxy.
 *
 * SkinsRestorer cannot run on neoforge, so when a player's skin changes the proxy
 * updates its own profile and nothing on this server notices. LunaCore on the
 * proxy forwards the new textures on {@link #CHANNEL}; this mod applies them
 * and re-sends the player to everyone else. Server side only.
 */
@Mod(LunaSkinsNeoForgeMod.MOD_ID)
public final class LunaSkinsNeoForgeMod {
	public static final String MOD_ID = "lunaskins";

	/** Must match VelocitySkinRefreshBridge.CHANNEL on the proxy. */
	static final PluginMessageChannel CHANNEL = PluginMessageChannel.of("luna:skin_refresh");

	private final LunaLogger logger;
	private PluginMessageBus<ServerPlayer, ServerPlayer> bus;
	private SkinRefresher refresher;
	private MinecraftServer server;

	public LunaSkinsNeoForgeMod() {
		this.logger = LunaLoggers.create("LunaSkins", true).scope("LunaSkins");

		// server only: neoforge no longer compares mod lists with the client, and
		// this mod registers no payload of its own, so vanilla clients still join
		NeoForge.EVENT_BUS.register(this);
	}

	// LOWEST: the messaging bus is registered at LOW, see LunaCoreMessagingMod
	@SubscribeEvent(priority = EventPriority.LOWEST)
	@SuppressWarnings("unchecked")
	public void onServerStarted(ServerStartedEvent event) {
		if (!LunaCore.isReady()) {
			logger.error("LunaCore chưa sẵn sàng. LunaSkins sẽ không khởi động.");
			return;
		}

		bus = (PluginMessageBus<ServerPlayer, ServerPlayer>) LunaCore.services().dependencyManager()
			.resolveOptional(PluginMessageBus.class)
			.orElse(null);

		if (bus == null) {
			logger.error("Thiếu PluginMessageBus (luna-core-messaging). LunaSkins sẽ không nhận được skin mới từ proxy.");
			return;
		}

		server = event.getServer();
		refresher = new SkinRefresher(server, logger);
		bus.registerIncomingPluginChannel(this, CHANNEL, this::onSkinMessage);
		logger.success("LunaSkins đã sẵn sàng nhận skin mới từ proxy.");
	}

	private PluginMessageDispatchResult onSkinMessage(PluginMessageContext<ServerPlayer> context) {
		UUID uuid;
		String value;
		String signature;

		try {
			PluginMessageReader reader = PluginMessageReader.of(context.payload());
			uuid = reader.readUuid();
			value = reader.readUtf();
			signature = reader.readUtf();
		} catch (RuntimeException malformed) {
			logger.warn("Bỏ qua gói skin không hợp lệ: " + malformed.getMessage());
			return PluginMessageDispatchResult.HANDLED;
		}

		MinecraftServer target = server;
		SkinRefresher current = refresher;

		if (target == null || current == null || value == null || value.isBlank()) {
			return PluginMessageDispatchResult.HANDLED;
		}

		// the payload fallback delivers on a netty thread; the world is touched on the server's
		target.execute(() -> {
			try {
				current.refresh(uuid, value, signature);
			} catch (RuntimeException failure) {
				logger.warn("Không thể làm mới skin của " + uuid + ": " + failure);
			}
		});

		return PluginMessageDispatchResult.HANDLED;
	}

	@SubscribeEvent
	public void onServerStopping(ServerStoppingEvent event) {
		if (bus != null) {
			bus.unregisterIncomingPluginChannel(this);
			bus = null;
		}

		refresher = null;
		server = null;
	}
}
