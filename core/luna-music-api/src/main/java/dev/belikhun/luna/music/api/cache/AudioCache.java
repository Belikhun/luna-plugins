package dev.belikhun.luna.music.api.cache;

import dev.belikhun.luna.music.api.MusicConfig;
import dev.belikhun.luna.music.api.model.Track;
import dev.belikhun.luna.music.api.source.SourceException;
import dev.belikhun.luna.music.api.source.YtDlp;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;
import java.util.stream.Stream;

/**
 * Downloaded audio, kept between plays and capped by size.
 *
 * Downloading before playing is StreamBot's lesson: a site's streaming URL is
 * throttled and expires, and a stalled CDN mid-song starves the pump, while a
 * local file decodes at disk speed and knows its own length. The cost, a few
 * seconds before the first track, is hidden by prefetching the next one while
 * the current one plays.
 *
 * A file is named by a hash of the track key, so the cache needs no index: a
 * lookup is a directory listing for that stem. A file is dropped once nobody
 * has played it for the configured number of days, and the least recently used
 * go first when the folder outgrows its size cap; every use refreshes the clock.
 */
public final class AudioCache {
	private final MusicConfig config;
	private final YtDlp ytDlp;
	private final Executor executor;
	private final Map<String, CompletableFuture<Path>> inFlight;

	public AudioCache(MusicConfig config, YtDlp ytDlp, Executor executor) {
		this.config = config;
		this.ytDlp = ytDlp;
		this.executor = executor;
		this.inFlight = new ConcurrentHashMap<>();
	}

	/**
	 * The track's file, downloading it if it is not cached yet. Two callers asking
	 * for the same track while it downloads share one download.
	 *
	 * Fails with a {@link SourceException} inside the {@link CompletionException}.
	 */
	public CompletableFuture<Path> fetch(Track track) {
		if (track.local()) {
			return CompletableFuture.completedFuture(Path.of(track.url()));
		}

		String stem = stem(track);
		Path cached = find(stem);

		if (cached != null) {
			touch(cached);
			return CompletableFuture.completedFuture(cached);
		}

		return inFlight.computeIfAbsent(stem, ignored -> CompletableFuture
			.supplyAsync(() -> download(track, stem), executor)
			.whenComplete((path, error) -> inFlight.remove(stem)));
	}

	/** Whether the track is already on disk, i.e. would start without a download. */
	public boolean has(Track track) {
		return track.local() || find(stem(track)) != null;
	}

	/**
	 * Delete files nobody has played for longer than the maximum age, then the
	 * least recently used ones until the cache fits its size cap. Playing a
	 * track refreshes its file, so "age" is time since last use, not since download.
	 *
	 * @param keep files that must survive whatever their age: playing now, or next
	 */
	public void evict(Set<Path> keep) {
		sweep(config.cacheDirectory(), config.cacheMaxAgeSeconds(), config.cacheMaxBytes(), keep);
	}

	/** The same sweep for any flat folder of cached files. */
	public static void sweep(Path directory, long maxAgeSeconds, long maxBytes, Set<Path> keep) {
		if (!Files.isDirectory(directory)) {
			return;
		}

		long oldest = System.currentTimeMillis() - maxAgeSeconds * 1000L;

		try (Stream<Path> listing = Files.list(directory)) {
			List<Path> files = listing.filter(Files::isRegularFile)
				.sorted(Comparator.comparing(AudioCache::modified))
				.toList();
			long total = 0;

			for (Path file : files) {
				total += size(file);
			}

			for (Path file : files) {
				boolean expired = modified(file).toMillis() < oldest;

				if (!expired && total <= maxBytes) {
					break;
				}

				if (keep.contains(file)) {
					continue;
				}

				long bytes = size(file);

				try {
					Files.deleteIfExists(file);
					total -= bytes;
				} catch (IOException ignored) {
					// held open somewhere; the next sweep gets it
				}
			}
		} catch (IOException ignored) {
			// a cache that cannot be listed cannot be trimmed either; nothing is lost
		}
	}

	private Path download(Track track, String stem) {
		try {
			Files.createDirectories(config.cacheDirectory());
			Path path = ytDlp.download(track, config.cacheDirectory(), stem);

			if (!Files.isRegularFile(path)) {
				throw new SourceException(SourceException.Kind.FAILED, "không thấy tệp đã tải");
			}

			return path;
		} catch (SourceException exception) {
			throw new CompletionException(exception);
		} catch (IOException exception) {
			throw new CompletionException(new SourceException(SourceException.Kind.FAILED, "không ghi được bộ nhớ đệm"));
		} catch (InterruptedException exception) {
			Thread.currentThread().interrupt();
			throw new CompletionException(new SourceException(SourceException.Kind.FAILED, "đã huỷ"));
		}
	}

	private Path find(String stem) {
		Path directory = config.cacheDirectory();

		if (!Files.isDirectory(directory)) {
			return null;
		}

		try (Stream<Path> listing = Files.list(directory)) {
			return listing
				.filter(path -> path.getFileName().toString().startsWith(stem + "."))
				// a download that died halfway leaves these; never play one
				.filter(path -> !path.getFileName().toString().endsWith(".part"))
				.filter(path -> !path.getFileName().toString().endsWith(".ytdl"))
				.filter(Files::isRegularFile)
				.findFirst()
				.orElse(null);
		} catch (IOException exception) {
			return null;
		}
	}

	/** The cache file name, without extension, a track is stored under. */
	public static String stem(Track track) {
		try {
			MessageDigest digest = MessageDigest.getInstance("SHA-256");
			byte[] hash = digest.digest(track.key().getBytes(StandardCharsets.UTF_8));
			return HexFormat.of().formatHex(hash, 0, 12);
		} catch (NoSuchAlgorithmException exception) {
			throw new IllegalStateException(exception);
		}
	}

	private static void touch(Path path) {
		try {
			Files.setLastModifiedTime(path, FileTime.fromMillis(System.currentTimeMillis()));
		} catch (IOException ignored) {
			// only eviction order suffers
		}
	}

	private static FileTime modified(Path path) {
		try {
			return Files.getLastModifiedTime(path);
		} catch (IOException exception) {
			return FileTime.fromMillis(0);
		}
	}

	private static long size(Path path) {
		try {
			return Files.size(path);
		} catch (IOException exception) {
			return 0;
		}
	}
}
