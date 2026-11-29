package dev.belikhun.luna.music.api.model;

/**
 * @param request the track the skip was about, null when nothing plays
 */
public record SkipResult(Outcome outcome, TrackRequest request, int votes, int required) {
	public enum Outcome {
		NOTHING_PLAYING,
		SKIPPED,
		VOTED,
		ALREADY_VOTED,
		/** Only someone who hears the session may vote on it. */
		NOT_LISTENING
	}

	public static SkipResult of(Outcome outcome, TrackRequest request) {
		return new SkipResult(outcome, request, 0, 0);
	}
}
