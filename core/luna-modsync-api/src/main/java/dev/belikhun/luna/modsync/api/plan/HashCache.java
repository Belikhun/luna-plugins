package dev.belikhun.luna.modsync.api.plan;

import dev.belikhun.luna.modsync.api.crypto.Hashes;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Remembers each file's hash by its size and modification time, so checking a pack
 * of two hundred mods on every join reads metadata rather than a gigabyte. Kept as
 * tab-separated text so the Patcher could read it without a JSON library.
 */
public final class HashCache {
	private record Entry(long size, long modified, String sha512) {
	}

	private final Path file;
	private final Map<String, Entry> entries = new HashMap<>();
	private boolean dirty;

	private HashCache(Path file) {
		this.file = file;
	}

	/**
	 * Loads a cache file, or starts an empty one when it is missing or unreadable.
	 *
	 * @param file the cache file; null for a cache that is never saved
	 * @return the cache
	 */
	public static HashCache load(Path file) {
		HashCache cache = new HashCache(file);

		if (file == null || !Files.exists(file)) {
			return cache;
		}

		try {
			List<String> lines = Files.readAllLines(file, StandardCharsets.UTF_8);

			for (String line : lines) {
				String[] parts = line.split("\t", 4);

				if (parts.length == 4 && Hashes.isSha512(parts[3])) {
					cache.entries.put(parts[0], new Entry(Long.parseLong(parts[1]), Long.parseLong(parts[2]), parts[3]));
				}
			}
		} catch (IOException | NumberFormatException e) {
			cache.entries.clear();
		}

		return cache;
	}

	/**
	 * The hash of a file, read from the cache when its size and time are unchanged.
	 *
	 * @param key  the path the entry is kept under
	 * @param path the file
	 * @return lower-case sha512, or null when there is no regular file there
	 * @throws IOException when the file cannot be read
	 */
	public String hash(String key, Path path) throws IOException {
		if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) {
			return null;
		}

		BasicFileAttributes attributes = Files.readAttributes(path, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
		long size = attributes.size();
		long modified = attributes.lastModifiedTime().toMillis();
		Entry entry = entries.get(key);

		if (entry != null && entry.size() == size && entry.modified() == modified) {
			return entry.sha512();
		}

		String sha512 = Hashes.sha512(path);

		entries.put(key, new Entry(size, modified, sha512));
		dirty = true;

		return sha512;
	}

	/**
	 * Writes the cache back when anything changed.
	 *
	 * @throws IOException when it cannot be written
	 */
	public void save() throws IOException {
		if (file == null || !dirty) {
			return;
		}

		StringBuilder out = new StringBuilder();

		for (Map.Entry<String, Entry> entry : entries.entrySet()) {
			Entry value = entry.getValue();

			out.append(entry.getKey()).append('\t')
				.append(value.size()).append('\t')
				.append(value.modified()).append('\t')
				.append(value.sha512()).append('\n');
		}

		Files.createDirectories(file.toAbsolutePath().getParent());

		Path temp = file.resolveSibling(file.getFileName() + ".tmp");

		Files.writeString(temp, out, StandardCharsets.UTF_8);
		Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING);
		dirty = false;
	}
}
