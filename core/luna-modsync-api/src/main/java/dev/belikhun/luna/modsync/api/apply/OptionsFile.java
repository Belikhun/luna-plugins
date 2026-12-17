package dev.belikhun.luna.modsync.api.apply;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * {@code options.txt}, merged rather than replaced: the pack sets the keys it
 * enforces, and every other line the player has stays as it was, in its place.
 * The Patcher runs this outside the game, so it uses nothing but the JDK.
 */
public final class OptionsFile {
	private OptionsFile() {
	}

	/**
	 * Reads the {@code key:value} pairs of an options file.
	 *
	 * @param file the file; a missing one reads as empty
	 * @return the pairs in file order
	 * @throws IOException when it cannot be read
	 */
	public static Map<String, String> read(Path file) throws IOException {
		Map<String, String> values = new LinkedHashMap<>();

		if (!Files.exists(file)) {
			return values;
		}

		for (String line : Files.readAllLines(file, StandardCharsets.UTF_8)) {
			int colon = line.indexOf(':');

			if (colon > 0) {
				values.put(line.substring(0, colon), line.substring(colon + 1));
			}
		}

		return values;
	}

	/**
	 * Which enforced options the file does not already hold.
	 *
	 * @param file     the options file
	 * @param enforced the pack's options
	 * @return the keys that differ, with their wanted values
	 * @throws IOException when it cannot be read
	 */
	public static Map<String, String> pending(Path file, Map<String, String> enforced) throws IOException {
		Map<String, String> current = read(file);
		Map<String, String> pending = new LinkedHashMap<>();

		for (Map.Entry<String, String> entry : enforced.entrySet()) {
			if (!entry.getValue().equals(current.get(entry.getKey()))) {
				pending.put(entry.getKey(), entry.getValue());
			}
		}

		return pending;
	}

	/**
	 * Sets keys in an options file, keeping every other line and its order. Keys the
	 * file does not have are appended. A game that has never run has no options file
	 * yet; one with only these keys is fine, since the game fills in the rest.
	 *
	 * @param file   the options file
	 * @param values keys to set
	 * @throws IOException when it cannot be written
	 */
	public static void merge(Path file, Map<String, String> values) throws IOException {
		if (values.isEmpty()) {
			return;
		}

		List<String> lines = Files.exists(file)
			? new ArrayList<>(Files.readAllLines(file, StandardCharsets.UTF_8))
			: new ArrayList<>();
		Map<String, String> remaining = new LinkedHashMap<>(values);

		for (int i = 0; i < lines.size(); i++) {
			String line = lines.get(i);
			int colon = line.indexOf(':');

			if (colon <= 0) {
				continue;
			}

			String key = line.substring(0, colon);

			if (remaining.containsKey(key)) {
				lines.set(i, key + ":" + remaining.remove(key));
			}
		}

		for (Map.Entry<String, String> entry : remaining.entrySet()) {
			lines.add(entry.getKey() + ":" + entry.getValue());
		}

		Path temp = file.resolveSibling(file.getFileName() + ".luna-modsync.tmp");

		Files.write(temp, lines, StandardCharsets.UTF_8);
		Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING);
	}
}
