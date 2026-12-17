package dev.belikhun.luna.modsync.api.client;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

/**
 * The server to rejoin once the game is back, as a file rather than a launch
 * argument, so it works whether the Patcher relaunched the game or the player did.
 *
 * @param host    address as the player typed it
 * @param port    port
 * @param expires when the wish lapses; an update the player abandoned should not
 *                drag them into a server days later
 */
public record ReconnectTarget(String host, int port, Instant expires) {
	/** How long a reconnect stays wanted. */
	public static final Duration LIFETIME = Duration.ofMinutes(10);

	private static final String FILE = "reconnect.txt";

	/**
	 * A target that lapses after {@link #LIFETIME}.
	 *
	 * @param host address
	 * @param port port
	 * @return the target
	 */
	public static ReconnectTarget of(String host, int port) {
		return new ReconnectTarget(host, port, Instant.now().plus(LIFETIME));
	}

	/**
	 * Writes it.
	 *
	 * @param stateDir modsync's state directory
	 * @throws IOException when it cannot be written
	 */
	public void write(Path stateDir) throws IOException {
		Files.createDirectories(stateDir);
		Files.writeString(stateDir.resolve(FILE), host + "\n" + port + "\n" + expires.toEpochMilli() + "\n", StandardCharsets.UTF_8);
	}

	/**
	 * Reads and removes the target, so it is used once.
	 *
	 * @param stateDir modsync's state directory
	 * @return the target if one is set and has not lapsed
	 */
	public static Optional<ReconnectTarget> take(Path stateDir) {
		Path file = stateDir.resolve(FILE);

		try {
			if (!Files.isRegularFile(file)) {
				return Optional.empty();
			}

			List<String> lines = Files.readAllLines(file, StandardCharsets.UTF_8);

			Files.deleteIfExists(file);

			if (lines.size() < 3) {
				return Optional.empty();
			}

			ReconnectTarget target = new ReconnectTarget(lines.get(0), Integer.parseInt(lines.get(1).trim()), Instant.ofEpochMilli(Long.parseLong(lines.get(2).trim())));

			return target.expires().isAfter(Instant.now())
				? Optional.of(target)
				: Optional.empty();
		} catch (IOException | NumberFormatException e) {
			return Optional.empty();
		}
	}
}
