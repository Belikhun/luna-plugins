package dev.belikhun.luna.modsync.forge.server;

import dev.belikhun.luna.modsync.api.client.Hello;
import dev.belikhun.luna.modsync.api.format.PackManifest;
import dev.belikhun.luna.modsync.api.net.PackUrls;
import dev.belikhun.luna.modsync.api.release.PackDefinition;
import dev.belikhun.luna.modsync.api.server.PackWorkspace;
import dev.belikhun.luna.modsync.api.server.ServerConfig;
import dev.belikhun.luna.modsync.forge.LunaModsyncForgeMod;
import dev.belikhun.luna.modsync.forge.ModsyncChannel;
import net.minecraft.network.Connection;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.ServerLoginPacketListenerImpl;
import net.minecraftforge.event.RegisterCommandsEvent;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.event.entity.player.PlayerEvent;
import net.minecraftforge.event.entity.player.PlayerNegotiationEvent;
import net.minecraftforge.event.server.ServerStartingEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.loading.FMLPaths;
import net.minecraftforge.network.ConnectionData;
import net.minecraftforge.network.NetworkHooks;

import java.util.Iterator;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;

/**
 * The dedicated server's half: the gate at login and the {@code /modsync} commands.
 *
 * <p>The gate holds each login open with a negotiation future until the client's mod
 * list has arrived (it carries the pack and release on {@link ModsyncChannel}), then
 * lets the player in, or disconnects them with a reason that tells a player without
 * the mod what to install and tells the mod which release to fetch.
 */
public final class ServerSide {
	/** How long a login may wait for the client's mod list before it is let through. */
	// vanilla drops a login after 600 ticks; the gate must give up well before that
	private static final long LIST_WAIT_MS = 20_000;

	/**
	 * What the gate enforces right now.
	 *
	 * @param mode  off, warn or enforce
	 * @param hello the pack and release clients must have
	 */
	record Gate(ServerConfig.Gate mode, Hello hello) {
	}

	private record Pending(Connection connection, String player, CompletableFuture<Void> future, long deadline) {
	}

	private final PackWorkspace workspace;
	private final ConcurrentLinkedQueue<Pending> pending = new ConcurrentLinkedQueue<>();
	// keyed by name: an offline or forwarded profile has no UUID yet while the login is negotiated
	private final Map<String, Component> warnings = new ConcurrentHashMap<>();
	private volatile Gate gate;

	/**
	 * Reads the pack in {@code <server>/modsync}.
	 */
	public ServerSide() {
		this.workspace = new PackWorkspace(FMLPaths.GAMEDIR.get().resolve("modsync"), LunaModsyncForgeMod.userAgent("server"), LunaModsyncForgeMod.jar());
	}

	PackWorkspace workspace() {
		return workspace;
	}

	Optional<Gate> gate() {
		return Optional.ofNullable(gate);
	}

	/**
	 * Re-reads the pack, its settings and its newest release. Called at start, after
	 * every command that changes them, and by {@code /modsync reload}.
	 *
	 * @return a line describing the gate
	 */
	String reload() {
		try {
			if (!workspace.isInitialised()) {
				gate = null;

				return "no pack here yet; the gate is idle until modsync init and a release";
			}

			PackDefinition definition = workspace.definition();
			ServerConfig config = workspace.config();
			Optional<PackManifest> latest = workspace.latest();

			if (latest.isEmpty()) {
				gate = null;

				return "pack " + definition.pack() + " has no release yet; the gate is idle";
			}

			String base = config.baseUrl();
			Hello hello = new Hello(
				definition.pack(),
				definition.displayName(),
				latest.get().version(),
				base,
				workspace.keys().publicKey(),
				PackUrls.page(base, definition.pack()),
				definition.hostList()
			);

			gate = new Gate(config.gateMode(), hello);

			return "gate " + config.gateMode().name().toLowerCase(java.util.Locale.ROOT) + ", requiring " + definition.pack() + " release " + hello.version();
		} catch (Exception e) {
			gate = null;
			LunaModsyncForgeMod.LOGGER.error("modsync cannot read its pack; the gate is idle", e);

			return "cannot read the pack (" + e.getMessage() + "); the gate is idle";
		}
	}

	@SubscribeEvent
	public void onServerStarting(ServerStartingEvent event) {
		LunaModsyncForgeMod.LOGGER.info("modsync: {}", reload());
	}

	@SubscribeEvent
	public void onRegisterCommands(RegisterCommandsEvent event) {
		ModsyncCommands.register(event.getDispatcher(), this);
	}

	@SubscribeEvent
	public void onNegotiation(PlayerNegotiationEvent event) {
		Gate current = gate;

		if (current == null || current.mode() == ServerConfig.Gate.OFF) {
			return;
		}

		CompletableFuture<Void> future = new CompletableFuture<>();
		String player = event.getProfile() == null || event.getProfile().getName() == null
			? null
			: event.getProfile().getName().toLowerCase(Locale.ROOT);

		pending.add(new Pending(event.getConnection(), player, future, System.currentTimeMillis() + LIST_WAIT_MS));
		event.enqueueWork(future);
	}

	@SubscribeEvent
	public void onServerTick(TickEvent.ServerTickEvent event) {
		if (event.phase != TickEvent.Phase.END || pending.isEmpty()) {
			return;
		}

		Iterator<Pending> iterator = pending.iterator();

		while (iterator.hasNext()) {
			Pending entry = iterator.next();
			ConnectionData data = NetworkHooks.getConnectionData(entry.connection());

			if (!entry.connection().isConnected()) {
				entry.future().complete(null);
				iterator.remove();

				continue;
			}

			// a client without Forge never sends a mod list, so there is nothing to wait for
			boolean vanilla = NetworkHooks.isVanillaConnection(entry.connection());

			if (data == null && !vanilla && System.currentTimeMillis() < entry.deadline()) {
				continue;
			}

			iterator.remove();

			try {
				decide(entry, data, vanilla);
			} catch (RuntimeException e) {
				LunaModsyncForgeMod.LOGGER.error("modsync gate failed; letting the player in", e);
			} finally {
				entry.future().complete(null);
			}
		}
	}

	@SubscribeEvent
	public void onLoggedIn(PlayerEvent.PlayerLoggedInEvent event) {
		Component warning = warnings.remove(event.getEntity().getGameProfile().getName().toLowerCase(Locale.ROOT));

		if (warning != null && event.getEntity() instanceof ServerPlayer player) {
			player.sendSystemMessage(warning);
		}
	}

	private void decide(Pending entry, ConnectionData data, boolean vanilla) {
		Gate current = gate;

		if (current == null) {
			return;
		}

		if (data == null && !vanilla) {
			LunaModsyncForgeMod.LOGGER.warn("modsync: no mod list from {} in time; letting them in", entry.player());

			return;
		}

		Hello hello = current.hello();
		ModsyncChannel.Reported reported = data == null
			? ModsyncChannel.Reported.MISSING
			: ModsyncChannel.parse(data.getChannels().get(ModsyncChannel.NAME));
		boolean enforce = current.mode() == ServerConfig.Gate.ENFORCE;
		Component refusal = null;
		Component warning = null;

		if (!reported.hasMod()) {
			refusal = GateMessages.missingMod(hello);
			warning = GateMessages.warnMissingMod(hello);
		} else if (reported.pack() != null && !reported.pack().equals(hello.pack())) {
			refusal = GateMessages.foreign(hello, reported.pack());
			warning = refusal;
		} else if (reported.pack() == null || reported.version() < hello.version()) {
			refusal = GateMessages.behind(hello, reported.version());
			warning = GateMessages.warnBehind(hello, reported.version());
		}

		if (refusal == null) {
			return;
		}

		String reason = !reported.hasMod()
			? "no mod"
			: reported.pack() == null
				? "no pack"
				: reported.pack() + " release " + reported.version();

		if (!enforce) {
			LunaModsyncForgeMod.LOGGER.info("modsync: {} joins with {} (server has release {}); warned", entry.player(), reason, hello.version());

			if (entry.player() != null) {
				warnings.put(entry.player(), warning);
			}

			return;
		}

		LunaModsyncForgeMod.LOGGER.info("modsync: refusing {} with {} (server has release {})", entry.player(), reason, hello.version());

		if (entry.connection().getPacketListener() instanceof ServerLoginPacketListenerImpl login) {
			login.disconnect(refusal);
		} else {
			entry.connection().disconnect(refusal);
		}
	}
}
