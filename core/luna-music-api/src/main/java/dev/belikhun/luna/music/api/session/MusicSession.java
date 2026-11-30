package dev.belikhun.luna.music.api.session;

import dev.belikhun.luna.music.api.audio.AudioFrames;
import dev.belikhun.luna.music.api.audio.AudioMeter;
import dev.belikhun.luna.music.api.audio.PcmDecoder;
import dev.belikhun.luna.music.api.model.Track;
import dev.belikhun.luna.music.api.model.TrackRequest;
import dev.belikhun.luna.music.api.voice.SessionChannel;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Set;
import java.util.UUID;

/**
 * One player: the server radio, or a voice group's own.
 *
 * Every field that changes the session's course (what plays, what loads, the
 * vote) is written only on the engine's control thread. The pump and the
 * screens read the volatile ones; that is the whole of the concurrency story.
 */
public final class MusicSession {
	private final SessionKey key;
	private final FairQueue queue = new FairQueue();
	private final AudioMeter meter = new AudioMeter();

	private volatile String label;
	private volatile Playback playback;
	private volatile TrackRequest loading;
	private volatile long loadingToken;
	private volatile boolean paused;
	private volatile int volume;
	private volatile Set<UUID> listeners = Set.of();
	private volatile SessionChannel channel;
	private volatile SkipVote vote;
	private TrackRequest standbyRequest;
	private long standbyToken;
	private PcmDecoder standbyDecoder;
	private long idleSinceMillis;
	private volatile boolean autoplay;
	private boolean autoplayHalted;
	private long autoplayToken;
	private Track lastAsked;
	private Track lastStarted;
	private String radioSeed;
	private final Deque<Track> radio = new ArrayDeque<>();
	private final Deque<String> recent = new ArrayDeque<>();

	public MusicSession(SessionKey key, String label, int volume, boolean autoplay) {
		this.key = key;
		this.label = label;
		this.volume = volume;
		this.autoplay = autoplay;
		this.idleSinceMillis = System.currentTimeMillis();
	}

	public SessionKey key() {
		return key;
	}

	public FairQueue queue() {
		return queue;
	}

	public String label() {
		return label;
	}

	public void label(String label) {
		this.label = label;
	}

	public Playback playback() {
		return playback;
	}

	public void playback(Playback playback) {
		this.playback = playback;
	}

	public TrackRequest loading() {
		return loading;
	}

	public long loadingToken() {
		return loadingToken;
	}

	public void loading(TrackRequest request, long token) {
		this.loading = request;
		this.loadingToken = token;
	}

	public boolean paused() {
		return paused;
	}

	public void paused(boolean paused) {
		this.paused = paused;
	}

	public int volume() {
		return volume;
	}

	public void volume(int volume) {
		this.volume = volume;
	}

	public Set<UUID> listeners() {
		return listeners;
	}

	public void listeners(Set<UUID> listeners) {
		this.listeners = Set.copyOf(listeners);
	}

	public SessionChannel channel() {
		return channel;
	}

	public void channel(SessionChannel channel) {
		this.channel = channel;
	}

	public SkipVote vote() {
		return vote;
	}

	public void vote(SkipVote vote) {
		this.vote = vote;
	}

	/**
	 * The next track's decoder, opened and primed while the current one plays,
	 * so the handover costs a frame instead of an ffmpeg start-up. Control
	 * thread only.
	 */
	public TrackRequest standbyRequest() {
		return standbyRequest;
	}

	public long standbyToken() {
		return standbyToken;
	}

	public PcmDecoder standbyDecoder() {
		return standbyDecoder;
	}

	public void standby(TrackRequest request, long token, PcmDecoder decoder) {
		this.standbyRequest = request;
		this.standbyToken = token;
		this.standbyDecoder = decoder;
	}

	public AudioMeter meter() {
		return meter;
	}

	public long idleSinceMillis() {
		return idleSinceMillis;
	}

	public void markIdle(long nowMillis) {
		this.idleSinceMillis = nowMillis;
	}

	// ----- autoplay; control thread only, except the flag itself -----

	public boolean autoplay() {
		return autoplay;
	}

	public void autoplay(boolean autoplay) {
		this.autoplay = autoplay;
	}

	/** Set by a stop, cleared by the next real request: a stopped session stays quiet. */
	public boolean autoplayHalted() {
		return autoplayHalted;
	}

	public void autoplayHalted(boolean halted) {
		this.autoplayHalted = halted;
	}

	/** Non-zero while a recommendation lookup runs; a new value orphans the old lookup. */
	public long autoplayToken() {
		return autoplayToken;
	}

	public void autoplayToken(long token) {
		this.autoplayToken = token;
	}

	/** The last track a person asked for: what autoplay's picks stay close to. */
	public Track lastAsked() {
		return lastAsked;
	}

	public void lastAsked(Track track) {
		this.lastAsked = track;
	}

	/** The key of the track {@link #radio()} was fetched for. */
	public String radioSeed() {
		return radioSeed;
	}

	public void radioSeed(String seed) {
		this.radioSeed = seed;
	}

	/** Recommendations not yet played, best first. */
	public Deque<Track> radio() {
		return radio;
	}

	/** Recently started track keys, so autoplay does not circle back to them. */
	public boolean playedRecently(String trackKey) {
		return recent.contains(trackKey);
	}

	/** The track that started most recently, whoever asked for it. */
	public Track lastStarted() {
		return lastStarted;
	}

	public void played(Track track, int remember) {
		lastStarted = track;
		recent.remove(track.key());
		recent.addLast(track.key());

		while (recent.size() > remember) {
			recent.removeFirst();
		}
	}

	/** Whether something is playing or about to; what decides who hears this session. */
	public boolean active() {
		return playback != null || loading != null;
	}

	/** One frame for the pump: the next decoded frame, or null for "send nothing this tick". */
	short[] nextFrame() {
		Playback current = playback;

		if (current == null || paused) {
			return null;
		}

		short[] frame = current.decoder().poll();

		if (frame == null) {
			return null;
		}

		current.advance();
		// measured before the volume: visuals follow the music, not the slider
		meter.process(frame);
		AudioFrames.gain(frame, volume);
		return frame;
	}

	public SessionSnapshot snapshot(double skipRatio) {
		Playback current = playback;
		TrackRequest pending = loading;
		SkipVote currentVote = vote;
		SessionSnapshot.State state;

		if (current != null) {
			state = paused ? SessionSnapshot.State.PAUSED : SessionSnapshot.State.PLAYING;
		} else if (pending != null) {
			state = SessionSnapshot.State.LOADING;
		} else {
			state = SessionSnapshot.State.IDLE;
		}

		Set<UUID> heard = listeners;
		int votes = currentVote != null && current != null && currentVote.playbackToken() == current.token()
			? currentVote.votes()
			: 0;

		return new SessionSnapshot(
			key,
			label,
			state,
			current != null ? current.request() : pending,
			current != null ? current.elapsedSeconds() : 0,
			queue.ordered(),
			heard,
			volume,
			votes,
			SkipVote.required(heard.size(), skipRatio),
			current != null ? current.elapsedMillis() + current.lyricsOffsetMillis() : 0,
			current != null ? current.lyrics() : null,
			state == SessionSnapshot.State.PLAYING ? meter.level() : 0f,
			meter.beats(),
			meter.beatStrength(),
			autoplay
		);
	}
}
