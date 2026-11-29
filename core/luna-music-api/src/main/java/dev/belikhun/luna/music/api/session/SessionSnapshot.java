package dev.belikhun.luna.music.api.session;

import dev.belikhun.luna.music.api.model.TrackRequest;

import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * A session as a screen sees it at one moment; plain data, safe on any thread.
 *
 * @param current what is playing, or loading; null when idle
 * @param listeners who hears this session now
 */
public record SessionSnapshot(
	SessionKey key,
	String label,
	State state,
	TrackRequest current,
	long elapsedSeconds,
	List<TrackRequest> queue,
	Set<UUID> listeners,
	int volume,
	int votes,
	int votesRequired
) {
	public enum State {
		IDLE,
		LOADING,
		PLAYING,
		PAUSED
	}

	public boolean active() {
		return state != State.IDLE;
	}
}
