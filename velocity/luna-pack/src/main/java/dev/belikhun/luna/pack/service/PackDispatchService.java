package dev.belikhun.luna.pack.service;

import com.velocitypowered.api.network.ProtocolVersion;
import com.velocitypowered.api.proxy.Player;
import com.velocitypowered.api.proxy.ProxyServer;
import com.velocitypowered.api.proxy.player.ResourcePackInfo;
import dev.belikhun.luna.pack.config.PackDefinition;
import dev.belikhun.luna.core.api.logging.LunaLogger;
import dev.belikhun.luna.pack.model.PackCatalogSnapshot;
import dev.belikhun.luna.pack.model.PackFormat;
import dev.belikhun.luna.pack.model.PlayerPackSession;
import dev.belikhun.luna.pack.model.ResolvedPack;
import dev.belikhun.luna.pack.util.SizeFormat;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.List;
import java.util.Locale;
import java.util.Map;

public final class PackDispatchService {
	private final ProxyServer server;
	private final LunaLogger logger;
	private final PackSelectionService selectionService;
	private final ClientFormatService clientFormatService;
	private PackLoadStateBroadcastService broadcastService;
	private final PackBypassChecker bypassChecker;
	private LegacyPackMerger legacyMerger;

	public PackDispatchService(ProxyServer server, LunaLogger logger, ClientFormatService clientFormatService) {
		this(server, logger, clientFormatService, null);
	}

	public PackDispatchService(
		ProxyServer server,
		LunaLogger logger,
		ClientFormatService clientFormatService,
		PackLoadStateBroadcastService broadcastService
	) {
		this.server = server;
		this.logger = logger.scope("Dispatch");
		this.selectionService = new PackSelectionService();
		this.clientFormatService = clientFormatService;
		this.broadcastService = broadcastService;
		this.bypassChecker = new PackBypassChecker(server, this.logger);
	}

	public void bindLegacyMerger(LegacyPackMerger merger) {
		this.legacyMerger = merger;
	}

	/** Clients before 1.20.3 hold one server pack: each offer replaces the last, and none can be removed. */
	public static boolean isLegacyClient(Player player) {
		return player.getProtocolVersion().lessThan(ProtocolVersion.MINECRAFT_1_20_3);
	}

	public void bindBroadcastService(PackLoadStateBroadcastService service) {
		this.broadcastService = service;
	}

	public void applyForCurrentServer(Player player, PlayerPackSession session, PackCatalogSnapshot snapshot, String previousServer) {
		String currentServer = player.getCurrentServer()
			.map(conn -> conn.getServerInfo().getName())
			.orElse("");
		if (currentServer.isBlank()) {
			return;
		}

		session.beginTransition();
		session.previousServer(previousServer);
		session.lastKnownServer(currentServer);

		PackFormat clientFormat = clientFormatService.formatFor(player.getProtocolVersion());
		List<ResolvedPack> desired = selectionService.selectForServer(snapshot, currentServer, clientFormat);
		reportWithheld(player, session, snapshot, currentServer, clientFormat, desired);
		desired = withoutBypassed(player, session, currentServer, desired);

		if (isLegacyClient(player)) {
			applyLegacy(player, session, desired, currentServer, clientFormat, false);
			return;
		}

		PackSelectionService.Delta delta = selectionService.computeDelta(
			desired,
			session.loadedById()
		);

		if (delta.isEmpty()) {
			return;
		}

		unloadPacks(player, session, delta.toUnload());
		loadPacks(player, session, delta.toLoad(), currentServer);
	}

	/**
	 * Drop the packs the player may skip on this server: lunapack.bypass.<pack key>,
	 * or lunapack.bypass.* for all of them, checked in context server=<backend>.
	 */
	private List<ResolvedPack> withoutBypassed(Player player, PlayerPackSession session, String currentServer, List<ResolvedPack> desired) {
		if (desired.isEmpty()) {
			return desired;
		}

		List<ResolvedPack> kept = new ArrayList<>(desired.size());
		for (ResolvedPack pack : desired) {
			String node = "lunapack.bypass." + packKey(pack);
			if (!bypassChecker.has(player, node, currentServer)) {
				kept.add(pack);
				continue;
			}

			debug(session, player, "<gray>[DEBUG] Bỏ qua pack <white>" + pack.definition().name() + "</white> trên <white>" + currentServer + "</white> (quyền bypass).</gray>");
			logger.audit("Bỏ qua pack " + pack.definition().name() + " cho " + player.getUsername() + " trên " + currentServer + " (" + node + ")");
		}
		return kept;
	}

	/** The pack's file name without .zip, lowercased: smp, lunaglyph, fresh-animations. */
	private static String packKey(ResolvedPack pack) {
		String filename = pack.definition().filename().toLowerCase(Locale.ROOT);
		return filename.endsWith(".zip") ? filename.substring(0, filename.length() - 4) : filename;
	}

	/**
	 * Say which packs the version filter withheld, once per dispatch: the
	 * operator debugging "why is this player not getting the pack" needs the
	 * reason, and the audit trail is where that question gets asked.
	 */
	private void reportWithheld(
		Player player,
		PlayerPackSession session,
		PackCatalogSnapshot snapshot,
		String currentServer,
		PackFormat clientFormat,
		List<ResolvedPack> desired
	) {
		if (clientFormat == null) {
			return;
		}

		List<ResolvedPack> unfiltered = selectionService.selectForServer(snapshot, currentServer, null);
		if (unfiltered.size() == desired.size()) {
			return;
		}

		for (ResolvedPack pack : unfiltered) {
			if (desired.contains(pack)) {
				continue;
			}

			String range = pack.formatRange() == null ? "?" : pack.formatRange().render();
			debug(session, player, "<gray>[DEBUG] Bỏ qua pack <white>" + pack.definition().name()
				+ "</white>: client dùng định dạng <white>" + clientFormat.render()
				+ "</white>, pack hỗ trợ <white>" + range + "</white>.</gray>");
			logger.audit("Bỏ qua pack " + pack.definition().name() + " cho " + player.getUsername()
				+ " (định dạng client " + clientFormat.render() + ", pack hỗ trợ " + range + ")");
		}
	}

	/**
	 * A client before 1.20.3 keeps only the last pack it was offered, so the
	 * stack is sent as one: the single pack itself, or a merge of all of them.
	 * Nothing is removed (Velocity cannot remove a pack from such a client);
	 * the new offer replaces what it holds.
	 */
	private void applyLegacy(
		Player player,
		PlayerPackSession session,
		List<ResolvedPack> desired,
		String currentServer,
		PackFormat clientFormat,
		boolean force
	) {
		if (desired.isEmpty()) {
			if (!session.loadedById().isEmpty()) {
				debug(session, player, "<gray>[DEBUG] Client cũ không gỡ được pack; giữ pack đang có.</gray>");
			}
			session.loadedById().clear();
			session.legacyPack(null);
			return;
		}

		ResolvedPack target = desired.get(0);
		if (desired.size() > 1) {
			if (legacyMerger == null || !legacyMerger.ready() || clientFormat == null) {
				logger.warn("Không gộp được pack cho client cũ " + player.getUsername() + " (bộ gộp chưa sẵn sàng); gửi từng pack, chỉ pack cuối còn hiệu lực.");
				loadPacks(player, session, desired, currentServer);
				return;
			}
			try {
				target = legacyMerger.merge(desired, clientFormat);
			} catch (Exception exception) {
				logger.error("Không gộp được pack cho " + player.getUsername() + " trên " + currentServer + ".", exception);
				loadPacks(player, session, desired, currentServer);
				return;
			}
		}

		Set<String> names = new LinkedHashSet<>();
		for (ResolvedPack pack : desired) {
			names.add(pack.definition().id());
		}

		ResolvedPack held = session.legacyPack();
		if (held != null && held.sha1().equalsIgnoreCase(target.sha1())
			&& session.loadedById().keySet().equals(names)) {
			if (force) {
				// Velocity refuses to re-offer a hash a pre-1.20.3 client already holds, and
				// clearResourcePacks() is a no-op for those clients, so there is nothing to resend.
				player.sendRichMessage("<gray>ℹ Resource pack của bạn đã là bản mới nhất. Bấm <white>F3 + T</white> để tải lại.</gray>");
				logger.audit("Bỏ qua forceload cho " + player.getUsername() + ": client cũ đã giữ đúng pack gộp " + target.definition().name() + ".");
			}

			// nothing loads, so nothing would report; the backend may still need
			// telling (a plugin reloaded since the join and lost what it knew)
			if (broadcastService != null) {
				broadcastService.sendLoaded(player);
			}
			return;
		}

		if (broadcastService != null) {
			broadcastService.broadcastStarted(player);
		}

		player.sendRichMessage("<yellow>⌛ Đang tải <white>" + desired.size() + "</white> resource pack"
			+ (desired.size() > 1 ? " (gộp cho phiên bản cũ)" : "") + " cho server <white>" + currentServer
			+ "</white> (<white>" + SizeFormat.humanBytes(target.sizeBytes()) + "</white>).</yellow>");

		ResourcePackInfo info = server.createResourcePackBuilder(target.url().toString())
			.setShouldForce(target.definition().required())
			.setHash(hexToBytes(target.sha1()))
			.build();

		try {
			player.sendResourcePackOffer(info);
		} catch (IllegalStateException alreadyApplied) {
			logger.audit("Bỏ qua gửi pack cho " + player.getUsername() + ": Velocity báo client đã áp dụng pack này (" + alreadyApplied.getMessage() + ").");
			if (broadcastService != null) {
				broadcastService.broadcastCompleted(player);
			}
			return;
		}
		session.pendingByPackId().clear();
		session.loadedById().clear();
		for (String name : names) {
			session.addLoaded(name, info);
		}
		session.legacyPack(target);
		session.addPending(info.getId(), target.definition().id());
		debug(session, player, "<gray>[DEBUG] Gửi pack <white>" + target.definition().name() + "</white> (id=<white>" + info.getId() + "</white>, client cũ).</gray>");
		logger.audit("Đã gửi yêu cầu pack " + target.definition().name() + " cho " + player.getUsername() + " (client cũ, " + desired.size() + " pack)");
	}

	private void unloadPacks(Player player, PlayerPackSession session, List<Map.Entry<String, ResourcePackInfo>> toUnload) {
		for (Map.Entry<String, ResourcePackInfo> entry : toUnload) {
			ResourcePackInfo info = entry.getValue();
			player.removeResourcePacks(info.getId());
			session.removeLoaded(entry.getKey());
			debug(session, player, "<gray>[DEBUG] Gỡ pack <white>" + entry.getKey() + "</white>.</gray>");
			logger.audit("Đã gỡ pack " + entry.getKey() + " cho " + player.getUsername());
		}
	}

	private void loadPacks(Player player, PlayerPackSession session, List<ResolvedPack> toLoad, String currentServer) {
		if (toLoad.isEmpty()) {
			return;
		}

		if (broadcastService != null) {
			broadcastService.broadcastStarted(player);
		}

		long totalBytes = 0L;
		for (ResolvedPack pack : toLoad) {
			totalBytes += pack.sizeBytes();
		}

		player.sendRichMessage("<yellow>⌛ Đang tải <white>" + toLoad.size() + "</white> resource pack cho server <white>" + currentServer + "</white> (<white>" + SizeFormat.humanBytes(totalBytes) + "</white>).</yellow>");

		for (ResolvedPack pack : toLoad) {
			ResourcePackInfo info = server.createResourcePackBuilder(pack.url().toString())
				.setShouldForce(pack.definition().required())
				.setHash(hexToBytes(pack.sha1()))
				.build();

			player.sendResourcePackOffer(info);
			session.addLoaded(pack.definition().id(), info);
			session.addPending(info.getId(), pack.definition().id());
			debug(session, player, "<gray>[DEBUG] Gửi pack <white>" + pack.definition().name() + "</white> (id=<white>" + info.getId() + "</white>).</gray>");
			logger.audit("Đã gửi yêu cầu pack " + pack.definition().name() + " cho " + player.getUsername());
		}
	}

	private byte[] hexToBytes(String hex) {
		String value = hex == null ? "" : hex.trim().toLowerCase(Locale.ROOT);
		if (value.length() != 40) {
			return new byte[20];
		}

		byte[] output = new byte[20];
		for (int i = 0; i < output.length; i++) {
			int index = i * 2;
			try {
				output[i] = (byte) Integer.parseInt(value.substring(index, index + 2), 16);
			} catch (NumberFormatException exception) {
				logger.warn("Hash pack không hợp lệ: " + value + ". Bỏ qua hash này.");
				return new byte[20];
			}
		}
		return output;
	}

	public void resend(Player player, PlayerPackSession session, PackCatalogSnapshot snapshot) {
		applyForCurrentServer(player, session, snapshot, session.lastKnownServer());
	}

	public boolean forceLoad(Player player, PlayerPackSession session, ResolvedPack pack) {
		return forceLoad(player, session, pack, null);
	}

	public boolean forceLoad(Player player, PlayerPackSession session, ResolvedPack pack, PackCatalogSnapshot snapshot) {
		if (pack == null || !pack.available()) {
			return false;
		}

		if (isLegacyClient(player)) {
			// One slot: resend the whole stack for this server (merged), with this pack in it.
			String currentServer = player.getCurrentServer().map(conn -> conn.getServerInfo().getName()).orElse("");
			PackFormat clientFormat = clientFormatService.formatFor(player.getProtocolVersion());
			List<ResolvedPack> stack = new ArrayList<>();
			if (snapshot != null && !currentServer.isBlank()) {
				stack.addAll(withoutBypassed(player, session, currentServer, selectionService.selectForServer(snapshot, currentServer, clientFormat)));
			}
			if (!stack.contains(pack)) {
				stack.add(pack);
				stack.sort(Comparator.comparingInt((ResolvedPack value) -> value.definition().priority())
					.thenComparing(value -> value.definition().id()));
			}
			session.beginTransition();
			applyLegacy(player, session, stack, currentServer.isBlank() ? "?" : currentServer, clientFormat, true);
			logger.audit("Đã forceload pack " + pack.definition().name() + " cho " + player.getUsername() + " (client cũ)");
			return true;
		}

		ResourcePackInfo old = session.loadedById().get(pack.definition().id());
		if (old != null) {
			player.removeResourcePacks(old.getId());
			session.removePending(old.getId());
			session.removeLoaded(pack.definition().id());
		}

		ResourcePackInfo info = server.createResourcePackBuilder(pack.url().toString())
			.setShouldForce(pack.definition().required())
			.setHash(hexToBytes(pack.sha1()))
			.build();

		player.sendResourcePackOffer(info);
		session.addLoaded(pack.definition().id(), info);
		session.addPending(info.getId(), pack.definition().id());
		debug(session, player, "<gray>[DEBUG] Forceload pack <white>" + pack.definition().name() + "</white> (id=<white>" + info.getId() + "</white>).</gray>");
		logger.audit("Đã forceload pack " + pack.definition().name() + " cho " + player.getUsername());
		return true;
	}

	public boolean forceUnload(Player player, PlayerPackSession session, String packName) {
		String normalized = PackDefinition.slug(packName);
		if (normalized.isBlank()) {
			return false;
		}

		ResourcePackInfo info = session.loadedById().get(normalized);
		if (info == null) {
			return false;
		}

		if (isLegacyClient(player)) {
			// Velocity cannot remove a pack from a client before 1.20.3.
			debug(session, player, "<gray>[DEBUG] Client cũ không hỗ trợ gỡ pack.</gray>");
			return false;
		}

		player.removeResourcePacks(info.getId());
		session.removeLoaded(normalized);
		session.removePending(info.getId());
		debug(session, player, "<gray>[DEBUG] Forceunload pack <white>" + normalized + "</white>.</gray>");
		logger.audit("Đã forceunload pack " + normalized + " cho " + player.getUsername());
		return true;
	}

	private void debug(PlayerPackSession session, Player player, String message) {
		if (!session.debugEnabled()) {
			return;
		}
		player.sendRichMessage(message);
	}
}
