package dev.belikhun.luna.modsync.api.apply;

import dev.belikhun.luna.modsync.api.paths.PackPaths;

import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.FileSystemException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;

/**
 * Applies a journal after the game has quit, then starts the game again.
 *
 * <p>The mod starts this in its own JVM, from a copy of the mod jar in a temporary
 * directory (the update may replace the jar itself), and then exits:
 * {@code java -cp <copy> dev.belikhun.luna.modsync.api.apply.Patcher <gameDir>}.
 * It waits for the game's process to end, carries out the steps, and records each
 * one as it finishes, so a run that is killed halfway (a launcher's job object can
 * take children with it on Windows) picks up where it stopped the next time.
 *
 * <p>Only the JDK is used here and in the classes it reaches: the game's libraries
 * are not on this classpath.
 */
public final class Patcher {
	/** Journal file, under the state directory. */
	public static final String JOURNAL = "journal.tsv";

	/** Steps already carried out, one index per line, beside the journal. */
	public static final String DONE = "journal.done";

	/** Where staged files wait, under the state directory. */
	public static final String STAGING = "staging";

	/** Written when an apply fails, with the reason; removed by the next success. */
	public static final String FAILED = "failed.txt";

	private static final int LOCK_RETRIES = 40;
	private static final long LOCK_RETRY_MS = 500;
	private static final long EXIT_WAIT_SECONDS = 300;

	private final Path gameDir;
	private final Path stateDir;
	private final Path log;

	private Patcher(Path gameDir) {
		this.gameDir = gameDir.toAbsolutePath().normalize();
		this.stateDir = this.gameDir.resolve(PackPaths.STATE_DIR);
		this.log = stateDir.resolve("patcher.log");
	}

	/**
	 * Entry point.
	 *
	 * @param args the game directory
	 */
	public static void main(String[] args) {
		if (args.length != 1) {
			System.err.println("usage: Patcher <gameDir>");
			System.exit(2);
		}

		Patcher patcher = new Patcher(Path.of(args[0]));
		Journal journal = patcher.run(true);

		patcher.relaunch(journal);
	}

	/**
	 * Applies the journal in a game directory without waiting for or relaunching
	 * anything: for tests, and for a caller that knows the game is not running.
	 *
	 * @param gameDir the game directory
	 * @return true when every step was carried out
	 */
	public static boolean applyNow(Path gameDir) {
		Patcher patcher = new Patcher(gameDir);

		patcher.run(false);

		return !Files.exists(patcher.stateDir.resolve(JOURNAL));
	}

	private Journal run(boolean wait) {
		Path journalFile = stateDir.resolve(JOURNAL);
		Journal journal;

		try {
			journal = Journal.read(journalFile);
		} catch (IOException e) {
			log("cannot read the journal: " + e.getMessage());

			return null;
		}

		if (wait) {
			waitForExit(journal.pid());
		}

		try {
			apply(journal);
			finish();
			log("applied release " + journal.version());
		} catch (IOException | RuntimeException e) {
			log("apply failed: " + trace(e));
			writeQuietly(stateDir.resolve(FAILED), e.toString());
		}

		return journal;
	}

	private void waitForExit(long pid) {
		Optional<ProcessHandle> game = ProcessHandle.of(pid);

		if (game.isEmpty()) {
			return;
		}

		log("waiting for the game (pid " + pid + ") to exit");

		try {
			game.get().onExit().get(EXIT_WAIT_SECONDS, TimeUnit.SECONDS);
		} catch (Exception e) {
			// still running after five minutes: try anyway, and the lock retries decide
			log("the game did not exit in time: " + e);
		}
	}

	private void apply(Journal journal) throws IOException {
		Path doneFile = stateDir.resolve(DONE);
		Path staging = stateDir.resolve(STAGING);
		Set<Integer> done = readDone(doneFile);
		Map<String, Integer> usesLeft = new HashMap<>();
		List<Journal.Step> steps = journal.steps();

		for (int i = 0; i < steps.size(); i++) {
			Journal.Step step = steps.get(i);

			if (!done.contains(i) && step.kind().equals(Journal.Step.PLACE)) {
				usesLeft.merge(step.a(), 1, Integer::sum);
			}
		}

		for (int i = 0; i < steps.size(); i++) {
			if (done.contains(i)) {
				continue;
			}

			Journal.Step step = steps.get(i);

			switch (step.kind()) {
				case Journal.Step.PLACE -> {
					Path source = PackPaths.confine(staging, step.a());
					Path target = PackPaths.confine(gameDir, step.b());
					int left = usesLeft.merge(step.a(), -1, Integer::sum);

					place(source, target, left > 0);
				}
				case Journal.Step.DELETE -> {
					Path target = PackPaths.confine(gameDir, step.a());

					retry(() -> Files.deleteIfExists(target));
				}
				case Journal.Step.OPTION -> OptionsFile.merge(gameDir.resolve(PackPaths.OPTIONS_FILE), Map.of(step.a(), step.b()));
				default -> throw new IOException("unknown step " + step.kind());
			}

			Files.writeString(doneFile, i + "\n", StandardCharsets.UTF_8, StandardOpenOption.CREATE, StandardOpenOption.APPEND);
		}
	}

	private void place(Path source, Path target, boolean copy) throws IOException {
		if (!Files.isRegularFile(source)) {
			throw new IOException("staged file is missing: " + source);
		}

		Files.createDirectories(target.getParent());

		if (copy) {
			retry(() -> Files.copy(source, target, StandardCopyOption.REPLACE_EXISTING));

			return;
		}

		retry(() -> {
			try {
				Files.move(source, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
			} catch (AtomicMoveNotSupportedException e) {
				Files.move(source, target, StandardCopyOption.REPLACE_EXISTING);
			}

			return null;
		});
	}

	private void finish() throws IOException {
		Path staging = stateDir.resolve(STAGING);

		if (Files.isDirectory(staging)) {
			try (Stream<Path> walk = Files.walk(staging)) {
				for (Path path : walk.sorted(Comparator.reverseOrder()).toList()) {
					Files.deleteIfExists(path);
				}
			}
		}

		Files.deleteIfExists(stateDir.resolve(JOURNAL));
		Files.deleteIfExists(stateDir.resolve(DONE));
		Files.deleteIfExists(stateDir.resolve(FAILED));
	}

	private void relaunch(Journal journal) {
		if (journal == null || journal.launch().isEmpty()) {
			log("no launch command; the player starts the game again");

			return;
		}

		ProcessBuilder builder = new ProcessBuilder(journal.launch());

		if (journal.launchDir() != null) {
			builder.directory(Path.of(journal.launchDir()).toFile());
		}

		builder.redirectErrorStream(true);
		builder.redirectOutput(stateDir.resolve("relaunch.log").toFile());

		try {
			builder.start();
			log("relaunched the game");
		} catch (IOException e) {
			log("relaunch failed: " + e);
		}
	}

	private interface IoAction {
		Object run() throws IOException;
	}

	// Windows keeps a jar locked for a moment after the JVM that loaded it is gone,
	// and an antivirus scan can hold a fresh file; both clear on their own
	private static void retry(IoAction action) throws IOException {
		for (int attempt = 1; ; attempt++) {
			try {
				action.run();

				return;
			} catch (FileSystemException e) {
				if (attempt >= LOCK_RETRIES) {
					throw e;
				}

				try {
					Thread.sleep(LOCK_RETRY_MS);
				} catch (InterruptedException interrupted) {
					Thread.currentThread().interrupt();

					throw e;
				}
			}
		}
	}

	private static Set<Integer> readDone(Path file) throws IOException {
		Set<Integer> done = new HashSet<>();

		if (!Files.exists(file)) {
			return done;
		}

		for (String line : Files.readAllLines(file, StandardCharsets.UTF_8)) {
			String trimmed = line.trim();

			if (!trimmed.isEmpty()) {
				done.add(Integer.parseInt(trimmed));
			}
		}

		return done;
	}

	private void log(String message) {
		writeQuietly(log, Instant.now() + " " + message + "\n", true);
	}

	private static void writeQuietly(Path file, String text) {
		writeQuietly(file, text, false);
	}

	private static void writeQuietly(Path file, String text, boolean append) {
		try {
			Files.createDirectories(file.getParent());

			if (append) {
				Files.writeString(file, text, StandardCharsets.UTF_8, StandardOpenOption.CREATE, StandardOpenOption.APPEND);
			} else {
				Files.writeString(file, text, StandardCharsets.UTF_8);
			}
		} catch (IOException ignored) {
			// nowhere left to report to
		}
	}

	private static String trace(Throwable error) {
		StringWriter out = new StringWriter();

		error.printStackTrace(new PrintWriter(out));

		return out.toString();
	}
}
