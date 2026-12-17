package dev.belikhun.luna.modsync.api.format;

/**
 * A document that does not follow the modsync format: a missing field, a bad hash,
 * a path outside what a pack may touch. The message names the field.
 */
public final class FormatException extends RuntimeException {
	/**
	 * @param message what is wrong, naming the field
	 */
	public FormatException(String message) {
		super(message);
	}
}
