package dev.belikhun.luna.music.api.store;

import com.google.gson.JsonObject;
import dev.belikhun.luna.music.api.model.TrackRequest;
import dev.belikhun.luna.music.api.session.SessionKey;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Instant;

/**
 * One line per thing that happened to a request: who asked for what, when, and
 * how it ended. Append-only NDJSON, for answering "who put that on".
 */
public final class RequestLog {
	private final Path file;

	public RequestLog(Path file) {
		this.file = file;
	}

	public synchronized void record(String event, SessionKey session, TrackRequest request, String detail) {
		JsonObject line = new JsonObject();
		line.addProperty("at", Instant.now().toString());
		line.addProperty("event", event);
		line.addProperty("session", session.isServer() ? "server" : session.group().toString());

		if (request != null) {
			line.addProperty("requester", request.requester().name());

			if (request.requester().id() != null) {
				line.addProperty("requesterId", request.requester().id().toString());
			}

			line.addProperty("title", request.track().title());
			line.addProperty("url", request.track().url());
			line.addProperty("track", request.track().key());
		}

		if (detail != null && !detail.isBlank()) {
			line.addProperty("detail", detail);
		}

		try {
			Files.createDirectories(file.getParent());
			Files.writeString(
				file,
				line + "\n",
				StandardCharsets.UTF_8,
				StandardOpenOption.CREATE,
				StandardOpenOption.APPEND
			);
		} catch (IOException ignored) {
			// history is a convenience; playback never waits on it
		}
	}
}
