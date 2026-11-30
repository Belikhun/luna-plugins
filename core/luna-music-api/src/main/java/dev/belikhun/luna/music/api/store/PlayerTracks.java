package dev.belikhun.luna.music.api.store;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.belikhun.luna.music.api.model.Track;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * One list of tracks per player, newest first, one file per player in a
 * directory: their favorites ({@code favorites/}) and what they have heard
 * ({@code history/}). The whole track is kept, not just its URL, so an entry
 * goes back into a queue without asking yt-dlp about it again.
 */
public final class PlayerTracks {
	private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();

	public enum Outcome {
		ADDED,
		ALREADY,
		FULL
	}

	public record Entry(Track track, Instant at) {
	}

	private final Path directory;
	private final Map<UUID, List<Entry>> loaded = new ConcurrentHashMap<>();
	private volatile int limit;

	public PlayerTracks(Path directory, int limit) {
		this.directory = directory;
		this.limit = limit;
	}

	public void limit(int limit) {
		this.limit = limit;
	}

	public int limit() {
		return limit;
	}

	/** Newest first. */
	public List<Entry> list(UUID player) {
		List<Entry> entries = entries(player);

		synchronized (entries) {
			return List.copyOf(entries);
		}
	}

	public boolean contains(UUID player, String trackKey) {
		List<Entry> entries = entries(player);

		synchronized (entries) {
			return indexOf(entries, trackKey) >= 0;
		}
	}

	public Outcome add(UUID player, Track track) {
		List<Entry> entries = entries(player);

		synchronized (entries) {
			if (indexOf(entries, track.key()) >= 0) {
				return Outcome.ALREADY;
			}

			if (entries.size() >= limit) {
				return Outcome.FULL;
			}

			entries.add(0, new Entry(track, Instant.now()));
			save(player, entries);
			return Outcome.ADDED;
		}
	}

	/**
	 * Put a track on top, for a history: an entry already there moves up, and
	 * the oldest fall off past the limit.
	 */
	public void push(UUID player, Track track) {
		List<Entry> entries = entries(player);

		synchronized (entries) {
			int index = indexOf(entries, track.key());

			if (index >= 0) {
				entries.remove(index);
			}

			entries.add(0, new Entry(track, Instant.now()));

			while (entries.size() > limit) {
				entries.remove(entries.size() - 1);
			}

			save(player, entries);
		}
	}

	/** A short id for an entry, safe inside a chat click command. */
	public static String idOf(String trackKey) {
		return Integer.toHexString(trackKey.hashCode() & 0x7fffffff);
	}

	/**
	 * Find an entry by its place in {@link #list} (1-based) or by {@link #idOf}.
	 */
	public Entry find(UUID player, String target) {
		List<Entry> entries = list(player);
		String wanted = target == null ? "" : target.strip();

		try {
			int position = Integer.parseInt(wanted);

			if (position >= 1 && position <= entries.size() && wanted.length() < 4) {
				return entries.get(position - 1);
			}
		} catch (NumberFormatException ignored) {
			// not a position; try it as an id
		}

		for (Entry entry : entries) {
			if (idOf(entry.track().key()).equals(wanted)) {
				return entry;
			}
		}

		return null;
	}

	/** @return the removed entry, or null when it was not there */
	public Entry remove(UUID player, String trackKey) {
		List<Entry> entries = entries(player);

		synchronized (entries) {
			int index = indexOf(entries, trackKey);

			if (index < 0) {
				return null;
			}

			Entry removed = entries.remove(index);
			save(player, entries);
			return removed;
		}
	}

	private static int indexOf(List<Entry> entries, String trackKey) {
		for (int index = 0; index < entries.size(); index++) {
			if (entries.get(index).track().key().equals(trackKey)) {
				return index;
			}
		}

		return -1;
	}

	private List<Entry> entries(UUID player) {
		return loaded.computeIfAbsent(player, this::load);
	}

	private Path fileOf(UUID player) {
		return directory.resolve(player + ".json");
	}

	private List<Entry> load(UUID player) {
		List<Entry> entries = new ArrayList<>();
		Path file = fileOf(player);

		if (!Files.isRegularFile(file)) {
			return entries;
		}

		try {
			JsonElement root = JsonParser.parseString(Files.readString(file, StandardCharsets.UTF_8));

			if (!root.isJsonObject() || !root.getAsJsonObject().has("tracks")) {
				return entries;
			}

			for (JsonElement element : root.getAsJsonObject().getAsJsonArray("tracks")) {
				Entry entry = read(element);

				if (entry != null) {
					entries.add(entry);
				}
			}
		} catch (IOException | RuntimeException ignored) {
			// an unreadable list reads as empty; the file stays until the next like rewrites it
		}

		return entries;
	}

	private static Entry read(JsonElement element) {
		if (!element.isJsonObject()) {
			return null;
		}

		JsonObject object = element.getAsJsonObject();
		String key = string(object, "key");
		String url = string(object, "url");

		if (key.isEmpty() || url.isEmpty()) {
			return null;
		}

		Track track = new Track(
			key,
			string(object, "title"),
			string(object, "uploader"),
			object.has("duration") ? object.get("duration").getAsLong() : 0,
			url,
			object.has("live") && object.get("live").getAsBoolean(),
			object.has("local") && object.get("local").getAsBoolean(),
			string(object, "artist"),
			string(object, "song")
		);
		Instant at;

		try {
			at = Instant.parse(string(object, "at"));
		} catch (RuntimeException exception) {
			at = Instant.EPOCH;
		}

		return new Entry(track, at);
	}

	private void save(UUID player, List<Entry> entries) {
		JsonObject root = new JsonObject();
		JsonArray tracks = new JsonArray();

		for (Entry entry : entries) {
			Track track = entry.track();
			JsonObject object = new JsonObject();
			object.addProperty("key", track.key());
			object.addProperty("title", track.title());
			object.addProperty("uploader", track.uploader());
			object.addProperty("duration", track.durationSeconds());
			object.addProperty("url", track.url());
			object.addProperty("live", track.live());
			object.addProperty("local", track.local());
			object.addProperty("artist", track.artist());
			object.addProperty("song", track.song());
			object.addProperty("at", entry.at().toString());
			tracks.add(object);
		}

		root.add("tracks", tracks);

		try {
			Files.createDirectories(directory);
			Path file = fileOf(player);
			Path temp = file.resolveSibling(file.getFileName() + ".tmp");
			Files.writeString(temp, GSON.toJson(root), StandardCharsets.UTF_8);
			Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
		} catch (IOException ignored) {
			// kept in memory; the next change tries again
		}
	}

	private static String string(JsonObject object, String key) {
		JsonElement element = object.get(key);

		if (element == null || element.isJsonNull() || !element.isJsonPrimitive()) {
			return "";
		}

		return element.getAsString();
	}
}
