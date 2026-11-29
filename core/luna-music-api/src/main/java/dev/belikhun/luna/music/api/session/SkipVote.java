package dev.belikhun.luna.music.api.session;

import java.util.HashSet;
import java.util.Set;
import java.util.UUID;

/**
 * A vote to skip the track that is playing. It belongs to one playback and dies
 * with it, and lapses when nobody votes for a while.
 */
public final class SkipVote {
	public enum Outcome {
		/** Counted; not enough yet. */
		COUNTED,
		/** Already voted for this track. */
		ALREADY,
		/** Enough votes; skip now. */
		PASSED
	}

	public record Result(Outcome outcome, int votes, int required) {
	}

	private final long playbackToken;
	private final Set<UUID> voters = new HashSet<>();
	private long lastVoteAt;

	public SkipVote(long playbackToken) {
		this.playbackToken = playbackToken;
	}

	public long playbackToken() {
		return playbackToken;
	}

	/** Whether the vote has gone quiet for longer than its window. */
	public boolean expired(long nowMillis, long windowSeconds) {
		return !voters.isEmpty() && nowMillis - lastVoteAt > windowSeconds * 1000L;
	}

	/**
	 * @param listeners who can hear this session now; the bar is "more than {@code ratio} of them"
	 */
	public Result vote(UUID voter, Set<UUID> listeners, double ratio, long nowMillis) {
		voters.retainAll(listeners);
		int required = required(listeners.size(), ratio);

		if (!voters.add(voter)) {
			return new Result(Outcome.ALREADY, voters.size(), required);
		}

		lastVoteAt = nowMillis;
		Outcome outcome = voters.size() >= required ? Outcome.PASSED : Outcome.COUNTED;
		return new Result(outcome, voters.size(), required);
	}

	public int votes() {
		return voters.size();
	}

	/** floor(n * ratio) + 1, never more than n and never less than 1. */
	public static int required(int listeners, double ratio) {
		int needed = (int) Math.floor(listeners * ratio) + 1;
		return Math.max(1, Math.min(Math.max(1, listeners), needed));
	}
}
