package dev.belikhun.luna.music.api.session;

import dev.belikhun.luna.music.api.audio.AudioFrames;
import dev.belikhun.luna.music.api.audio.PcmDecoder;
import dev.belikhun.luna.music.api.lyrics.Lyrics;
import dev.belikhun.luna.music.api.model.TrackRequest;

import java.util.concurrent.atomic.AtomicBoolean;

/**
 * One track as it plays: the request, its decoder and how far it has got.
 *
 * The token is what makes late news harmless. Every event about a playback
 * (it ended, a vote passed) names its token, and the session only acts on it
 * while that token is still the one playing, so a skip racing the natural end
 * of the same track cannot advance the queue twice.
 */
public final class Playback {
	private final long token;
	private final TrackRequest request;
	private final PcmDecoder decoder;
	private final AtomicBoolean ended = new AtomicBoolean();
	private volatile long frames;
	private volatile Lyrics lyrics;
	private volatile long lyricsOffsetMillis;

	public Playback(long token, TrackRequest request, PcmDecoder decoder) {
		this.token = token;
		this.request = request;
		this.decoder = decoder;
	}

	public long token() {
		return token;
	}

	public TrackRequest request() {
		return request;
	}

	public PcmDecoder decoder() {
		return decoder;
	}

	/** Called by the pump thread only. */
	void advance() {
		frames++;
	}

	public long elapsedSeconds() {
		return frames * AudioFrames.FRAME_MILLIS / 1000L;
	}

	/** Exact position: every frame sent is 20 ms, so pauses and stalls cannot skew it. */
	public long elapsedMillis() {
		return frames * AudioFrames.FRAME_MILLIS;
	}

	/** Null until found, and for good when the track has none. */
	public Lyrics lyrics() {
		return lyrics;
	}

	public void lyrics(Lyrics lyrics) {
		this.lyrics = lyrics;
	}

	/** Shift applied to the lyrics' clock, for an upload whose timing is off. Positive shows lines later. */
	public long lyricsOffsetMillis() {
		return lyricsOffsetMillis;
	}

	public void lyricsOffsetMillis(long offset) {
		this.lyricsOffsetMillis = offset;
	}

	/** True exactly once: whoever wins reports the end. */
	boolean markEnded() {
		return ended.compareAndSet(false, true);
	}
}
