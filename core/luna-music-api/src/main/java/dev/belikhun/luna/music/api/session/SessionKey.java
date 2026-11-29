package dev.belikhun.luna.music.api.session;

import java.util.UUID;

/**
 * Which player a request goes to: the server's radio, or one voice-chat group's own.
 *
 * @param group the Simple Voice Chat group id, null for the server radio
 */
public record SessionKey(UUID group) {
	public static final SessionKey SERVER = new SessionKey(null);

	public static SessionKey group(UUID group) {
		return new SessionKey(group);
	}

	public boolean isServer() {
		return group == null;
	}
}
