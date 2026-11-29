package dev.belikhun.luna.music.api.source;

/**
 * A source refused or failed. The message is the source's own reason, shown to
 * the player as is, so it stays one line.
 */
public final class SourceException extends Exception {
	public enum Kind {
		/** Nothing playable behind the input. */
		NOT_FOUND,
		/** The input names a playlist. */
		PLAYLIST,
		/** The tool is missing, timed out or broke. */
		FAILED
	}

	private final Kind kind;

	public SourceException(Kind kind, String message) {
		super(message);
		this.kind = kind;
	}

	public Kind kind() {
		return kind;
	}
}
