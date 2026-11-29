package dev.belikhun.luna.music.api.model;

public record RemoveResult(Outcome outcome, TrackRequest request) {
	public enum Outcome {
		REMOVED,
		NOT_FOUND,
		/** Somebody else's request, and the remover is no admin. */
		NOT_YOURS
	}
}
