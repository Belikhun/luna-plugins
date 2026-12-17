package dev.belikhun.luna.core.velocity;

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
import com.velocitypowered.api.proxy.ServerConnection;
import dev.belikhun.luna.core.api.messaging.CoreServerSelectorMessageChannels;
import dev.belikhun.luna.core.api.messaging.CorePlayerMessageChannels;
import dev.belikhun.luna.core.api.messaging.PluginMessageDispatchResult;
import dev.belikhun.luna.core.api.messaging.PluginMessageReader;
import dev.belikhun.luna.core.api.heartbeat.BackendHeartbeatListener;
import dev.belikhun.luna.core.api.dependency.DependencyManager;
import dev.belikhun.luna.core.api.config.ConfigValues;
import dev.belikhun.luna.core.api.config.LunaYamlConfig;
import dev.belikhun.luna.core.api.database.Database;
import dev.belikhun.luna.core.api.database.DatabaseConfig;
import dev.belikhun.luna.core.api.database.DatabaseType;
import dev.belikhun.luna.core.api.database.JdbcDatabase;
import dev.belikhun.luna.core.api.database.NoopDatabase;
import dev.belikhun.luna.core.api.database.SwappableDatabase;
import dev.belikhun.luna.core.api.database.migration.DatabaseMigrator;
import dev.belikhun.luna.core.api.heartbeat.BackendHeartbeatEventEmitter;
import dev.belikhun.luna.core.api.heartbeat.BackendStatusView;
import dev.belikhun.luna.core.api.http.RequestAuthorizer;
import dev.belikhun.luna.core.api.http.SseBroadcaster;
import dev.belikhun.luna.core.api.logging.LunaLogger;
import dev.belikhun.luna.core.api.messaging.AmqpMessagingConfig;
import dev.belikhun.luna.core.api.messaging.AmqpMessagingConfigCodec;
import dev.belikhun.luna.core.api.profile.LuckPermsService;
import dev.belikhun.luna.core.api.profile.PermissionService;
import dev.belikhun.luna.core.api.server.ServerDisplayResolver;
import dev.belikhun.luna.core.velocity.command.LunaCoreVelocityAdminCommand;
import dev.belikhun.luna.core.velocity.command.VelocityPlaceholderDebugCommand;
import dev.belikhun.luna.core.velocity.command.VelocityServerConnectCommand;
import dev.belikhun.luna.core.velocity.command.VelocityServersCommand;
import dev.belikhun.luna.core.velocity.admin.VelocityAdminHttpEndpoints;
import dev.belikhun.luna.core.velocity.dashboard.VelocityDashboardHttpEndpoints;
import dev.belikhun.luna.core.velocity.dashboard.VelocityRuntimeHttpEndpoints;
import dev.belikhun.luna.core.velocity.heartbeat.VelocityBackendNameResolver;
import dev.belikhun.luna.core.velocity.heartbeat.VelocityBackendStatusRegistry;
import dev.belikhun.luna.core.velocity.heartbeat.VelocityForwardingSecretResolver;
import dev.belikhun.luna.core.velocity.heartbeat.VelocityHeartbeatHttpEndpoints;
import dev.belikhun.luna.core.velocity.heartbeat.VelocityRegistryStream;
import dev.belikhun.luna.core.velocity.messaging.VelocityPluginMessagingBus;
import dev.belikhun.luna.core.velocity.permissions.VelocityPermissionHttpEndpoints;
import dev.belikhun.luna.core.velocity.placeholder.VelocityPlaceholderDebugHttpEndpoints;
import dev.belikhun.luna.core.velocity.placeholder.VelocityPlaceholderModule;
import dev.belikhun.luna.core.velocity.placeholder.VelocityTemplateRenderer;
import dev.belikhun.luna.core.api.placeholder.PlaceholderRuntime;
import dev.belikhun.luna.core.velocity.tabbridge.VelocityTabBridgeObserver;
import dev.belikhun.luna.core.velocity.tablist.VelocityTabListRenderer;
import dev.belikhun.luna.core.velocity.skins.VelocitySkinHttpEndpoints;
import dev.belikhun.luna.core.velocity.skins.VelocitySkinRefreshBridge;
import dev.belikhun.luna.core.velocity.network.VelocityNetworkBanHttpEndpoints;
import dev.belikhun.luna.core.velocity.network.firewall.VelocityFirewall;
import dev.belikhun.luna.core.velocity.network.firewall.VelocityFirewallHttpEndpoints;
import dev.belikhun.luna.core.velocity.network.VelocityNetworkBanStore;
import dev.belikhun.luna.core.velocity.network.VelocityNetworkPlayerBanStore;
import dev.belikhun.luna.core.velocity.network.NetworkModeration;
import dev.belikhun.luna.core.velocity.command.NetworkModerationCommand;
import dev.belikhun.luna.core.velocity.players.PlayerDatabaseMigrations;
import dev.belikhun.luna.core.velocity.players.VelocityPlayerDirectoryHttpEndpoints;
import dev.belikhun.luna.core.velocity.players.VelocityPlayerHttpEndpoints;
import dev.belikhun.luna.core.velocity.players.VelocityPlayerRecordStore;
import dev.belikhun.luna.core.velocity.players.VelocityPlayerSessionRegistry;
import dev.belikhun.luna.core.velocity.serverselector.VelocitySelectorServerDisplayResolver;
import dev.belikhun.luna.core.velocity.serverselector.VelocityServerSelectorConfig;
import dev.belikhun.luna.core.velocity.serverselector.VelocityServerSelectorValidationReport;
import dev.belikhun.luna.core.velocity.serverselector.VelocityServerSelectorValidator;

import java.nio.file.Path;
import java.nio.file.Files;
import java.util.Map;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.ArrayList;
import java.util.Locale;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.logging.Logger;

@Plugin(
	id = "lunacore",
	name = "LunaCore",
	version = BuildConstants.VERSION,
	description = "Luna core utilities for Velocity",
	dependencies = {
		@Dependency(id = "miniplaceholders", optional = true),
		@Dependency(id = "tab", optional = true),
		@Dependency(id = "skinsrestorer", optional = true)
	},
	authors = {"Belikhun"}
)
public final class LunaCoreVelocityPlugin {
	private static final int CURRENT_CONFIG_VERSION = 4;
	private static final long CONNECT_REQUEST_DEBOUNCE_MS = 600L;
	private static final int CONNECT_REQUEST_CACHE_LIMIT = 256;

	private final LunaLogger logger;
	private final Path dataDirectory;
	private VelocityHttpServerManager httpServerManager;
	private final ProxyServer proxyServer;
	private final DependencyManager dependencyManager;
	/**
	 * Outlives a config reload. Every other plugin resolves this once, at its own
	 * startup, and keeps it — luna-pack and luna-messenger register their outgoing
	 * channels on it right there. Handing them a new bus per reload left those
	 * registrations on an object nothing was reading from any more, and every send
	 * threw "channel not registered" until the proxy was restarted.
	 */
	private VelocityPluginMessagingBus pluginMessagingBus;
	/** Stops the SkinsRestorer bridge; held as a Runnable so this class never names SkinsRestorer types. */
	private Runnable skinRefreshStop;
	/**
	 * Outlives a config reload, and deliberately so: its revisions and epoch are
	 * the cursor every backend holds. Rebuilding it per reload reset the counter
	 * under backends that kept counting, and their sync went silent until they
	 * were themselves restarted.
	 */
	private final VelocityBackendStatusRegistry backendStatusRegistry;
	private final ScheduledExecutorService heartbeatSweepExecutor;
	private VelocityRegistryStream registryStream;
	private BackendHeartbeatListener dashboardHeartbeatListener;
	private VelocityServerSelectorConfig serverSelectorConfig;
	private VelocityServerConnectCommand selectorConnectCommand;
	/**
	 * Outlives a reload: other plugins register specs into it once at their own
	 * startup, and TAB's reload hook lives here for all of them.
	 */
	private VelocityPlaceholderModule placeholderModule;
	private final VelocityPlayerSessionRegistry playerSessionRegistry;
	private final VelocityPlayerRecordStore playerRecordStore;
	/**
	 * Long-lived like the record store: the enforcement cache and the hit
	 * counters must survive a config reload; only the database handle swaps.
	 */
	private final VelocityNetworkBanStore networkBanStore;
	private final VelocityNetworkPlayerBanStore networkPlayerBanStore;
	private final NetworkModeration networkModeration;
	/** Long-lived too: its detector windows and unflushed hit counters must survive a reload. */
	private final VelocityFirewall firewall;
	private final SseBroadcaster telemetryBroadcaster;
	private final SseBroadcaster playerBroadcaster;
	/**
	 * Both outlive a reload: the observer's counters are the observation window an
	 * operator compares a backend's trace against, and a reload must not zero it.
	 */
	private final VelocityTabBridgeObserver tabBridgeObserver;
	private final VelocityTabListRenderer tabListRenderer;
	private Consumer<VelocityPlayerSessionRegistry.Activity> playerActivityListener;
	/**
	 * Also outlives a reload, for the same reason: an auth repository holds the
	 * handle it was given in a final field, so the handle has to stay the same
	 * object. Only what sits behind it is swapped.
	 */
	private final SwappableDatabase sharedDatabase;
	private final Map<String, Long> recentConnectRequests;

	@Inject
	public LunaCoreVelocityPlugin(ProxyServer proxyServer, @DataDirectory Path dataDirectory) {
		this.proxyServer = proxyServer;
		this.logger = LunaLogger.forLogger(Logger.getLogger("LunaCoreVelocity"), true).scope("CoreVelocity");
		this.dataDirectory = dataDirectory;
		this.httpServerManager = new VelocityHttpServerManager(this.logger);
		this.dependencyManager = new DependencyManager();
		this.recentConnectRequests = new ConcurrentHashMap<>();
		// Sessions and subscribers outlive a config reload: reloading must not reset
		// everyone's session clock or drop the console's open streams.
		this.playerSessionRegistry = new VelocityPlayerSessionRegistry(proxyServer, this.logger);
		// Long-lived like the registry — a reload only swaps its database handle,
		// so no join/chat event is lost while modules restart.
		this.playerRecordStore = new VelocityPlayerRecordStore(proxyServer, this.logger);
		this.networkBanStore = new VelocityNetworkBanStore(this.logger);
		this.networkPlayerBanStore = new VelocityNetworkPlayerBanStore(this.logger);
		this.networkModeration = new NetworkModeration(
			this.logger,
			proxyServer,
			this.playerRecordStore,
			this.networkPlayerBanStore,
			this.networkBanStore
		);
		this.firewall = new VelocityFirewall(this.logger, this.networkBanStore, this.networkModeration);
		// The database handle is built here so it exists before anything can ask for
		// it; the messaging bus cannot be, because it registers a Velocity listener
		// and the plugin has no container yet while Guice is still constructing it.
		// It is built on the first reload instead, and kept from then on.
		this.sharedDatabase = new SwappableDatabase(new NoopDatabase());
		this.telemetryBroadcaster = new SseBroadcaster(this.logger, "telemetry");
		this.playerBroadcaster = new SseBroadcaster(this.logger, "players");
		this.tabBridgeObserver = new VelocityTabBridgeObserver(this.logger);
		this.tabListRenderer = new VelocityTabListRenderer(this.logger);
		// The timeout is a config value, but the registry itself must exist before
		// any config is read, so it starts on the default and reload adjusts it.
		this.backendStatusRegistry = new VelocityBackendStatusRegistry(20_000L, this.logger);

		this.heartbeatSweepExecutor = Executors.newSingleThreadScheduledExecutor(task -> {
			Thread thread = new Thread(task, "luna-heartbeat-timeout-sweep");
			thread.setDaemon(true);
			return thread;
		});
		this.heartbeatSweepExecutor.scheduleAtFixedRate(
			() -> backendStatusRegistry.sweepTimeouts(System.currentTimeMillis()),
			1L,
			1L,
			TimeUnit.SECONDS
		);
	}

	@Subscribe
	public void onProxyInitialize(ProxyInitializeEvent event) {
		ensureDefaults();
		proxyServer.getEventManager().register(this, playerSessionRegistry);
		proxyServer.getEventManager().register(this, playerRecordStore);
		proxyServer.getEventManager().register(this, firewall);
		proxyServer.getEventManager().register(this, networkPlayerBanStore);
		proxyServer.getEventManager().register(this, tabBridgeObserver);
		placeholderModule = new VelocityPlaceholderModule(this, proxyServer, dataDirectory, new LuckPermsService(), logger);
		reloadModules();
		placeholderModule.start();
		startSkinRefreshBridge();
		logger.success("LunaCore (Velocity) đã khởi động thành công.");
	}

	/**
	 * Forward SkinsRestorer skin changes to modded backends, which cannot run
	 * SkinsRestorer's own backend half. Optional: skipped without SkinsRestorer,
	 * and a failure here never stops the core.
	 */
	private void startSkinRefreshBridge() {
		if (!proxyServer.getPluginManager().isLoaded("skinsrestorer")) {
			return;
		}

		try {
			VelocitySkinRefreshBridge bridge = new VelocitySkinRefreshBridge(this, proxyServer, logger, () -> pluginMessagingBus);
			bridge.start();
			skinRefreshStop = bridge::stop;
		} catch (RuntimeException | LinkageError failure) {
			logger.warn("Không thể khởi động cầu nối làm mới skin: " + failure.getMessage());
		}
	}

	@Subscribe
	public void onProxyShutdown(ProxyShutdownEvent event) {
		if (skinRefreshStop != null) {
			skinRefreshStop.run();
			skinRefreshStop = null;
		}

		if (placeholderModule != null) {
			placeholderModule.shutdown();
		}

		telemetryBroadcaster.close();
		playerBroadcaster.close();
		playerRecordStore.shutdown();
		firewall.shutdown();
		networkBanStore.shutdown();
		networkPlayerBanStore.shutdown();
		heartbeatSweepExecutor.shutdownNow();
		backendStatusRegistry.shutdown();
		teardownRuntime();
		shutdownSharedServices();
		unregisterOwnedCommands();
		dependencyManager.clear();
		LunaCoreVelocity.clear();
	}

	public synchronized void reloadModules() {
		Path configPath = dataDirectory.resolve("config.yml");
		Path serversConfigPath = dataDirectory.resolve("servers.yml");
		Map<String, Object> rootConfig = LunaYamlConfig.loadMap(configPath);
		Map<String, Object> selectorRootConfig = LunaYamlConfig.loadMap(serversConfigPath);
		Map<String, Object> loggingConfig = ConfigValues.map(rootConfig, "logging");
		Map<String, Object> pluginMessagingConfig = ConfigValues.map(loggingConfig, "pluginMessaging");
		Map<String, Object> heartbeatTransportLoggingConfig = ConfigValues.map(loggingConfig, "heartbeatTransport");
		Map<String, Object> heartbeatConfig = ConfigValues.map(rootConfig, "heartbeat");
		Map<String, Object> databaseConfig = ConfigValues.map(rootConfig, "database");

		VelocityServerSelectorConfig nextSelectorConfig = VelocityServerSelectorConfig.from(selectorRootConfig);
		runSelectorValidation(selectorRootConfig, nextSelectorConfig);

		boolean pluginMessagingLogsEnabled = ConfigValues.booleanValue(pluginMessagingConfig, "enabled", false);
		boolean heartbeatTransportLogsEnabled = ConfigValues.booleanValue(heartbeatTransportLoggingConfig, "enabled", false);
		long heartbeatTimeoutMillis = Math.max(1000L, ConfigValues.intValue(heartbeatConfig, "timeoutSeconds", 20) * 1000L);
		String forwardingSecret = VelocityForwardingSecretResolver.resolve(dataDirectory, logger.scope("Heartbeat"));
		AmqpMessagingConfig amqpMessagingConfig = AmqpMessagingConfigCodec.fromConfigMap(rootConfig);
		VelocityMoneyFormat moneyFormat = VelocityMoneyFormat.fromConfig(rootConfig);
		LuckPermsService permissionService = new LuckPermsService();
		VelocityPlayerDisplayFormat playerDisplayFormat = VelocityPlayerDisplayFormat.fromConfig(rootConfig, permissionService);

		// The HTTP manager keeps its identity too — luna-auth and luna-pack add
		// their routes to it at their own startup, and a fresh one would serve
		// none of them. Re-registering our own is safe because the router replaces
		// a route rather than shadowing it.
		VelocityHttpServerManager nextHttpServerManager = httpServerManager;
		nextHttpServerManager.stop();
		sharedDatabase.swap(createSharedDatabase(databaseConfig));
		prepareDirectorySchema(sharedDatabase);
		playerRecordStore.attach(sharedDatabase);
		networkBanStore.attach(sharedDatabase);
		firewall.attach(sharedDatabase);
		networkPlayerBanStore.attach(sharedDatabase);
		backendStatusRegistry.updateTimeoutMillis(heartbeatTimeoutMillis);
		ServerDisplayResolver nextServerDisplayResolver = new VelocitySelectorServerDisplayResolver(nextSelectorConfig, backendStatusRegistry);

		RequestAuthorizer authorizer = new RequestAuthorizer(forwardingSecret);
		if (!authorizer.configured()) {
			logger.warn("Chưa có forwarding secret — mọi endpoint HTTP sẽ trả về 401.");
		}

		new VelocityHeartbeatHttpEndpoints(
			logger,
			backendStatusRegistry,
			new VelocityBackendNameResolver(proxyServer),
			nextSelectorConfig,
			amqpMessagingConfig,
			authorizer,
			heartbeatTransportLogsEnabled
		).register(nextHttpServerManager.router());

		VelocityRegistryStream nextRegistryStream = new VelocityRegistryStream(logger, backendStatusRegistry, authorizer);
		nextRegistryStream.register(nextHttpServerManager.router());

		VelocityDashboardHttpEndpoints dashboardEndpoints = new VelocityDashboardHttpEndpoints(
			logger,
			backendStatusRegistry,
			nextSelectorConfig,
			authorizer,
			telemetryBroadcaster
		);
		dashboardEndpoints.register(nextHttpServerManager.router());
		new VelocityRuntimeHttpEndpoints(logger, proxyServer, authorizer).register(nextHttpServerManager.router());

		// The registry survives the reload, so the previous reload's listener would
		// stay subscribed and keep feeding a dead endpoint instance.
		if (dashboardHeartbeatListener != null) {
			backendStatusRegistry.removeHeartbeatListener(dashboardHeartbeatListener);
		}
		dashboardHeartbeatListener = dashboardEndpoints::onHeartbeatEvent;
		backendStatusRegistry.addHeartbeatListener(dashboardHeartbeatListener);

		// Directory routes carry the literal /players/registered prefix, so they must
		// be registered before the live-roster routes: the router matches in
		// registration order and /players/{player} would otherwise swallow them.
		new VelocityPlayerDirectoryHttpEndpoints(
			logger,
			proxyServer,
			playerSessionRegistry,
			playerRecordStore,
			permissionService,
			authorizer
		).register(nextHttpServerManager.router());

		new VelocityFirewallHttpEndpoints(
			logger,
			firewall,
			networkModeration,
			authorizer
		).register(nextHttpServerManager.router());

		new VelocityNetworkBanHttpEndpoints(
			logger,
			networkModeration,
			authorizer
		).register(nextHttpServerManager.router());

		new VelocityPermissionHttpEndpoints(
			logger,
			playerRecordStore,
			authorizer
		).register(nextHttpServerManager.router());

		new VelocitySkinHttpEndpoints(
			logger,
			proxyServer,
			playerRecordStore,
			authorizer
		).register(nextHttpServerManager.router());

		VelocityPlayerHttpEndpoints playerEndpoints = new VelocityPlayerHttpEndpoints(
			logger,
			proxyServer,
			playerSessionRegistry,
			playerRecordStore.chatChannels(),
			authorizer,
			playerBroadcaster
		);
		playerEndpoints.register(nextHttpServerManager.router());

		// Re-registered per reload against the new endpoint instance, so the previous
		// one stops receiving activity and can be collected.
		if (playerActivityListener != null) {
			playerSessionRegistry.removeListener(playerActivityListener);
		}
		playerActivityListener = playerEndpoints::onActivity;
		playerSessionRegistry.addListener(playerActivityListener);
		playerRecordStore.setChatListener(playerEndpoints::onChat);

		new VelocityAdminHttpEndpoints(
			logger,
			proxyServer,
			playerEndpoints,
			playerRecordStore,
			authorizer
		).register(nextHttpServerManager.router());

		new VelocityPlaceholderDebugHttpEndpoints(
			logger,
			proxyServer,
			tabListRenderer,
			tabBridgeObserver,
			authorizer
		).register(nextHttpServerManager.router());

		// Created once and kept: other plugins register their channels on it at
		// their own startup, so a reload reconfigures it rather than replacing it.
		// Only our own handlers are dropped and re-added; anything another plugin
		// registered stays where it is.
		if (pluginMessagingBus == null) {
			pluginMessagingBus = new VelocityPluginMessagingBus(proxyServer, this, logger, pluginMessagingLogsEnabled);
		} else {
			pluginMessagingBus.setLoggingEnabled(pluginMessagingLogsEnabled);
			pluginMessagingBus.unregisterIncomingPluginChannel(this);
		}

		pluginMessagingBus.updateAmqpConfig(amqpMessagingConfig);
		registerMessagingHandlers(pluginMessagingBus);

		teardownRuntime();

		httpServerManager = nextHttpServerManager;
		registryStream = nextRegistryStream;
		serverSelectorConfig = nextSelectorConfig;
		selectorConnectCommand = null;

		dependencyManager.clear();
		dependencyManager.registerSingleton(ProxyServer.class, proxyServer);
		dependencyManager.registerSingleton(LunaLogger.class, logger);
		dependencyManager.registerSingleton(VelocityHttpServerManager.class, httpServerManager);
		dependencyManager.registerSingleton(VelocityPluginMessagingBus.class, pluginMessagingBus);
		dependencyManager.registerSingleton(VelocityServerSelectorConfig.class, serverSelectorConfig);
		dependencyManager.registerSingleton(ServerDisplayResolver.class, nextServerDisplayResolver);
		dependencyManager.registerSingleton(BackendStatusView.class, backendStatusRegistry);
		dependencyManager.registerSingleton(BackendHeartbeatEventEmitter.class, backendStatusRegistry);
		dependencyManager.registerSingleton(VelocityBackendStatusRegistry.class, backendStatusRegistry);
		dependencyManager.registerSingleton(Database.class, sharedDatabase);
		dependencyManager.registerSingleton(VelocityPlayerRecordStore.class, playerRecordStore);
		dependencyManager.registerSingleton(PermissionService.class, permissionService);
		dependencyManager.registerSingleton(VelocityMoneyFormat.class, moneyFormat);
		dependencyManager.registerSingleton(VelocityPlayerDisplayFormat.class, playerDisplayFormat);
		dependencyManager.registerSingleton(VelocityTabListRenderer.class, tabListRenderer);
		dependencyManager.registerSingleton(VelocityPlaceholderModule.class, placeholderModule);
		dependencyManager.registerSingleton(PlaceholderRuntime.class, placeholderModule.runtime());
		dependencyManager.registerSingleton(VelocityTemplateRenderer.class, placeholderModule.templates());
		dependencyManager.registerSingleton(VelocityTabBridgeObserver.class, tabBridgeObserver);
		dependencyManager.registerSingleton(DependencyManager.class, dependencyManager);
		LunaCoreVelocity.set(new LunaCoreVelocityServices(this, proxyServer, logger, moneyFormat, playerDisplayFormat, dependencyManager, httpServerManager, pluginMessagingBus, backendStatusRegistry, backendStatusRegistry, firewall));

		unregisterOwnedCommands();
		registerCommands(serverSelectorConfig);
		placeholderModule.publishCore(backendStatusRegistry, serverSelectorConfig, nextServerDisplayResolver, playerDisplayFormat);
		httpServerManager.startIfEnabled(configPath);
		logger.success("Đã reload LunaCore Velocity: config và modules đã được khởi tạo lại.");
	}

	private void ensureDefaults() {
		Path config = dataDirectory.resolve("config.yml");
		Path servers = dataDirectory.resolve("servers.yml");
		try {
			LunaYamlConfig.ensureFile(config, () -> getClass().getClassLoader().getResourceAsStream("config.yml"));
			migrateConfig(config);
			boolean migrated = migrateServerSelectorConfig(config, servers);
			if (!migrated && !Files.exists(servers)) {
				LunaYamlConfig.ensureFile(servers, () -> getClass().getClassLoader().getResourceAsStream("servers.yml"));
			}
			logger.audit("Đã sẵn sàng tệp cấu hình: " + config + ", " + servers);
		} catch (RuntimeException exception) {
			logger.error("Không thể khởi tạo config.yml mặc định cho LunaCore Velocity.", exception);
		}
	}

	private void migrateConfig(Path configPath) {
		try {
			Map<String, Object> current = new LinkedHashMap<>(LunaYamlConfig.loadMap(configPath));
			int version = ConfigValues.intValue(current, "configVersion", 0);
			boolean changed = false;

			while (version < CURRENT_CONFIG_VERSION) {
				int nextVersion = version + 1;
				switch (nextVersion) {
					case 1 -> migrateConfigV1(current);
					case 2 -> migrateConfigV2(current);
					case 3 -> migrateConfigV3(current);
					case 4 -> migrateConfigV4(current);
					default -> throw new IllegalStateException("Unknown LunaCore Velocity config migration version: " + nextVersion);
				}
				version = nextVersion;
				current.put("configVersion", version);
				changed = true;
				logger.audit("Đã áp dụng LunaCore Velocity config migration v" + version + ".");
			}

			if (!current.containsKey("configVersion")) {
				current.put("configVersion", CURRENT_CONFIG_VERSION);
				changed = true;
			}

			if (changed) {
				LunaYamlConfig.dumpMap(configPath, current);
				logger.success("Đã migrate config.yml theo configVersion=" + CURRENT_CONFIG_VERSION + ".");
			}
		} catch (RuntimeException exception) {
			logger.warn("Không thể migrate config.yml tự động: " + exception.getMessage());
		}
	}

	private void migrateConfigV1(Map<String, Object> rootConfig) {
		ensureDefault(rootConfig, "database.enabled", true);
		ensureDefault(rootConfig, "database.type", "mariadb");
		ensureDefault(rootConfig, "database.host", "127.0.0.1");
		ensureDefault(rootConfig, "database.port", 3306);
		ensureDefault(rootConfig, "database.name", "luna");
		ensureDefault(rootConfig, "database.username", "root");
		ensureDefault(rootConfig, "database.password", "");
		ensureDefault(rootConfig, "database.options.useSSL", false);
		ensureDefault(rootConfig, "database.options.serverTimezone", "UTC");
		ensureDefault(rootConfig, "http.enabled", true);
		ensureDefault(rootConfig, "http.host", "0.0.0.0");
		ensureDefault(rootConfig, "http.port", 32452);
		ensureDefault(rootConfig, "http.pathPrefix", "/api");
		ensureDefault(rootConfig, "heartbeat.timeoutSeconds", 20);
		ensureDefault(rootConfig, "diagnostics.selector.enabled", true);
		ensureDefault(rootConfig, "diagnostics.selector.fail-on-validation-error", true);
		ensureDefault(rootConfig, "diagnostics.selector.unknown-placeholder-as-error", false);
		ensureDefault(rootConfig, "strings.money.currencySymbol", "<#FCF0A0>⛃</#FCF0A0>");
		ensureDefault(rootConfig, "strings.money.grouping", true);
		ensureDefault(rootConfig, "strings.money.format", "<#FFDFD4><b>{amount}</b></#FFDFD4> {symbol}");
		ensureDefault(rootConfig, "strings.user-display-format", "%player_prefix% %displayname%");
		ensureDefault(rootConfig, "logging.ansi", true);
		ensureDefault(rootConfig, "logging.defaultScope", "LunaCoreVelocity");
		ensureDefault(rootConfig, "logging.level", "INFO");
		ensureDefault(rootConfig, "logging.pluginMessaging.enabled", false);
		ensureDefault(rootConfig, "messaging.rabbitmq.enabled", false);
		ensureDefault(rootConfig, "messaging.rabbitmq.uri", "amqp://guest:guest@127.0.0.1:5672/%2F");
		ensureDefault(rootConfig, "messaging.rabbitmq.exchange", "luna.plugin-messaging");
		ensureDefault(rootConfig, "messaging.rabbitmq.proxyQueue", "luna.proxy.messaging");
		ensureDefault(rootConfig, "messaging.rabbitmq.backendQueuePrefix", "luna.backend.");
		ensureDefault(rootConfig, "messaging.rabbitmq.connectionTimeoutMillis", 5000);
		ensureDefault(rootConfig, "messaging.rabbitmq.requestedHeartbeatSeconds", 15);
	}

	private void migrateConfigV2(Map<String, Object> rootConfig) {
		ensureDefault(rootConfig, "logging.heartbeatTransport.enabled", false);
	}

	private void migrateConfigV3(Map<String, Object> rootConfig) {
		ensureDefault(rootConfig, "strings.money.currencySymbol", "<#FCF0A0>⛃</#FCF0A0>");
		ensureDefault(rootConfig, "strings.money.grouping", true);
		ensureDefault(rootConfig, "strings.money.format", "<#FFDFD4><b>{amount}</b></#FFDFD4> {symbol}");
	}

	private void migrateConfigV4(Map<String, Object> rootConfig) {
		ensureDefault(rootConfig, "strings.user-display-format", "%player_prefix% %displayname%");
	}

	private void ensureDefault(Map<String, Object> rootConfig, String path, Object value) {
		if (rootConfig == null || path == null || path.isBlank()) {
			return;
		}

		String[] parts = path.split("\\.");
		Map<String, Object> current = rootConfig;
		for (int index = 0; index < parts.length - 1; index++) {
			String part = parts[index];
			Object next = current.get(part);
			if (next instanceof Map<?, ?> nextMap) {
				current = castMap(nextMap);
				continue;
			}

			Map<String, Object> created = new LinkedHashMap<>();
			current.put(part, created);
			current = created;
		}

		current.putIfAbsent(parts[parts.length - 1], value);
	}

	@SuppressWarnings("unchecked")
	private Map<String, Object> castMap(Map<?, ?> map) {
		return (Map<String, Object>) map;
	}

	private boolean migrateServerSelectorConfig(Path configPath, Path serversPath) {
		Map<String, Object> rootConfig = LunaYamlConfig.loadMap(configPath);
		Map<String, Object> serversConfig = new LinkedHashMap<>(LunaYamlConfig.loadMap(serversPath));

		Map<String, Object> legacySelector = ConfigValues.map(rootConfig, "server-selector");
		Map<String, Object> currentSelector = ConfigValues.map(serversConfig, "server-selector");
		if (legacySelector.isEmpty() || !currentSelector.isEmpty()) {
			return false;
		}

		serversConfig.put("server-selector", deepCopy(legacySelector));
		LunaYamlConfig.dumpMap(serversPath, serversConfig);
		logger.success("Đã migrate server-selector từ config.yml sang servers.yml.");
		return true;
	}

	private Object deepCopy(Object value) {
		if (value instanceof Map<?, ?> map) {
			Map<String, Object> copied = new LinkedHashMap<>();
			for (Map.Entry<?, ?> entry : map.entrySet()) {
				copied.put(String.valueOf(entry.getKey()), deepCopy(entry.getValue()));
			}
			return copied;
		}
		if (value instanceof List<?> list) {
			List<Object> copied = new ArrayList<>();
			for (Object item : list) {
				copied.add(deepCopy(item));
			}
			return copied;
		}
		return value;
	}

	private void registerCommands(VelocityServerSelectorConfig selectorConfig) {
		CommandManager manager = proxyServer.getCommandManager();
		CommandMeta meta = manager.metaBuilder("lunacoreproxy")
			.aliases("lcv", "luna")
			.build();
		VelocityPlaceholderDebugCommand placeholderDebugCommand = new VelocityPlaceholderDebugCommand(proxyServer, tabListRenderer, tabBridgeObserver, placeholderModule);
		manager.register(meta, new LunaCoreVelocityAdminCommand(backendStatusRegistry, this::reloadModules, placeholderDebugCommand));

		// network-wide moderation; registered before the selector so a disabled
		// selector (which returns early below) still leaves them in place
		for (NetworkModerationCommand.Mode mode : NetworkModerationCommand.Mode.values()) {
			CommandMeta moderationMeta = manager.metaBuilder(mode.label).build();
			manager.register(moderationMeta, new NetworkModerationCommand(mode, proxyServer, networkModeration));
		}

		if (!selectorConfig.enabled()) {
			logger.warn("Server selector đang tắt trong cấu hình Velocity.");
			return;
		}

		pluginMessagingBus.registerOutgoing(CoreServerSelectorMessageChannels.OPEN_MENU);
		selectorConnectCommand = new VelocityServerConnectCommand(proxyServer, backendStatusRegistry, pluginMessagingBus, selectorConfig, true);

		try {
			CommandMeta serverMeta = manager.metaBuilder("server").build();
			manager.register(serverMeta, selectorConnectCommand);
			if (selectorConfig.diagnostics().enabled()) {
				logger.audit("Selector diagnostics: /server override mode=OVERRIDDEN");
			}
		} catch (Exception exception) {
			if (selectorConfig.failOnServerOverrideFailure()) {
				throw new IllegalStateException("Không thể override lệnh /server. Dừng khởi động theo cấu hình fail-fast.", exception);
			}
			logger.warn("Không thể override lệnh /server: " + exception.getMessage());
			if (selectorConfig.diagnostics().enabled()) {
				logger.warn("Selector diagnostics: /server override mode=FALLBACK_DISABLED (/connect + /servers vẫn hoạt động).");
			}
		}

		CommandMeta connectMeta = manager.metaBuilder("connect").build();
		manager.register(connectMeta, new VelocityServerConnectCommand(proxyServer, backendStatusRegistry, pluginMessagingBus, selectorConfig, false));

		CommandMeta serversMeta = manager.metaBuilder("servers").build();
		manager.register(serversMeta, new VelocityServersCommand(pluginMessagingBus, selectorConfig));
	}

	private void runSelectorValidation(Map<String, Object> rootConfig, VelocityServerSelectorConfig selectorConfig) {
		VelocityServerSelectorValidationReport report = VelocityServerSelectorValidator.validate(rootConfig, selectorConfig);

		if (report.hasWarnings()) {
			for (String warning : report.warnings()) {
				logger.warn("[SelectorValidation] " + warning);
			}
		}

		if (!report.hasErrors()) {
			if (selectorConfig.diagnostics().enabled()) {
				logger.audit("Selector validation hoàn tất: không có lỗi cấu hình.");
			}
			return;
		}

		for (String error : report.errors()) {
			logger.error("[SelectorValidation] " + error);
		}

		if (selectorConfig.enabled() && selectorConfig.diagnostics().failOnValidationError()) {
			throw new IllegalStateException("Phát hiện lỗi cấu hình server-selector. Dừng khởi động theo diagnostics.fail-on-validation-error=true.");
		}
	}





	// Registry changes used to be announced with a plugin message telling backends
	// to re-publish. That message rides a player's connection, so a backend with
	// nobody on it never got it. The registry stream (/heartbeat/stream) carries
	// the change itself and reaches an empty backend, so nothing announces here.
	private void registerMessagingHandlers(VelocityPluginMessagingBus bus) {
		// `this` rather than the bus's shared default owner: every plugin using the
		// convenience registration shares that owner, so unregistering by it would
		// take everyone else's handlers down with ours.
		bus.registerIncomingPluginChannel(this, CorePlayerMessageChannels.CHAT_RELAY, context -> {
			String message = PluginMessageReader.of(context.payload()).readUtf();
			if (context.source() instanceof ServerConnection serverConnection) {
				serverConnection.getPlayer().sendRichMessage(message);
				return PluginMessageDispatchResult.HANDLED;
			}
			if (context.source() instanceof com.velocitypowered.api.proxy.Player player) {
				player.sendRichMessage(message);
			}
			return PluginMessageDispatchResult.HANDLED;
		});

		bus.registerIncomingPluginChannel(this, CoreServerSelectorMessageChannels.CONNECT_REQUEST, context -> {
			PluginMessageReader reader = PluginMessageReader.of(context.payload());
			String playerIdRaw = reader.readUtf();
			String backendName = reader.readUtf();
			if (selectorConnectCommand == null) {
				return PluginMessageDispatchResult.HANDLED;
			}

			if (isDuplicateConnectRequest(playerIdRaw, backendName)) {
				logger.debug("Selector connect dedupe: bỏ qua request trùng player=" + playerIdRaw + " backend=" + backendName);
				return PluginMessageDispatchResult.HANDLED;
			}

			try {
				java.util.UUID playerId = java.util.UUID.fromString(playerIdRaw);
				proxyServer.getPlayer(playerId).ifPresent(player -> selectorConnectCommand.connectByName(player, backendName));
			} catch (IllegalArgumentException ignored) {
			}

			return PluginMessageDispatchResult.HANDLED;
		});
	}

	private boolean isDuplicateConnectRequest(String playerIdRaw, String backendNameRaw) {
		if (playerIdRaw == null || playerIdRaw.isBlank()) {
			return false;
		}

		String normalizedBackend = backendNameRaw == null ? "" : backendNameRaw.trim().toLowerCase(Locale.ROOT);
		String key = playerIdRaw.trim() + "|" + normalizedBackend;
		long now = System.currentTimeMillis();
		Long previous = recentConnectRequests.put(key, now);

		// one entry per (player, backend) pair is written for the whole uptime of
		// the proxy, so entries past their debounce window have to be dropped
		if (recentConnectRequests.size() > CONNECT_REQUEST_CACHE_LIMIT) {
			recentConnectRequests.values().removeIf(stamp -> now - stamp > CONNECT_REQUEST_DEBOUNCE_MS);
		}

		if (previous == null) {
			return false;
		}

		if (now - previous <= CONNECT_REQUEST_DEBOUNCE_MS) {
			return true;
		}

		return false;
	}

	private void unregisterOwnedCommands() {
		CommandManager manager = proxyServer.getCommandManager();
		for (String alias : List.of("lunacoreproxy", "lcv", "luna", "server", "connect", "servers", "netkick", "netban", "netunban", "netbanip", "netunbanip", "netbans")) {
			try {
				manager.unregister(alias);
			} catch (Exception ignored) {
			}
		}
	}

	private void teardownRuntime() {
		if (registryStream != null) {
			registryStream.close();
			registryStream = null;
		}
		if (httpServerManager != null) {
			httpServerManager.stop();
		}
		// The bus and the database are deliberately left alone: they outlive a
		// reload because other plugins hold them. `shutdownSharedServices` closes
		// them, and only the proxy going down calls that.
		selectorConnectCommand = null;
	}

	/**
	 * Close what a reload keeps alive.
	 *
	 * Only ever right when the proxy itself is going down — calling it on a reload
	 * is what used to leave every dependent plugin holding a closed database and a
	 * bus with no channels.
	 */
	private void shutdownSharedServices() {
		if (pluginMessagingBus != null) {
			pluginMessagingBus.close();
			pluginMessagingBus = null;
		}

		sharedDatabase.close();
	}

	private Database createSharedDatabase(Map<String, Object> databaseConfig) {
		boolean enabled = ConfigValues.booleanValue(databaseConfig, "enabled", false);
		if (!enabled) {
			logger.warn("Database đang tắt trong LunaCore Velocity config. Các plugin phụ thuộc DB sẽ dùng chế độ giới hạn.");
			return new NoopDatabase();
		}

		try {
			String configuredType = ConfigValues.string(databaseConfig, "type", "mariadb").trim().toLowerCase();
			if (!"mariadb".equals(configuredType)) {
				logger.warn("LunaCore Velocity chỉ hỗ trợ database.type=mariadb. Giá trị hiện tại: " + configuredType + ".");
				return new NoopDatabase();
			}

			DatabaseType type = DatabaseType.MARIADB;
			pinMariadbDriver();
			DatabaseConfig config = new DatabaseConfig(
				true,
				type,
				ConfigValues.string(databaseConfig, "host", "127.0.0.1"),
				ConfigValues.intValue(databaseConfig, "port", 3306),
				ConfigValues.string(databaseConfig, "name", "luna.db"),
				ConfigValues.string(databaseConfig, "username", "root"),
				ConfigValues.stringPreserveWhitespace(databaseConfig.get("password"), ""),
				ConfigValues.map(databaseConfig, "options")
			);
			Database database = new JdbcDatabase(config);
			logger.success("LunaCore Velocity đã kết nối database bằng driver " + type.name() + ".");
			return database;
		} catch (Exception exception) {
			logger.error("Không thể kết nối database cho LunaCore Velocity.", exception);
			return new NoopDatabase();
		}
	}

	private void prepareDirectorySchema(Database database) {
		try {
			DatabaseMigrator migrator = new DatabaseMigrator(database, logger.scope("PlayerMigration"));
			PlayerDatabaseMigrations.register(migrator);
			migrator.migrateNamespace(PlayerDatabaseMigrations.NAMESPACE);
		} catch (Exception exception) {
			logger.error("Không thể chuẩn bị schema cho hồ sơ người chơi.", exception);
		}
	}

	private void pinMariadbDriver() {
		// Keep explicit reference so shadow minimize retains MariaDB JDBC driver.
		org.mariadb.jdbc.Driver.class.getName();
	}
}

