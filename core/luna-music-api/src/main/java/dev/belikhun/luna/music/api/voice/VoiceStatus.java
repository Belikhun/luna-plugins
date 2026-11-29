package dev.belikhun.luna.music.api.voice;

/** Why a player can or cannot hear music, in the order worth telling them. */
public enum VoiceStatus {
	/** Voice chat is not running on this server. */
	NO_SERVER,
	/** The player has no voice chat mod. */
	NOT_INSTALLED,
	/** Installed but not connected to the voice server. */
	NOT_CONNECTED,
	/** Connected, but the player switched voice chat off. */
	DISABLED,
	OK
}
