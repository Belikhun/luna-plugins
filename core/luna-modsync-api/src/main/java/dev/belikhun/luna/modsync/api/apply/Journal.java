package dev.belikhun.luna.modsync.api.apply;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.ArrayList;
import java.util.List;

/**
 * The list of file operations the Patcher carries out once the game has quit, as
 * tab-separated text. Plain text rather than JSON because the Patcher runs with only
 * the mod jar on its classpath, and the game's Gson is not there.
 *
 * <pre>
 * luna-modsync-journal	1
 * pid	12345
 * version	7
 * place	&lt;staged name&gt;	&lt;path&gt;
 * delete	&lt;path&gt;
 * option	&lt;key&gt;	&lt;value&gt;
 * launch-dir	&lt;directory&gt;
 * launch	&lt;arg&gt;	&lt;arg&gt;…
 * </pre>
 *
 * The launch line holds the game's own command line, access token included, so the
 * file is written owner-only and deleted once applied.
 *
 * @param pid       the game process to wait for
 * @param version   the release being applied
 * @param steps     the operations, in order
 * @param launchDir working directory to relaunch in, or null
 * @param launch    command to relaunch the game with; empty when it cannot be
 */
public record Journal(long pid, int version, List<Step> steps, String launchDir, List<String> launch) {
	private static final String HEADER = "luna-modsync-journal";
	private static final int FORMAT = 1;

	/**
	 * One operation.
	 *
	 * @param kind {@code place}, {@code delete} or {@code option}
	 * @param a    staged name, path, or option key
	 * @param b    target path, unused, or option value
	 */
	public record Step(String kind, String a, String b) {
		public static final String PLACE = "place";
		public static final String DELETE = "delete";
		public static final String OPTION = "option";

		/**
		 * Moves a staged file into place.
		 *
		 * @param staged name under the staging directory
		 * @param path   target path under the game directory
		 * @return the step
		 */
		public static Step place(String staged, String path) {
			return new Step(PLACE, staged, path);
		}

		/**
		 * Removes a file.
		 *
		 * @param path path under the game directory
		 * @return the step
		 */
		public static Step delete(String path) {
			return new Step(DELETE, path, null);
		}

		/**
		 * Sets an option in {@code options.txt}.
		 *
		 * @param key   option key
		 * @param value value
		 * @return the step
		 */
		public static Step option(String key, String value) {
			return new Step(OPTION, key, value);
		}
	}

	/**
	 * The same journal with another process to wait for and another command to
	 * relaunch with: what the mod writes when it finds a journal a previous run left
	 * unfinished and has to quit once more to finish it.
	 *
	 * @param newPid       this game's pid
	 * @param newLaunchDir working directory
	 * @param newLaunch    this game's command line
	 * @return a copy
	 */
	public Journal relaunching(long newPid, String newLaunchDir, List<String> newLaunch) {
		return new Journal(newPid, version, steps, newLaunchDir, newLaunch);
	}

	/**
	 * Writes the journal atomically, owner-only where the filesystem allows.
	 *
	 * @param file target file
	 * @throws IOException when it cannot be written
	 */
	public void write(Path file) throws IOException {
		StringBuilder out = new StringBuilder();

		line(out, HEADER, Integer.toString(FORMAT));
		line(out, "pid", Long.toString(pid));
		line(out, "version", Integer.toString(version));

		for (Step step : steps) {
			if (step.b() == null) {
				line(out, step.kind(), step.a());
			} else {
				line(out, step.kind(), step.a(), step.b());
			}
		}

		if (launchDir != null) {
			line(out, "launch-dir", launchDir);
		}

		if (launch != null && !launch.isEmpty()) {
			List<String> fields = new ArrayList<>();

			fields.add("launch");
			fields.addAll(launch);
			line(out, fields.toArray(String[]::new));
		}

		Files.createDirectories(file.toAbsolutePath().getParent());

		Path temp = file.resolveSibling(file.getFileName() + ".tmp");

		Files.writeString(temp, out, StandardCharsets.UTF_8);

		try {
			Files.setPosixFilePermissions(temp, PosixFilePermissions.fromString("rw-------"));
		} catch (UnsupportedOperationException | IOException ignored) {
			// Windows: the user's profile directory is already private to them
		}

		Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING);
	}

	/**
	 * Reads a journal.
	 *
	 * @param file the file
	 * @return the journal
	 * @throws IOException when it is missing or not a journal this build writes
	 */
	public static Journal read(Path file) throws IOException {
		List<String> lines = Files.readAllLines(file, StandardCharsets.UTF_8);

		if (lines.isEmpty() || !lines.get(0).equals(HEADER + "\t" + FORMAT)) {
			throw new IOException("not a modsync journal: " + file);
		}

		long pid = -1;
		int version = 0;
		List<Step> steps = new ArrayList<>();
		String launchDir = null;
		List<String> launch = List.of();

		for (int i = 1; i < lines.size(); i++) {
			String line = lines.get(i);

			if (line.isEmpty()) {
				continue;
			}

			String[] raw = line.split("\t", -1);
			String[] fields = new String[raw.length];

			for (int f = 0; f < raw.length; f++) {
				fields[f] = unescape(raw[f]);
			}

			switch (fields[0]) {
				case "pid" -> pid = Long.parseLong(fields[1]);
				case "version" -> version = Integer.parseInt(fields[1]);
				case Step.PLACE, Step.OPTION -> {
					need(fields, 3, line);
					steps.add(new Step(fields[0], fields[1], fields[2]));
				}
				case Step.DELETE -> {
					need(fields, 2, line);
					steps.add(Step.delete(fields[1]));
				}
				case "launch-dir" -> launchDir = fields[1];
				case "launch" -> launch = List.of(fields).subList(1, fields.length);
				default -> throw new IOException("unknown journal line: " + fields[0]);
			}
		}

		return new Journal(pid, version, steps, launchDir, launch);
	}

	private static void need(String[] fields, int count, String line) throws IOException {
		if (fields.length != count) {
			throw new IOException("malformed journal line: " + line);
		}
	}

	private static void line(StringBuilder out, String... fields) {
		for (int i = 0; i < fields.length; i++) {
			if (i > 0) {
				out.append('\t');
			}

			out.append(escape(fields[i]));
		}

		out.append('\n');
	}

	static String escape(String value) {
		StringBuilder out = new StringBuilder(value.length());

		for (int i = 0; i < value.length(); i++) {
			char c = value.charAt(i);

			switch (c) {
				case '\\' -> out.append("\\\\");
				case '\t' -> out.append("\\t");
				case '\n' -> out.append("\\n");
				case '\r' -> out.append("\\r");
				default -> out.append(c);
			}
		}

		return out.toString();
	}

	static String unescape(String value) {
		StringBuilder out = new StringBuilder(value.length());

		for (int i = 0; i < value.length(); i++) {
			char c = value.charAt(i);

			if (c != '\\' || i + 1 >= value.length()) {
				out.append(c);

				continue;
			}

			char next = value.charAt(++i);

			switch (next) {
				case 't' -> out.append('\t');
				case 'n' -> out.append('\n');
				case 'r' -> out.append('\r');
				default -> out.append(next);
			}
		}

		return out.toString();
	}
}
