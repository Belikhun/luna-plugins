package dev.belikhun.luna.modsync.api.paths;

import dev.belikhun.luna.modsync.api.format.FormatException;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * The rules for a path a pack may name, and the one way such a path becomes a file
 * on disk. A manifest is signed, but the rules hold whatever it says: a pack never
 * writes outside the game directory or into modsync's own state. Inside the game
 * directory it may change any file, the mod's own jar included; what a pack ships is
 * the operator's decision, and importing a client skips players' data on its own.
 */
public final class PackPaths {
	/** Directory under the game directory where modsync keeps its own state. */
	public static final String STATE_DIR = ".luna-modsync";

	/** The options file, which only the {@code options} map may change. */
	public static final String OPTIONS_FILE = "options.txt";

	private static final int MAX_LENGTH = 240;

	// compared lower-case: Windows does not tell SAVES from saves
	private static final Set<String> DENIED_ROOTS = Set.of(STATE_DIR);

	// options.txt is merged key by key through the manifest's options, never replaced whole
	private static final Set<String> DENIED_FILES = Set.of(OPTIONS_FILE);

	// CON, PRN, AUX, NUL, COM1-9, LPT1-9, with or without an extension: Windows opens
	// the device instead of the file
	private static final Pattern WINDOWS_DEVICE = Pattern.compile("(?i)(con|prn|aux|nul|com[0-9]|lpt[0-9])(\\..*)?");

	private PackPaths() {
	}

	/**
	 * Checks a path a manifest or pack definition names.
	 *
	 * @param path forward-slash path relative to the game directory
	 * @return the same path
	 * @throws FormatException naming the rule the path breaks
	 */
	public static String validate(String path) {
		if (path == null || path.isEmpty()) {
			throw new FormatException("empty path");
		}

		if (path.length() > MAX_LENGTH) {
			throw new FormatException("path longer than " + MAX_LENGTH + " characters: " + path);
		}

		if (path.indexOf('\\') >= 0 || path.indexOf(':') >= 0 || path.startsWith("/")) {
			throw new FormatException("path must be relative with forward slashes: " + path);
		}

		for (int i = 0; i < path.length(); i++) {
			char c = path.charAt(i);

			if (c < 0x20 || c == 0x7f || "<>\"|?*".indexOf(c) >= 0) {
				throw new FormatException("path holds a character Windows refuses: " + path);
			}
		}

		String[] segments = path.split("/", -1);

		for (String segment : segments) {
			if (segment.isEmpty() || segment.equals(".") || segment.equals("..")) {
				throw new FormatException("path has an empty, . or .. segment: " + path);
			}

			if (segment.endsWith(".") || segment.endsWith(" ")) {
				throw new FormatException("path segment ends with a dot or a space: " + path);
			}

			if (WINDOWS_DEVICE.matcher(segment).matches()) {
				throw new FormatException("path names a Windows device: " + path);
			}
		}

		String root = segments[0].toLowerCase(Locale.ROOT);

		if (DENIED_ROOTS.contains(root)) {
			throw new FormatException("a pack may not write under " + segments[0] + "/: " + path);
		}

		if (segments.length == 1 && DENIED_FILES.contains(root)) {
			throw new FormatException("a pack may not ship " + segments[0] + ": " + path);
		}

		return path;
	}

	/**
	 * Whether a path passes {@link #validate(String)}.
	 *
	 * @param path the path
	 * @return true when a pack may name it
	 */
	public static boolean isAllowed(String path) {
		try {
			validate(path);

			return true;
		} catch (FormatException e) {
			return false;
		}
	}

	/**
	 * Resolves a pack path inside a game directory, refusing one that would land
	 * outside it, including through a symbolic link already on disk.
	 *
	 * @param gameDir the game directory
	 * @param path    a path that passed {@link #validate(String)}
	 * @return the absolute file
	 * @throws IOException when the path escapes the directory
	 */
	public static Path resolve(Path gameDir, String path) throws IOException {
		validate(path);

		return confine(gameDir, path);
	}

	/**
	 * Resolves any relative path inside a directory, without the pack rules: what the
	 * Patcher uses for its own state files. Refuses an escape, a symbolic link in any
	 * existing parent, and a link at the target itself.
	 *
	 * @param dir  the directory
	 * @param path forward-slash relative path
	 * @return the absolute file
	 * @throws IOException when the path escapes the directory
	 */
	public static Path confine(Path dir, String path) throws IOException {
		Path base = dir.toAbsolutePath().normalize();
		Path target = base.resolve(path.replace('/', base.getFileSystem().getSeparator().charAt(0))).normalize();

		if (!target.startsWith(base) || target.equals(base)) {
			throw new IOException("path leaves the game directory: " + path);
		}

		Path cursor = target;

		while (cursor != null && !cursor.equals(base)) {
			if (Files.isSymbolicLink(cursor)) {
				throw new IOException("path goes through a symbolic link: " + path);
			}

			cursor = cursor.getParent();
		}

		if (Files.exists(target, LinkOption.NOFOLLOW_LINKS) && Files.isDirectory(target, LinkOption.NOFOLLOW_LINKS)) {
			throw new IOException("a directory is in the way of " + path);
		}

		return target;
	}

	/**
	 * The pack path of a file under a directory: forward slashes, no leading slash.
	 *
	 * @param dir  the directory
	 * @param file a file under it
	 * @return the relative path
	 */
	public static String relative(Path dir, Path file) {
		return dir.toAbsolutePath().normalize()
			.relativize(file.toAbsolutePath().normalize())
			.toString()
			.replace('\\', '/');
	}
}
