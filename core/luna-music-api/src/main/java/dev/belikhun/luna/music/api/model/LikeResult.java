package dev.belikhun.luna.music.api.model;

/**
 * How liking (or unliking) what plays went.
 *
 * @param track what was playing, null when nothing was
 */
public record LikeResult(Outcome outcome, Track track) {
	public enum Outcome {
		LIKED,
		ALREADY_LIKED,
		UNLIKED,
		NOT_LIKED,
		FULL,
		NOTHING_PLAYING
	}
}
