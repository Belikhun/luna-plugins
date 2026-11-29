package dev.belikhun.luna.music.api.store;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Who has switched music off (or on, when the default is off). Only departures
 * from the default are stored, so a fresh player needs no entry and changing
 * the default in config moves everybody who never chose.
 */
public final class ListenerPrefs {
	private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();

	private final Path file;
	private final Set<UUID> flipped = ConcurrentHashMap.newKeySet();
	private volatile boolean listeningByDefault;

	public ListenerPrefs(Path file, boolean listeningByDefault) {
		this.file = file;
		this.listeningByDefault = listeningByDefault;
		load();
	}

	public void listeningByDefault(boolean value) {
		this.listeningByDefault = value;
	}

	public boolean listening(UUID player) {
		return flipped.contains(player) != listeningByDefault;
	}

	/** @return whether it changed */
	public synchronized boolean setListening(UUID player, boolean listening) {
		boolean changed = listening != listening(player);

		if (!changed) {
			return false;
		}

		if (listening == listeningByDefault) {
			flipped.remove(player);
		} else {
			flipped.add(player);
		}

		save();
		return true;
	}

	private void load() {
		if (!Files.isRegularFile(file)) {
			return;
		}

		try {
			JsonElement root = JsonParser.parseString(Files.readString(file, StandardCharsets.UTF_8));

			if (!root.isJsonObject() || !root.getAsJsonObject().has("players")) {
				return;
			}

			JsonObject object = root.getAsJsonObject();
			boolean storedDefault = !object.has("default") || object.get("default").getAsBoolean();

			// stored against a different default: those players' real choice is the inverse
			if (storedDefault != listeningByDefault) {
				return;
			}

			for (JsonElement element : object.getAsJsonArray("players")) {
				try {
					flipped.add(UUID.fromString(element.getAsString()));
				} catch (IllegalArgumentException ignored) {
					// a hand-edited line; skip it
				}
			}
		} catch (IOException | RuntimeException ignored) {
			// unreadable prefs fall back to the default for everyone
		}
	}

	private void save() {
		JsonObject root = new JsonObject();
		JsonArray players = new JsonArray();

		for (UUID player : new TreeSet<>(flipped)) {
			players.add(player.toString());
		}

		root.addProperty("default", listeningByDefault);
		root.add("players", players);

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
