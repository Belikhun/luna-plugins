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

	/** The id autoplay's picks carry, so they have a turn, a name and no owner. */
	public static final UUID AUTOPLAY_ID = new UUID(0L, 0x6175746f706c6179L);

	public static Requester console() {
		return new Requester(null, "Console", true);
	}

	/** Who asked for a track nobody asked for. */
	public static Requester autoplay(String name) {
		return new Requester(AUTOPLAY_ID, name, false);
	}

	public boolean isAutoplay() {
		return AUTOPLAY_ID.equals(id);
	}

	public boolean isConsole() {
		return id == null;
	}

	/** The fair queue's notion of "the same person": console requests share one turn. */
	public String turnKey() {
		return id == null ? CONSOLE_KEY : id.toString();
	}
}
