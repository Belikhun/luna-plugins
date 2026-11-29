package dev.belikhun.luna.music.api.model;

import java.util.UUID;

/**
 * Who is asking.
 *
 * @param id the player, or null for the server console
 * @param name shown next to their requests
 * @param admin skips limits, may skip and remove anything, may pause and stop
 */
public record Requester(UUID id, String name, boolean admin) {
	private static final String CONSOLE_KEY = "console";

	public static Requester console() {
		return new Requester(null, "Console", true);
	}

	public boolean isConsole() {
		return id == null;
	}

	/** The fair queue's notion of "the same person": console requests share one turn. */
	public String turnKey() {
		return id == null ? CONSOLE_KEY : id.toString();
	}
}
