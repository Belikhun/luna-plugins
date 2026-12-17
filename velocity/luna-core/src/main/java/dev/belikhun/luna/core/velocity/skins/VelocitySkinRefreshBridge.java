package dev.belikhun.luna.core.velocity.skins;

import com.velocitypowered.api.proxy.Player;
import com.velocitypowered.api.proxy.ProxyServer;
import com.velocitypowered.api.proxy.ServerConnection;
import com.velocitypowered.api.scheduler.ScheduledTask;
import com.velocitypowered.api.util.GameProfile;
import dev.belikhun.luna.core.api.logging.LunaLogger;
import dev.belikhun.luna.core.api.messaging.PluginMessageChannel;
import dev.belikhun.luna.core.velocity.messaging.VelocityPluginMessagingBus;
import net.skinsrestorer.api.SkinsRestorer;
import net.skinsrestorer.api.SkinsRestorerProvider;
import net.skinsrestorer.api.event.SkinApplyEvent;
import net.skinsrestorer.api.property.SkinProperty;

import java.util.Objects;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;

/**
 * Tells the backend a player is on that SkinsRestorer just gave them a new skin.
 *
 * SkinsRestorer in proxy mode updates the proxy's copy of the profile, and a
 * Paper backend running its SkinsRestorer half re-sends the player from there.
 * A modded backend (Forge) cannot run that half, so nobody re-sends the player
 * and the new skin only shows after a reconnect. This sends the new textures on
 * {@link #CHANNEL} to the player's current backend, where a small mod
 * (luna-skins) swaps the property and re-sends the player to everyone else.
 *
 * Payload: uuid, textures value (utf), textures signature (utf, empty if none).
 * Backends without a handler for the channel simply drop it.
 *
 * Everything here is optional: the class is only touched when SkinsRestorer is
 * loaded, and nothing is ever thrown back into SkinsRestorer's event bus.
 */
public final class VelocitySkinRefreshBridge {
	/** Must match the channel the backend mod listens on. */
	public static final PluginMessageChannel CHANNEL = PluginMessageChannel.of("luna:skin_refresh");

	/** Give SkinsRestorer time to write the new property into the proxy's profile. */
	private static final long SEND_DELAY_MILLIS = 250L;

	/** SkinsRestorer may finish its own startup after ours; keep asking for a minute. */
	private static final long ATTACH_RETRY_MILLIS = 2000L;
	private static final int ATTACH_MAX_ATTEMPTS = 30;

	private static final String TEXTURES = "textures";

	private final Object plugin;
	private final ProxyServer proxyServer;
	private final LunaLogger logger;
	private final Supplier<VelocityPluginMessagingBus> busSupplier;
	private final AtomicInteger attempts = new AtomicInteger();

	private volatile boolean attached;
	private volatile ScheduledTask retryTask;

	public VelocitySkinRefreshBridge(Object plugin, ProxyServer proxyServer, LunaLogger logger, Supplier<VelocityPluginMessagingBus> busSupplier) {
		this.plugin = Objects.requireNonNull(plugin, "plugin");
		this.proxyServer = Objects.requireNonNull(proxyServer, "proxyServer");
		this.logger = logger.scope("SkinRefresh");
		this.busSupplier = Objects.requireNonNull(busSupplier, "busSupplier");
	}

	/** Subscribe to SkinsRestorer now, or keep retrying until its API is up. */
	public void start() {
		if (tryAttach()) {
			return;
		}

		retryTask = proxyServer.getScheduler()
			.buildTask(plugin, () -> {
				if (tryAttach() || attempts.get() >= ATTACH_MAX_ATTEMPTS) {
					cancelRetry();

					if (!attached) {
						logger.warn("Không thể kết nối SkinsRestorer API sau " + ATTACH_MAX_ATTEMPTS + " lần thử; bỏ qua làm mới skin trên backend.");
					}
				}
			})
			.delay(ATTACH_RETRY_MILLIS, TimeUnit.MILLISECONDS)
			.repeat(ATTACH_RETRY_MILLIS, TimeUnit.MILLISECONDS)
			.schedule();
	}

	public void stop() {
		cancelRetry();
	}

	private void cancelRetry() {
		ScheduledTask task = retryTask;
		retryTask = null;

		if (task != null) {
			task.cancel();
		}
	}

	private synchronized boolean tryAttach() {
		if (attached) {
			return true;
		}

		attempts.incrementAndGet();

		SkinsRestorer api;
		try {
			api = SkinsRestorerProvider.get();
		} catch (IllegalStateException | LinkageError notReady) {
			return false;
		}

		if (api == null) {
			return false;
		}

		try {
			api.getEventBus().subscribe(plugin, SkinApplyEvent.class, this::onSkinApply);
		} catch (RuntimeException | LinkageError failure) {
			logger.warn("Không thể đăng ký SkinApplyEvent của SkinsRestorer: " + failure.getMessage());
			return false;
		}

		attached = true;
		logger.success("Đã kết nối SkinsRestorer: skin mới sẽ được gửi xuống backend.");
		return true;
	}

	/** Runs inside SkinsRestorer's apply; must stay cheap and must never throw. */
	private void onSkinApply(SkinApplyEvent event) {
		try {
			if (event.isCancelled()) {
				return;
			}

			Player player = event.getPlayer(Player.class);
			SkinProperty property = event.getProperty();

			if (player == null || property == null) {
				return;
			}

			proxyServer.getScheduler()
				.buildTask(plugin, () -> send(player, event, property))
				.delay(SEND_DELAY_MILLIS, TimeUnit.MILLISECONDS)
				.schedule();
		} catch (Throwable failure) {
			logger.warn("Lỗi khi xử lý SkinApplyEvent: " + failure.getMessage());
		}
	}

	private void send(Player player, SkinApplyEvent event, SkinProperty eventProperty) {
		try {
			// a listener after ours may still have cancelled it
			if (event.isCancelled() || !player.isActive()) {
				return;
			}

			ServerConnection connection = player.getCurrentServer().orElse(null);
			VelocityPluginMessagingBus bus = busSupplier.get();

			if (connection == null || bus == null) {
				return;
			}

			// what the proxy holds now is what SkinsRestorer actually applied; the
			// event's own property is the fallback if the profile has none
			String value = eventProperty.getValue();
			String signature = eventProperty.getSignature();

			for (GameProfile.Property current : player.getGameProfileProperties()) {
				if (TEXTURES.equals(current.getName())) {
					value = current.getValue();
					signature = current.getSignature();
					break;
				}
			}

			if (value == null || value.isBlank()) {
				return;
			}

			if (!bus.isOutgoingChannelRegistered(plugin, CHANNEL)) {
				bus.registerOutgoingPluginChannel(plugin, CHANNEL);
			}

			String finalValue = value;
			String finalSignature = signature == null ? "" : signature;
			boolean sent = bus.send(connection, CHANNEL, writer -> writer
				.writeUuid(player.getUniqueId())
				.writeUtf(finalValue)
				.writeUtf(finalSignature));

			logger.debug("Gửi skin mới của " + player.getUsername()
				+ " xuống " + connection.getServerInfo().getName() + " sent=" + sent);
		} catch (Throwable failure) {
			logger.warn("Không thể gửi skin mới của " + player.getUsername() + " xuống backend: " + failure.getMessage());
		}
	}
}
