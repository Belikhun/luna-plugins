package dev.belikhun.luna.music.api.model;

import java.time.Instant;
import java.util.UUID;

/**
 * A track somebody asked for, as it waits in a queue or plays.
 *
 * @param id this request's own identity; two requests of one song are two entries
 */
public record TrackRequest(UUID id, Track track, Requester requester, Instant requestedAt) {
	public static TrackRequest of(Track track, Requester requester) {
		return new TrackRequest(UUID.randomUUID(), track, requester, Instant.now());
	}

	public boolean requestedBy(Requester other) {
		if (other == null) {
			return false;
		}

		return requester.turnKey().equals(other.turnKey());
	}
}
