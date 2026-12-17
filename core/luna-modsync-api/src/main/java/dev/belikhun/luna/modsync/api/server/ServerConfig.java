package dev.belikhun.luna.modsync.api.server;

import dev.belikhun.luna.modsync.api.format.FormatException;
import dev.belikhun.luna.modsync.api.format.ModsyncJson;

import java.nio.charset.StandardCharsets;
import java.util.Locale;

/**
 * The server's own settings, in {@code modsync/server.json}: where releases go and
 * what the gate does. The token is a secret; the file is the server's alone.
 *
 * @param base     file host root
 * @param token    write token for the pack's namespace
 * @param gate     {@code off}, {@code warn} or {@code enforce}
 * @param modrinth link files Modrinth hosts instead of uploading them
 */
public record ServerConfig(String base, String token, String gate, Boolean modrinth) {
	/** The network's file host. */
	public static final String DEFAULT_BASE = "https://dl.mc.belikhun.dev";

	/** What the gate does with a client that lacks the mod or is behind. */
	public enum Gate {
		/** Nothing: the mod only offers updates. */
		OFF,

		/** Let them in and tell them in chat. */
		WARN,

		/** Disconnect them, naming the page that explains what to do. */
		ENFORCE
	}

	/**
	 * The settings a new pack starts with: the gate warns, so turning the mod on
	 * never locks out the people playing that day.
	 *
	 * @return defaults
	 */
	public static ServerConfig defaults() {
		return new ServerConfig(DEFAULT_BASE, "", "warn", true);
	}

	/**
	 * Reads the settings.
	 *
	 * @param data UTF-8 JSON
	 * @return the settings
	 * @throws FormatException when the gate is not a known mode
	 */
	public static ServerConfig read(byte[] data) {
		ServerConfig config = ModsyncJson.gson().fromJson(new String(data, StandardCharsets.UTF_8), ServerConfig.class);

		if (config == null) {
			throw new FormatException("server.json is empty");
		}

		config.gateMode();

		return config;
	}

	/**
	 * The gate mode.
	 *
	 * @return the mode, {@link Gate#WARN} when unset
	 */
	public Gate gateMode() {
		if (gate == null || gate.isBlank()) {
			return Gate.WARN;
		}

		try {
			return Gate.valueOf(gate.trim().toUpperCase(Locale.ROOT));
		} catch (IllegalArgumentException e) {
			throw new FormatException("server.json: gate must be off, warn or enforce");
		}
	}

	/**
	 * The host root, falling back to the network's.
	 *
	 * @return the base URL without a trailing slash
	 */
	public String baseUrl() {
		String value = base == null || base.isBlank()
			? DEFAULT_BASE
			: base.trim();

		return value.endsWith("/")
			? value.substring(0, value.length() - 1)
			: value;
	}

	/**
	 * The upload token: the file's, or {@code MODSYNC_DL_TOKEN} from the environment when
	 * the file leaves it empty. luna sources an instance's environment into its start
	 * script, so the token can live in luna's secret store instead of this file.
	 *
	 * @return the token, empty when there is none
	 */
	public String uploadToken() {
		if (token != null && !token.isBlank()) {
			return token.trim();
		}

		String fromEnvironment = System.getenv("MODSYNC_DL_TOKEN");

		return fromEnvironment == null
			? ""
			: fromEnvironment.trim();
	}

	/**
	 * The same settings with another gate mode.
	 *
	 * @param mode the mode
	 * @return a copy
	 */
	public ServerConfig withGate(Gate mode) {
		return new ServerConfig(base, token, mode.name().toLowerCase(Locale.ROOT), modrinth);
	}

	/**
	 * Whether Modrinth lookups are on.
	 *
	 * @return true unless turned off
	 */
	public boolean useModrinth() {
		return modrinth == null || modrinth;
	}
}
