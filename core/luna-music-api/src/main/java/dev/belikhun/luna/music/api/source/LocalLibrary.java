package dev.belikhun.luna.music.api.source;

import dev.belikhun.luna.music.api.MusicConfig;
import dev.belikhun.luna.music.api.model.Track;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.stream.Stream;

/**
 * Audio files an operator dropped into the library folder, StreamBot's "local
 * videos". Requested as {@code file:<name>}; only names directly inside the
 * folder resolve, so a request can never point the decoder anywhere else.
 */
public final class LocalLibrary {
	public static final String PREFIX = "file:";

	private final MusicConfig config;

	public LocalLibrary(MusicConfig config) {
		this.config = config;
	}

	/** Every file in the library, by name, sorted. Empty when the folder does not exist. */
	public List<String> names() {
		Path directory = config.libraryDirectory();

		if (!Files.isDirectory(directory)) {
			return List.of();
		}

		try (Stream<Path> files = Files.list(directory)) {
			return files
				.filter(Files::isRegularFile)
				.map(path -> path.getFileName().toString())
				.filter(name -> !name.startsWith("."))
				.sorted(String.CASE_INSENSITIVE_ORDER)
				.toList();
		} catch (IOException exception) {
			return List.of();
		}
	}

	/** Whether an input asks for a library file rather than a URL or a search. */
	public static boolean isLocal(String input) {
		return input != null && input.strip().toLowerCase(Locale.ROOT).startsWith(PREFIX);
	}

	/**
	 * Find a library file by name, case-insensitively, then describe it.
	 *
	 * @param input {@code file:<name>}
	 */
	public Track describe(String input) throws SourceException, InterruptedException {
		String wanted = input.strip().substring(PREFIX.length()).strip();
		Optional<String> match = names().stream()
			.filter(name -> name.equalsIgnoreCase(wanted))
			.findFirst();

		if (match.isEmpty()) {
			throw new SourceException(SourceException.Kind.NOT_FOUND, "không có tệp " + wanted);
		}

		Path file = config.libraryDirectory().resolve(match.get()).toAbsolutePath().normalize();

		if (!file.startsWith(config.libraryDirectory())) {
			throw new SourceException(SourceException.Kind.NOT_FOUND, "không có tệp " + wanted);
		}

		String name = match.get();
		int dot = name.lastIndexOf('.');
		String title = dot > 0 ? name.substring(0, dot) : name;
		return new Track("local:" + name.toLowerCase(Locale.ROOT), title, "", probeDuration(file), file.toString(), false, true, "", "");
	}

	/** Length from ffprobe; 0 when it cannot tell, which only costs the progress bar. */
	private long probeDuration(Path file) throws InterruptedException {
		List<String> command = new ArrayList<>(List.of(
			config.ffprobe(),
			"-v", "error",
			"-show_entries", "format=duration",
			"-of", "default=noprint_wrappers=1:nokey=1",
			file.toString()
		));

		try {
			ProcessRunner.Result result = ProcessRunner.run(command, 15);

			if (!result.ok()) {
				return 0;
			}

			return Math.round(Double.parseDouble(result.stdout().strip()));
		} catch (IOException | NumberFormatException exception) {
			return 0;
		}
	}
}
