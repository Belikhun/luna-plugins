package dev.belikhun.luna.pack;

import com.google.inject.Inject;
import com.velocitypowered.api.command.CommandManager;
import com.velocitypowered.api.command.CommandMeta;
import com.velocitypowered.api.event.Subscribe;
import com.velocitypowered.api.event.proxy.ProxyInitializeEvent;
import com.velocitypowered.api.event.proxy.ProxyShutdownEvent;
import com.velocitypowered.api.plugin.Dependency;
import com.velocitypowered.api.plugin.Plugin;
import com.velocitypowered.api.plugin.annotation.DataDirectory;
import com.velocitypowered.api.proxy.ProxyServer;
import dev.belikhun.luna.core.api.dependency.DependencyManager;
import dev.belikhun.luna.core.api.event.LunaEventManager;
import dev.belikhun.luna.core.api.http.RequestAuthorizer;
import dev.belikhun.luna.core.api.logging.LunaLogger;
import dev.belikhun.luna.core.api.messaging.PluginMessageBus;
import dev.belikhun.luna.core.velocity.LunaCoreVelocity;
import dev.belikhun.luna.core.velocity.VelocityHttpServerManager;
import dev.belikhun.luna.core.velocity.heartbeat.VelocityForwardingSecretResolver;
import dev.belikhun.luna.core.velocity.messaging.VelocityPluginMessagingBus;
import dev.belikhun.luna.pack.api.LunaPackApi;
import dev.belikhun.luna.pack.http.PackHttpEndpoints;
import dev.belikhun.luna.pack.command.PackAdminCommand;
import dev.belikhun.luna.pack.config.LoaderConfig;
import dev.belikhun.luna.pack.config.LoaderConfigService;
import dev.belikhun.luna.pack.listener.PlayerConnectionListener;
import dev.belikhun.luna.pack.listener.PlayerPackStatusListener;
import dev.belikhun.luna.pack.model.PackReloadReport;
import dev.belikhun.luna.pack.service.ClientFormatService;
import dev.belikhun.luna.pack.service.PackCatalogService;
import dev.belikhun.luna.pack.service.BuiltInPackHttpService;
import dev.belikhun.luna.pack.service.LunaPackApiService;
import dev.belikhun.luna.pack.service.PackDynamicRegistry;
import dev.belikhun.luna.pack.service.PackLoadStateBroadcastService;
import dev.belikhun.luna.pack.service.LegacyPackMerger;
import dev.belikhun.luna.pack.service.PackDispatchService;
import dev.belikhun.luna.pack.service.PlayerPackSessionStore;

import java.nio.file.Path;
import java.util.logging.Logger;

@Plugin(
	id = "lunapackloader",
	name = "LunaPackLoader",
	version = BuildConstants.VERSION,
	description = "Stacked resource-pack loader for Luna network",
	dependencies = {
		@Dependency(id = "lunacore"),
		@Dependency(id = "luckperms", optional = true)
	},
	authors = {"Belikhun"}
)
public final class LunaPackLoaderPlugin {
	private final ProxyServer server;
	private final LunaLogger logger;
	private final Path dataDirectory;
	private final LoaderConfigService configService;
	private final PackDynamicRegistry dynamicRegistry;
	private final PackCatalogService catalogService;
	private final BuiltInPackHttpService builtInHttpService;
	private final PlayerPackSessionStore sessionStore;
	private final ClientFormatService clientFormatService;
	private final PackDispatchService dispatchService;
	private final LegacyPackMerger legacyMerger;
	private final LunaEventManager packReloadEventManager;
	private final LunaPackApiService packApiService;
	private DependencyManager dependencyManager;
	private PluginMessageBus<Object, Object> pluginMessagingBus;
	private PackLoadStateBroadcastService packLoadBroadcastService;

	@Inject
	public LunaPackLoaderPlugin(ProxyServer server, @DataDirectory Path dataDirectory) {
		this.server = server;
		this.logger = LunaLogger.forLogger(Logger.getLogger("LunaPackLoader"), true).scope("PackLoader");
		this.dataDirectory = dataDirectory;
		this.configService = new LoaderConfigService(dataDirectory, logger);
		this.dynamicRegistry = new PackDynamicRegistry(logger);
		this.catalogService = new PackCatalogService(dataDirectory, logger, dynamicRegistry);
		this.builtInHttpService = new BuiltInPackHttpService(server, logger);
		this.sessionStore = new PlayerPackSessionStore();
		this.clientFormatService = new ClientFormatService(logger);
		this.dispatchService = new PackDispatchService(server, logger, clientFormatService);
		this.legacyMerger = new LegacyPackMerger(logger);
		this.dispatchService.bindLegacyMerger(legacyMerger);
		this.legacyMerger.bindInUse(sessionStore::mergedFilesInUse);
		this.packReloadEventManager = new LunaEventManager();
		this.packApiService = new LunaPackApiService(dynamicRegistry, catalogService::snapshot, this::reloadCatalog, packReloadEventManager);
	}

	@Subscribe
	public void onProxyInitialize(ProxyInitializeEvent event) {
		configService.ensureDefaults();
		dependencyManager = LunaCoreVelocity.services().dependencyManager();
		dependencyManager.registerSingleton(LunaPackApi.class, packApiService);
		PackReloadReport report = reloadCatalog();
		LoaderConfig config = builtInHttpService.resolve(configService.current());
		pluginMessagingBus = dependencyManager.resolve(VelocityPluginMessagingBus.class);
		packLoadBroadcastService = new PackLoadStateBroadcastService(this, server, logger, pluginMessagingBus, sessionStore);
		dispatchService.bindBroadcastService(packLoadBroadcastService);

		registerCommand();
		registerHttpEndpoints();
		server.getEventManager().register(this, new PlayerConnectionListener(logger, sessionStore, catalogService, dispatchService, packLoadBroadcastService, legacyMerger));
		server.getEventManager().register(this, new PlayerPackStatusListener(server, logger, sessionStore, catalogService, packLoadBroadcastService));

		logger.success("LunaPackLoader đã khởi động thành công.");
		logger.audit("base-url=" + config.baseUrl());
		logger.audit("pack-path=" + config.packPath());
		logger.audit("pack khả dụng: " + report.resolvedAvailable() + "/" + report.validDefinitions());
	}

	private synchronized PackReloadReport reloadCatalog() {
		var previousSnapshot = catalogService.snapshot();
		LoaderConfig config = builtInHttpService.resolve(configService.load());
		clientFormatService.configure(config.versionFilter(), config.clientFormats());
		legacyMerger.configure(config.packPath(), config.baseUrl());
		PackReloadReport report = catalogService.reload(config);
		packApiService.emitReload(previousSnapshot, catalogService.snapshot(), report);
		return report;
	}

	/**
	 * Publish the read-only pack views on LunaCore's HTTP server, so the control
	 * console can show what the proxy resolved and who is holding which pack.
	 *
	 * The token is Velocity's forwarding secret, resolved the same way LunaCore
	 * resolves it — the authorizer itself is not a shared singleton, and building
	 * a second one from the same file is cheaper than making it one.
	 */
	private void registerHttpEndpoints() {
		VelocityHttpServerManager httpServerManager = LunaCoreVelocity.services().httpServerManager();

		if (httpServerManager == null) {
			logger.warn("LunaCore không có HTTP server — bỏ qua endpoint pack.");
			return;
		}

		String secret = VelocityForwardingSecretResolver.resolve(dataDirectory, logger);
		RequestAuthorizer authorizer = new RequestAuthorizer(secret);

		if (!authorizer.configured()) {
			logger.warn("Chưa có forwarding secret — endpoint pack sẽ trả về 401.");
		}

		new PackHttpEndpoints(logger, server, catalogService, sessionStore, authorizer)
			.register(httpServerManager.router());

		logger.audit("Đã đăng ký endpoint /packs/catalog và /packs/sessions.");
	}

	private void registerCommand() {
		CommandManager commandManager = server.getCommandManager();
		CommandMeta meta = commandManager.metaBuilder("lunapack")
			.aliases("packs")
			.plugin(this)
			.build();

		commandManager.register(meta, new PackAdminCommand(server, configService, catalogService, builtInHttpService, sessionStore, dispatchService));
	}

	@Subscribe
	public void onProxyShutdown(ProxyShutdownEvent event) {
		if (dependencyManager != null) {
			dependencyManager.unregister(LunaPackApi.class);
		}

		packApiService.clearListeners();
		builtInHttpService.stopIfRunning();
	}

	public Path dataDirectory() {
		return dataDirectory;
	}
}
