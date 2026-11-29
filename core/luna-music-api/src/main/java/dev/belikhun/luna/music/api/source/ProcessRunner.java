package dev.belikhun.luna.music.api.source;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.TimeUnit;

/**
 * Runs a tool to completion and hands back what it printed.
 *
 * Both streams are drained on their own threads while the process runs: a
 * yt-dlp JSON dump is easily larger than a pipe's buffer, and a child blocked
 * writing to a full pipe never exits, so reading only after {@code waitFor}
 * would turn every big answer into a timeout.
 */
public final class ProcessRunner {
	/** stderr is kept for the error message only; its tail is what names the problem. */
	private static final int STDERR_KEEP = 4096;

	private ProcessRunner() {
	}

	/**
	 * @param exitCode -1 when the process was killed for running too long
	 */
	public record Result(int exitCode, String stdout, String stderr) {
		public boolean ok() {
			return exitCode == 0;
		}

		/** The last meaningful line of stderr, which is where yt-dlp and ffmpeg say what went wrong. */
		public String reason() {
			String[] lines = stderr.strip().split("\\R");

			for (int index = lines.length - 1; index >= 0; index--) {
				String line = lines[index].strip();

				if (!line.isEmpty()) {
					return line.startsWith("ERROR: ") ? line.substring(7) : line;
				}
			}

			return exitCode < 0 ? "quá thời gian chờ" : "mã thoát " + exitCode;
		}
	}

	/**
	 * Run a command and wait for it.
	 *
	 * @throws IOException when the executable cannot be started at all, e.g. it is not installed
	 */
	public static Result run(List<String> command, long timeoutSeconds) throws IOException, InterruptedException {
		Process process = new ProcessBuilder(command).start();
		process.getOutputStream().close();

		ByteArrayOutputStream stdout = new ByteArrayOutputStream();
		ByteArrayOutputStream stderr = new ByteArrayOutputStream();
		Thread outReader = drain(process.getInputStream(), stdout, Integer.MAX_VALUE, "stdout");
		Thread errReader = drain(process.getErrorStream(), stderr, STDERR_KEEP, "stderr");

		boolean finished;

		try {
			finished = process.waitFor(timeoutSeconds, TimeUnit.SECONDS);
		} catch (InterruptedException exception) {
			// a skipped or cancelled request: the child must not outlive it
			kill(process);
			throw exception;
		}

		if (!finished) {
			kill(process);
		}

		outReader.join(2000);
		errReader.join(2000);

		int exitCode = finished ? process.exitValue() : -1;
		return new Result(
			exitCode,
			stdout.toString(StandardCharsets.UTF_8),
			stderr.toString(StandardCharsets.UTF_8)
		);
	}

	static void kill(Process process) {
		process.descendants().forEach(ProcessHandle::destroyForcibly);
		process.destroyForcibly();
	}

	/**
	 * Copy a stream into a buffer on a daemon thread, keeping only the last
	 * {@code keep} bytes once it grows past that.
	 */
	static Thread drain(InputStream input, ByteArrayOutputStream sink, int keep, String name) {
		Thread thread = new Thread(() -> {
			byte[] buffer = new byte[8192];

			try (input) {
				while (true) {
					int read = input.read(buffer);

					if (read < 0) {
						break;
					}

					synchronized (sink) {
						sink.write(buffer, 0, read);

						if (sink.size() > keep * 2L) {
							byte[] all = sink.toByteArray();
							sink.reset();
							sink.write(all, all.length - keep, keep);
						}
					}
				}
			} catch (IOException ignored) {
				// the process is gone; whatever arrived is all there is
			}
		}, "luna-music-" + name);

		thread.setDaemon(true);
		thread.start();
		return thread;
	}
}
