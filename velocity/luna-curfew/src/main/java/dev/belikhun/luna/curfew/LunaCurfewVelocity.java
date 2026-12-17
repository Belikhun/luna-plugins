package dev.belikhun.luna.curfew;

import com.google.inject.Inject;
import com.velocitypowered.api.event.Subscribe;
import com.velocitypowered.api.event.proxy.ProxyInitializeEvent;
import com.velocitypowered.api.event.proxy.ProxyShutdownEvent;
import com.velocitypowered.api.plugin.Plugin;
import com.velocitypowered.api.plugin.annotation.DataDirectory;
import com.velocitypowered.api.proxy.ProxyServer;
import org.slf4j.Logger;

import java.nio.file.Path;

/**
 * A bedtime for chosen accounts, enforced at the proxy: Mèo Béo tells them to
 * wrap up, disconnects them after a grace period and keeps them out until
 * morning. Everything is configured in plugins/luna-curfew/curfew.yml.
 */
@Plugin(
	id = "luna-curfew",
	name = "LunaCurfew",
	version = "1.0.0",
	description = "Bedtime for chosen accounts, enforced by the proxy with Mèo Béo's messages.",
	authors = {"belikhun"}
)
public final class LunaCurfewVelocity {
	private final ProxyServer proxy;
	private final Logger logger;
	private final Path dataDirectory;
	private Curfew curfew;

	@Inject
	public LunaCurfewVelocity(ProxyServer proxy, Logger logger, @DataDirectory Path dataDirectory) {
		this.proxy = proxy;
		this.logger = logger;
		this.dataDirectory = dataDirectory;
	}

	@Subscribe
	public void onProxyInitialize(ProxyInitializeEvent event) {
		curfew = new Curfew(this, proxy, logger, dataDirectory);
		proxy.getEventManager().register(this, curfew);
		curfew.start();
	}

	@Subscribe
	public void onProxyShutdown(ProxyShutdownEvent event) {
		if (curfew != null) {
			curfew.shutdown();
		}
	}
}
