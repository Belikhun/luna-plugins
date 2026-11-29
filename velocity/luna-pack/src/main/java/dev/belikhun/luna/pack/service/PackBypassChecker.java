package dev.belikhun.luna.pack.service;

import com.velocitypowered.api.proxy.Player;
import com.velocitypowered.api.proxy.ProxyServer;
import dev.belikhun.luna.core.api.logging.LunaLogger;
import net.luckperms.api.LuckPerms;
import net.luckperms.api.LuckPermsProvider;
import net.luckperms.api.context.ImmutableContextSet;
import net.luckperms.api.model.user.User;
import net.luckperms.api.query.QueryOptions;

/**
 * Checks pack bypass nodes the way the backends would see them. On the proxy,
 * LuckPerms' own server context is the proxy's name, so a node set with
 * server=apocalypssia never matches player.hasPermission there. This asks
 * LuckPerms with server=<backend> instead, keeping the player's other contexts.
 * Without LuckPerms it falls back to the plain Velocity permission check.
 */
final class PackBypassChecker {
	private final boolean luckPermsPresent;
	private final LunaLogger logger;

	PackBypassChecker(ProxyServer server, LunaLogger logger) {
		this.logger = logger;
		this.luckPermsPresent = server.getPluginManager().isLoaded("luckperms");
	}

	boolean has(Player player, String node, String backend) {
		if (luckPermsPresent) {
			try {
				return LuckPermsCheck.has(player, node, backend);
			} catch (IllegalStateException | NoClassDefFoundError exception) {
				logger.warn("Không kiểm tra được quyền " + node + " qua LuckPerms: " + exception.getMessage());
			}
		}
		return player.hasPermission(node);
	}

	/** Kept separate so the LuckPerms classes only load when LuckPerms is installed. */
	private static final class LuckPermsCheck {
		static boolean has(Player player, String node, String backend) {
			LuckPerms luckPerms = LuckPermsProvider.get();
			User user = luckPerms.getUserManager().getUser(player.getUniqueId());
			if (user == null) {
				return player.hasPermission(node);
			}

			ImmutableContextSet.Builder builder = ImmutableContextSet.builder();
			luckPerms.getContextManager().getContext(player).forEach(context -> {
				if (!context.getKey().equals("server")) {
					builder.add(context);
				}
			});
			builder.add("server", backend);

			return user.getCachedData()
				.getPermissionData(QueryOptions.contextual(builder.build()))
				.checkPermission(node)
				.asBoolean();
		}
	}
}
