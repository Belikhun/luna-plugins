package dev.belikhun.luna.music.api.store;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * The field of view each player said their game is set to, for those who
 * said. The client never reports it, so the in-world lyrics assume the
 * config's value for everybody else.
 */
public final class ViewPrefs {
	private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();

	private final Path file;
	private final Map<UUID, Integer> fov = new ConcurrentHashMap<>();

	public ViewPrefs(Path file) {
		this.file = file;
		load();
	}

	/** The FOV a player set, in degrees; 0 when they never did. */
	public int fov(UUID player) {
		return fov.getOrDefault(player, 0);
	}

	/**
	 * @param degrees the player's FOV; 0 or less forgets it
	 * @return whether it changed
	 */
	public synchronized boolean setFov(UUID player, int degrees) {
		Integer before = degrees > 0 ? fov.put(player, degrees) : fov.remove(player);
		boolean changed = degrees > 0 ? before == null || before != degrees : before != null;

		if (changed) {
			save();
		}

		return changed;
	}

	private void load() {
		if (!Files.isRegularFile(file)) {
			return;
		}

		try {
			JsonElement root = JsonParser.parseString(Files.readString(file, StandardCharsets.UTF_8));

			if (!root.isJsonObject() || !root.getAsJsonObject().has("fov")) {
				return;
			}

			for (Map.Entry<String, JsonElement> entry : root.getAsJsonObject().getAsJsonObject("fov").entrySet()) {
				try {
					int degrees = entry.getValue().getAsInt();

					if (degrees > 0) {
						fov.put(UUID.fromString(entry.getKey()), degrees);
					}
				} catch (RuntimeException ignored) {
					// a hand-edited line; skip it
				}
			}
		} catch (IOException | RuntimeException ignored) {
			// unreadable prefs fall back to the default for everyone
		}
	}

	private void save() {
		JsonObject root = new JsonObject();
		JsonObject players = new JsonObject();
		Map<String, Integer> sorted = new TreeMap<>();

		for (Map.Entry<UUID, Integer> entry : fov.entrySet()) {
			sorted.put(entry.getKey().toString(), entry.getValue());
		}

		for (Map.Entry<String, Integer> entry : sorted.entrySet()) {
			players.addProperty(entry.getKey(), entry.getValue());
		}

		root.add("fov", players);

		try {
			Files.createDirectories(file.getParent());
			Path temp = file.resolveSibling(file.getFileName() + ".tmp");
			Files.writeString(temp, GSON.toJson(root), StandardCharsets.UTF_8);
			Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
		} catch (IOException ignored) {
			// kept in memory; the next change tries again
		}
	}
}
