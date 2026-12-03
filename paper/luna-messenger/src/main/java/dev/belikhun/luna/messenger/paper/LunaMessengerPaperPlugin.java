package dev.belikhun.luna.messenger.paper;

import dev.belikhun.luna.core.api.logging.LunaLogger;
import dev.belikhun.luna.core.api.messaging.PluginMessageBus;
import dev.belikhun.luna.core.paper.LunaCore;
import dev.belikhun.luna.core.paper.lifecycle.PaperPluginBootstrap;
import dev.belikhun.luna.messenger.paper.command.MessengerContextCommand;
import dev.belikhun.luna.messenger.paper.command.MessengerPokeCommand;
import dev.belikhun.luna.messenger.paper.listener.PaperChatCaptureListener;
import dev.belikhun.luna.messenger.paper.listener.PaperDeathCaptureListener;
import dev.belikhun.luna.messenger.paper.listener.PaperJoinLeaveSuppressListener;
import dev.belikhun.luna.messenger.paper.service.PaperBackendPlaceholderResolver;
import dev.belikhun.luna.messenger.paper.service.PaperMessengerGateway;
import io.papermc.paper.plugin.lifecycle.event.types.LifecycleEvents;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;

public final class LunaMessengerPaperPlugin extends JavaPlugin {
	private LunaLogger logger;
	private PluginMessageBus<Player, Player> pluginMessaging;
	private PaperMessengerGateway gateway;

	@Override
	public void onEnable() {
		if (!PaperPluginBootstrap.ensurePluginEnabled(this, "LunaCore", "LunaCore chưa sẵn sàng hoặc bật lỗi. LunaMessenger sẽ tắt để tránh lỗi classpath.")) {
			return;
		}

		saveDefaultConfig();

		boolean debugLogging = getConfig().getBoolean("logging.debug", false);
		logger = PaperPluginBootstrap.initLogger(this, "MessengerPaper").withDebug(debugLogging);
		pluginMessaging = LunaCore.services().pluginMessaging();
		boolean timeoutEnabled = getConfig().getBoolean("request.timeout.enabled", true);
		long timeoutMillis = getConfig().getLong("request.timeout.millis", 6000L);
		long timeoutCheckIntervalTicks = getConfig().getLong("request.timeout.check-interval-ticks", 20L);
		gateway = new PaperMessengerGateway(
			this,
			logger,
			pluginMessaging,
			LunaCore.services().toastService(),
			new PaperBackendPlaceholderResolver(this, getConfig().getStringList("placeholder-api.export-keys")),
			timeoutMillis,
			timeoutCheckIntervalTicks,
			timeoutEnabled
		);
		gateway.registerChannels();

		bindCommand("nw", new MessengerContextCommand(gateway, MessengerContextCommand.ContextType.NETWORK));
		bindCommand("sv", new MessengerContextCommand(gateway, MessengerContextCommand.ContextType.SERVER));
		bindCommand("msg", new MessengerContextCommand(gateway, MessengerContextCommand.ContextType.DIRECT));
		bindCommand("r", new MessengerContextCommand(gateway, MessengerContextCommand.ContextType.REPLY));
		bindCommand("poke", new MessengerPokeCommand(gateway));
		bindCommand(dev.belikhun.luna.messenger.paper.service.PaperChatShares.VIEW_COMMAND, gateway.shares().viewCommand());
		getServer().getPluginManager().registerEvents(new PaperChatCaptureListener(gateway), this);
		getServer().getPluginManager().registerEvents(new PaperJoinLeaveSuppressListener(), this);
		getServer().getPluginManager().registerEvents(new PaperDeathCaptureListener(gateway), this);

		if (debugLogging) {
			logger.info("Đang bật debug logging cho LunaMessenger Paper.");
		}
		logger.success("LunaMessenger (Paper) đã khởi động thành công.");
	}

	@Override
	public void onDisable() {
		if (gateway != null) {
			gateway.close();
		}
		if (logger != null) {
			logger.audit("LunaMessenger (Paper) đã tắt.");
		}
	}

	private void bindCommand(String name, io.papermc.paper.command.brigadier.BasicCommand command) {
		getLifecycleManager().registerEventHandler(LifecycleEvents.COMMANDS, commands -> commands.registrar().register(name, command));
	}
}
