package dev.belikhun.luna.music.api;

import dev.belikhun.luna.music.api.model.Requester;
import dev.belikhun.luna.music.api.model.TrackRequest;
import dev.belikhun.luna.music.api.session.SessionKey;
import dev.belikhun.luna.music.api.session.SessionSnapshot;

/**
 * What the engine tells the platform, so it can tell players. Every method is
 * called on the engine's control thread; a platform hops to its own main
 * thread before touching the game.
 */
public interface MusicListener {
	default void queued(SessionKey session, TrackRequest request, int position) {
	}

	default void trackStarted(SessionSnapshot session, TrackRequest request) {
	}

	default void trackFailed(SessionKey session, TrackRequest request, String reason) {
	}

	default void trackSkipped(SessionKey session, TrackRequest request, Requester by, boolean byVote) {
	}

	default void trackRemoved(SessionKey session, TrackRequest request, Requester by) {
	}

	default void voteCounted(SessionKey session, TrackRequest request, Requester voter, int votes, int required) {
	}

	/** The track that just started has synced lyrics. */
	default void lyricsFound(SessionKey session, TrackRequest request, dev.belikhun.luna.music.api.lyrics.Lyrics lyrics) {
	}

	/** A listener liked what plays. */
	default void trackLiked(SessionKey session, TrackRequest request, java.util.UUID player, String name) {
	}

	default void sessionStopped(SessionKey session, Requester by) {
	}

	/** The queue ran dry. */
	default void sessionIdle(SessionKey session) {
	}
}
