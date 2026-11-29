package dev.belikhun.luna.music.api.audio;

import dev.belikhun.luna.music.api.MusicConfig;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.TimeUnit;

/**
 * ffmpeg turning one input into 20 ms frames of 48 kHz mono PCM.
 *
 * A reader thread fills a small bounded queue and blocks when it is full, which
 * blocks ffmpeg on its pipe in turn: decoding runs a few seconds ahead of
 * playback and never further, so a paused track holds no more than that in
 * memory and a skipped one wastes no more than that in work.
 *
 * Live input is a second process, yt-dlp writing the stream to its stdout,
 * copied into ffmpeg's stdin on a thread of its own.
 */
public final class PcmDecoder implements AutoCloseable {
	/** Three seconds of frames ahead of the pump. */
	private static final int BUFFER_FRAMES = 150;

	private static final int FRAME_BYTES = AudioFrames.FRAME_SAMPLES * 2;

	private static final int STDERR_KEEP = 4096;

	private final Process ffmpeg;
	private final Process upstream;
	private final BlockingQueue<short[]> frames;
	private final ByteArrayOutputStream stderr;
	private final Thread reader;

	private volatile boolean ended;
	private volatile boolean closed;
	private volatile long decodedFrames;

	private PcmDecoder(Process ffmpeg, Process upstream) {
		this.ffmpeg = ffmpeg;
		this.upstream = upstream;
		this.frames = new ArrayBlockingQueue<>(BUFFER_FRAMES);
		this.stderr = new ByteArrayOutputStream();
		drainStderr(ffmpeg.getErrorStream(), "ffmpeg-err");

		if (upstream != null) {
			drainStderr(upstream.getErrorStream(), "yt-dlp-err");
			pipe(upstream.getInputStream(), ffmpeg.getOutputStream());
		}

		this.reader = new Thread(this::readLoop, "luna-music-decoder");
		this.reader.setDaemon(true);
		this.reader.start();
	}

	/** Decode a file on disk. */
	public static PcmDecoder file(MusicConfig config, String path) throws IOException {
		Process ffmpeg = new ProcessBuilder(command(config, path)).start();
		ffmpeg.getOutputStream().close();
		return new PcmDecoder(ffmpeg, null);
	}

	/** Decode what an upstream command writes to its stdout. */
	public static PcmDecoder stream(MusicConfig config, List<String> upstreamCommand) throws IOException {
		Process upstream = new ProcessBuilder(upstreamCommand).start();
		upstream.getOutputStream().close();

		try {
			Process ffmpeg = new ProcessBuilder(command(config, "pipe:0")).start();
			return new PcmDecoder(ffmpeg, upstream);
		} catch (IOException exception) {
			upstream.destroyForcibly();
			throw exception;
		}
	}

	private static List<String> command(MusicConfig config, String input) {
		List<String> command = new ArrayList<>(List.of(
			config.ffmpeg(),
			"-nostdin",
			"-hide_banner",
			"-loglevel", "error",
			"-i", input,
			"-vn", "-sn", "-dn",
			"-map", "0:a:0"
		));

		if (!config.audioFilter().isBlank()) {
			command.add("-af");
			command.add(config.audioFilter());
		}

		command.addAll(List.of(
			"-ac", "1",
			"-ar", Integer.toString(AudioFrames.SAMPLE_RATE),
			"-f", "s16le",
			"pipe:1"
		));
		return command;
	}

	/**
	 * The next frame, or null when none is decoded yet (an underrun) or the input
	 * is over; {@link #finished()} tells the two apart.
	 */
	public short[] poll() {
		return frames.poll();
	}

	/** Whether the input has ended and every frame of it has been taken. */
	public boolean finished() {
		return ended && frames.isEmpty();
	}

	/** Whether any audio came out at all: an input that ends with none is a failure. */
	public boolean producedAudio() {
		return decodedFrames > 0;
	}

	/** Whether a few frames are buffered, i.e. starting playback now would not stutter. */
	public boolean primed() {
		return frames.size() >= 10 || ended;
	}

	/** The last line ffmpeg or yt-dlp wrote to stderr; what explains a failure. */
	public String reason() {
		String text;

		synchronized (stderr) {
			text = stderr.toString(StandardCharsets.UTF_8).strip();
		}

		String[] lines = text.split("\\R");
		String last = lines.length == 0 ? "" : lines[lines.length - 1].strip();

		if (last.startsWith("ERROR: ")) {
			last = last.substring(7);
		}

		return last.isEmpty() ? "không đọc được âm thanh" : last;
	}

	@Override
	public void close() {
		if (closed) {
			return;
		}

		closed = true;
		reader.interrupt();
		kill(ffmpeg);

		if (upstream != null) {
			kill(upstream);
		}

		frames.clear();
	}

	private void readLoop() {
		byte[] bytes = new byte[FRAME_BYTES];

		try (InputStream input = ffmpeg.getInputStream()) {
			while (!closed) {
				int filled = 0;

				while (filled < FRAME_BYTES) {
					int read = input.read(bytes, filled, FRAME_BYTES - filled);

					if (read < 0) {
						break;
					}

					filled += read;
				}

				if (filled == 0) {
					break;
				}

				short[] frame = new short[AudioFrames.FRAME_SAMPLES];

				// little-endian s16; a short last frame stays zero-padded
				for (int sample = 0; sample < filled / 2; sample++) {
					int low = bytes[sample * 2] & 0xFF;
					int high = bytes[sample * 2 + 1];
					frame[sample] = (short) ((high << 8) | low);
				}

				while (!closed && !frames.offer(frame, 100, TimeUnit.MILLISECONDS)) {
					// full: playback is behind or paused, which is the backpressure working
				}

				decodedFrames++;

				if (filled < FRAME_BYTES) {
					break;
				}
			}
		} catch (IOException ignored) {
			// the process died or was closed; whatever was decoded still plays
		} catch (InterruptedException ignored) {
			Thread.currentThread().interrupt();
		} finally {
			ended = true;
		}
	}

	private void drainStderr(InputStream input, String name) {
		Thread thread = new Thread(() -> {
			byte[] buffer = new byte[2048];

			try (input) {
				while (true) {
					int read = input.read(buffer);

					if (read < 0) {
						break;
					}

					synchronized (stderr) {
						stderr.write(buffer, 0, read);

						if (stderr.size() > STDERR_KEEP * 2) {
							byte[] all = stderr.toByteArray();
							stderr.reset();
							stderr.write(all, all.length - STDERR_KEEP, STDERR_KEEP);
						}
					}
				}
			} catch (IOException ignored) {
				// process gone
			}
		}, "luna-music-" + name);

		thread.setDaemon(true);
		thread.start();
	}

	private void pipe(InputStream from, OutputStream to) {
		Thread thread = new Thread(() -> {
			byte[] buffer = new byte[16 * 1024];

			try (from; to) {
				while (!closed) {
					int read = from.read(buffer);

					if (read < 0) {
						break;
					}

					to.write(buffer, 0, read);
				}
			} catch (IOException ignored) {
				// either side closed; ffmpeg sees the end of its input either way
			}
		}, "luna-music-pipe");

		thread.setDaemon(true);
		thread.start();
	}

	private static void kill(Process process) {
		process.descendants().forEach(ProcessHandle::destroyForcibly);
		process.destroyForcibly();
	}
}
