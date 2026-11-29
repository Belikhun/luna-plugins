package dev.belikhun.luna.music.api.model;

import dev.belikhun.luna.music.api.session.SessionKey;

/**
 * What became of a play request. Exactly one of these per request; the platform
 * turns the outcome into a message.
 *
 * @param position 1-based place in the queue once queued, 0 when it starts playing at once
 * @param detail the source's own reason for a failure, or the limit that was hit
 *               (seconds of cooldown left, the maximum length) as text
 */
public record RequestResult(Outcome outcome, SessionKey session, TrackRequest request, int position, String detail) {
	public enum Outcome {
		/** Queued; {@link #position()} says where. */
		QUEUED,
		/** Nothing matched the search, or the URL holds nothing playable. */
		NOT_FOUND,
		/** Longer than the configured maximum. */
		TOO_LONG,
		/** A live stream, and live streams are switched off. */
		LIVE_DISABLED,
		/** A playlist URL; requests are one track each. */
		PLAYLIST,
		/** The requester already has the maximum number of tracks waiting. */
		PENDING_LIMIT,
		/** Asked again too soon. */
		COOLDOWN,
		/** The same track is already playing or waiting in this session. */
		DUPLICATE,
		/** The queue is full. */
		QUEUE_FULL,
		/** The source failed; {@link #detail()} carries its reason. */
		FAILED
	}

	public static RequestResult of(Outcome outcome, SessionKey session, String detail) {
		return new RequestResult(outcome, session, null, 0, detail == null ? "" : detail);
	}

	public static RequestResult queued(SessionKey session, TrackRequest request, int position) {
		return new RequestResult(Outcome.QUEUED, session, request, position, "");
	}
}
