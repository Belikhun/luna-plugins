package dev.belikhun.luna.music.api.session;

import dev.belikhun.luna.music.api.lyrics.Lyrics;
import dev.belikhun.luna.music.api.model.TrackRequest;

import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * A session as a screen sees it at one moment; plain data, safe on any thread.
 *
 * @param current what is playing, or loading; null when idle
 * @param listeners who hears this session now
 * @param lyricsMillis the position on the lyrics' clock: elapsed time with the offset applied
 * @param lyrics the playing track's lyrics, null when it has none (or they are still being fetched)
 * @param level how loud the music is right now, 0 to 1
 * @param beats a counter that goes up on every detected beat
 * @param beatStrength how hard the last beat hit, 0 to 1
 * @param autoplay whether the session picks something itself when its queue runs dry
 */
public record SessionSnapshot(
	SessionKey key,
	String label,
	State state,
	TrackRequest current,
	long elapsedSeconds,
	List<TrackRequest> queue,
	Set<UUID> listeners,
	int volume,
	int votes,
	int votesRequired,
	long lyricsMillis,
	Lyrics lyrics,
	float level,
	int beats,
	float beatStrength,
	boolean autoplay
) {
	public enum State {
		IDLE,
		LOADING,
		PLAYING,
		PAUSED
	}

	public boolean active() {
		return state != State.IDLE;
	}
}
