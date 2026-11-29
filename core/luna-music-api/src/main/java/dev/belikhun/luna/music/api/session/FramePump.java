package dev.belikhun.luna.music.api.session;

import dev.belikhun.luna.music.api.audio.AudioFrames;
import dev.belikhun.luna.music.api.voice.SessionChannel;

import java.util.Collection;
import java.util.concurrent.locks.LockSupport;
import java.util.function.BiConsumer;
import java.util.function.Supplier;

/**
 * The 20 ms clock every session plays on.
 *
 * One thread for all sessions, scheduled against {@link System#nanoTime()}
 * rather than by sleeping 20 ms after each tick, so the rate does not drift by
 * however long a tick took. After a stall (a GC pause, a suspended VM) it skips
 * ahead instead of bursting the missed frames out back to back: a client's
 * jitter buffer drops a burst anyway, and a burst also plays the next
 * seconds of the song at once.
 */
public final class FramePump implements AutoCloseable {
	/** Behind by more than this, catch up by skipping, not by bursting. */
	private static final long MAX_LAG_NANOS = 10 * AudioFrames.FRAME_NANOS;

	private final Supplier<Collection<MusicSession>> sessions;
	private final BiConsumer<MusicSession, Playback> ended;
	private final long maxLiveFrames;
	private final Thread thread;
	private volatile boolean running = true;

	/**
	 * @param ended called on the pump thread, once per playback, when it runs out
	 * @param maxLiveSeconds a live stream is ended after this long; 0 for never
	 */
	public FramePump(Supplier<Collection<MusicSession>> sessions, BiConsumer<MusicSession, Playback> ended, long maxLiveSeconds) {
		this.sessions = sessions;
		this.ended = ended;
		this.maxLiveFrames = maxLiveSeconds * 1000L / AudioFrames.FRAME_MILLIS;
		this.thread = new Thread(this::run, "luna-music-pump");
		this.thread.setDaemon(true);
		this.thread.setPriority(Thread.MAX_PRIORITY);
		this.thread.start();
	}

	private void run() {
		long next = System.nanoTime();

		while (running) {
			long now = System.nanoTime();

			if (now < next) {
				LockSupport.parkNanos(next - now);
				continue;
			}

			if (now - next > MAX_LAG_NANOS) {
				next = now;
			}

			next += AudioFrames.FRAME_NANOS;

			for (MusicSession session : sessions.get()) {
				try {
					tick(session);
				} catch (RuntimeException exception) {
					// one broken session must not silence every other one
				}
			}
		}
	}

	private void tick(MusicSession session) {
		Playback playback = session.playback();

		if (playback == null) {
			return;
		}

		short[] frame = session.nextFrame();

		if (frame == null) {
			if (playback.decoder().finished() && playback.markEnded()) {
				ended.accept(session, playback);
			}

			return;
		}

		SessionChannel channel = session.channel();

		if (channel != null) {
			channel.send(frame);
		}

		boolean tooLong = playback.request().track().live()
			&& maxLiveFrames > 0
			&& playback.elapsedSeconds() * 1000L / AudioFrames.FRAME_MILLIS >= maxLiveFrames;

		if (tooLong && playback.markEnded()) {
			ended.accept(session, playback);
		}
	}

	@Override
	public void close() {
		running = false;
		LockSupport.unpark(thread);
	}
}
