package dev.belikhun.luna.modsync.api.net;

import dev.belikhun.luna.modsync.api.crypto.Hashes;
import dev.belikhun.luna.modsync.api.format.ManifestFile;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Downloads release documents and stages file content, each file checked against
 * its sha512 before it counts. Only origins the caller allows are contacted, and
 * redirects are not followed, so a manifest cannot send a client anywhere else.
 */
public final class Downloader {
	/** Receives progress while files are staged. */
	public interface Listener {
		/**
		 * @param done    bytes staged so far
		 * @param total   bytes to stage
		 * @param current path of a file in progress
		 */
		void progress(long done, long total, String current);
	}

	private static final int PARALLEL = 4;
	private static final Duration TIMEOUT = Duration.ofSeconds(30);

	private final HttpClient http;
	private final Set<String> origins;
	private final String userAgent;
	private final Map<String, String> bearers;

	/**
	 * @param origins   allowed {@code scheme://host[:port]} values
	 * @param userAgent sent with every request
	 */
	public Downloader(Set<String> origins, String userAgent) {
		this(origins, userAgent, Map.of());
	}

	/**
	 * @param origins   allowed {@code scheme://host[:port]} values
	 * @param userAgent sent with every request
	 * @param bearers   origin to the key sent to it; no other origin ever sees a key
	 */
	public Downloader(Set<String> origins, String userAgent, Map<String, String> bearers) {
		this.bearers = Map.copyOf(bearers);
		this.http = HttpClient.newBuilder()
			.connectTimeout(TIMEOUT)
			.followRedirects(HttpClient.Redirect.NEVER)
			.build();
		this.origins = Set.copyOf(origins);
		this.userAgent = userAgent;
	}

	/**
	 * The origin of a URL, as {@link #Downloader} takes them.
	 *
	 * @param url any URL
	 * @return {@code scheme://host[:port]}
	 */
	public static String origin(String url) {
		URI uri = URI.create(url);
		String port = uri.getPort() < 0
			? ""
			: ":" + uri.getPort();

		return uri.getScheme() + "://" + uri.getHost() + port;
	}

	/**
	 * Fetches a small document.
	 *
	 * @param url      the URL
	 * @param maxBytes refuse anything larger
	 * @return the body, or null on 404
	 * @throws IOException on any other failure
	 */
	public byte[] fetch(String url, int maxBytes) throws IOException {
		HttpResponse<InputStream> response = open(url, 0);

		try (InputStream body = response.body()) {
			if (response.statusCode() == 404) {
				return null;
			}

			if (response.statusCode() != 200) {
				throw new IOException("HTTP " + response.statusCode() + " from " + url);
			}

			byte[] data = body.readNBytes(maxBytes + 1);

			if (data.length > maxBytes) {
				throw new IOException(url + " is larger than " + maxBytes + " bytes");
			}

			return data;
		}
	}

	/**
	 * Stages files under a directory, named by their hash. A file already staged and
	 * intact is not fetched again, and a partial one resumes where it stopped.
	 *
	 * @param files     what to stage
	 * @param staging   the staging directory
	 * @param listener  progress, called from download threads
	 * @param cancelled set to stop early
	 * @throws IOException when a file cannot be fetched from any of its sources
	 */
	public void stage(List<ManifestFile> files, Path staging, Listener listener, AtomicBoolean cancelled) throws IOException {
		Files.createDirectories(staging);

		// one download per distinct content: two paths may ship the same bytes
		Map<String, ManifestFile> unique = new LinkedHashMap<>();

		for (ManifestFile file : files) {
			unique.putIfAbsent(file.sha512(), file);
		}

		long total = 0;

		for (ManifestFile file : unique.values()) {
			total += file.size();
		}

		AtomicLong done = new AtomicLong();
		long totalBytes = total;
		Listener ordered = monotonic(listener);
		ExecutorService pool = Executors.newFixedThreadPool(PARALLEL, runnable -> {
			Thread thread = new Thread(runnable, "luna-modsync-download");

			thread.setDaemon(true);

			return thread;
		});
		List<Future<?>> futures = new ArrayList<>();

		try {
			for (ManifestFile file : unique.values()) {
				futures.add(pool.submit(() -> {
					stageOne(file, staging, done, totalBytes, ordered, cancelled);

					return null;
				}));
			}

			for (Future<?> future : futures) {
				future.get();
			}
		} catch (ExecutionException e) {
			cancelled.set(true);

			Throwable cause = e.getCause();

			if (cause instanceof IOException io) {
				throw io;
			}

			throw new IOException(cause);
		} catch (InterruptedException e) {
			cancelled.set(true);
			Thread.currentThread().interrupt();

			throw new IOException("interrupted");
		} finally {
			pool.shutdownNow();
		}
	}

	// workers add to the counter and report outside any lock, so reports arrive out of
	// order; a bar that jumps backwards reads as a failure, so only forward moves pass
	private static Listener monotonic(Listener listener) {
		long[] shown = { -1 };

		return (done, total, current) -> {
			synchronized (shown) {
				if (done <= shown[0]) {
					return;
				}

				shown[0] = done;
				listener.progress(done, total, current);
			}
		};
	}

	private void stageOne(ManifestFile file, Path staging, AtomicLong done, long total, Listener listener, AtomicBoolean cancelled) throws IOException {
		Path target = staging.resolve(file.sha512());

		if (Files.isRegularFile(target) && Files.size(target) == file.size() && file.sha512().equals(Hashes.sha512(target))) {
			listener.progress(done.addAndGet(file.size()), total, file.path());

			return;
		}

		IOException last = null;

		for (String url : file.sources()) {
			if (cancelled.get()) {
				throw new IOException("cancelled");
			}

			try {
				download(url, file, target, done, total, listener, cancelled);

				return;
			} catch (IOException e) {
				last = e;
			}
		}

		throw last == null
			? new IOException("no source for " + file.path())
			: new IOException(file.path() + ": " + last.getMessage(), last);
	}

	private void download(String url, ManifestFile file, Path target, AtomicLong done, long total, Listener listener, AtomicBoolean cancelled) throws IOException {
		Path part = target.resolveSibling(target.getFileName() + ".part");
		long have = Files.isRegularFile(part)
			? Files.size(part)
			: 0;

		if (have > file.size()) {
			Files.delete(part);
			have = 0;
		}

		HttpResponse<InputStream> response = open(url, have);
		int status = response.statusCode();
		boolean resumed = status == 206 && have > 0;

		try (InputStream body = response.body()) {
			if (status != 200 && status != 206) {
				throw new IOException("HTTP " + status + " from " + url);
			}

			if (!resumed) {
				have = 0;
			}

			done.addAndGet(have);

			StandardOpenOption mode = resumed
				? StandardOpenOption.APPEND
				: StandardOpenOption.TRUNCATE_EXISTING;
			long written = have;
			byte[] buffer = new byte[1 << 16];

			try (OutputStream out = Files.newOutputStream(part, StandardOpenOption.CREATE, StandardOpenOption.WRITE, mode)) {
				while (true) {
					if (cancelled.get()) {
						throw new IOException("cancelled");
					}

					int read = body.read(buffer);

					if (read < 0) {
						break;
					}

					written += read;

					if (written > file.size()) {
						throw new IOException("longer than the manifest says");
					}

					out.write(buffer, 0, read);
					listener.progress(done.addAndGet(read), total, file.path());
				}
			}
		} catch (IOException e) {
			// what was counted for this file comes off again, so a retry does not overshoot
			done.addAndGet(-(Files.isRegularFile(part) ? Files.size(part) : 0));

			throw e;
		}

		String actual = Hashes.sha512(part);

		if (!actual.equals(file.sha512())) {
			done.addAndGet(-Files.size(part));
			Files.delete(part);

			throw new IOException("content does not match its hash");
		}

		Files.move(part, target, StandardCopyOption.REPLACE_EXISTING);
	}

	private HttpResponse<InputStream> open(String url, long from) throws IOException {
		String origin;

		try {
			origin = origin(url);
		} catch (IllegalArgumentException e) {
			throw new IOException("not a URL: " + url);
		}

		if (!origins.contains(origin)) {
			throw new IOException(origin + " is not a host this pack may download from");
		}

		HttpRequest.Builder request = HttpRequest.newBuilder(URI.create(url))
			.timeout(Duration.ofMinutes(10))
			.header("User-Agent", userAgent)
			.GET();

		if (from > 0) {
			request.header("Range", "bytes=" + from + "-");
		}

		String bearer = bearers.get(origin);

		if (bearer != null && !bearer.isBlank()) {
			request.header("Authorization", "Bearer " + bearer);
		}

		try {
			return http.send(request.build(), HttpResponse.BodyHandlers.ofInputStream());
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();

			throw new IOException("interrupted");
		}
	}

	/**
	 * Verifies a downloaded stream's hash without staging it; for tests and tools.
	 *
	 * @param data   bytes
	 * @param sha512 expected hash
	 * @return true when they match
	 */
	public static boolean matches(byte[] data, String sha512) {
		MessageDigest digest = Hashes.sha512();

		return Hashes.hex(digest.digest(data)).equals(sha512);
	}
}
