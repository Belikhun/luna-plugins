package dev.belikhun.luna.modsync.api.launch;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.TimeUnit;

/**
 * The running game's own command line, so the Patcher can start the game again the
 * way the launcher did.
 *
 * <p>{@code sun.java.command} cannot be used: it joins arguments with spaces and a
 * game directory under {@code C:\Users\Nguyễn Văn A} comes back as several. On
 * Linux and macOS the JDK reads the real argument vector; on Windows it cannot read
 * arguments at all, so the command line is asked of CIM and split by the rules
 * java.exe uses.
 *
 * @param args      the command, program first; empty when it cannot be relaunched
 * @param directory the working directory
 * @param reason    why {@link #args()} is empty, or null
 */
public record LaunchCommand(List<String> args, String directory, String reason) {
	/**
	 * Launchers that hand the game its real arguments on stdin. Starting their entry
	 * point again from outside would wait forever for a script nobody sends.
	 */
	private static final Set<String> STDIN_ENTRY_POINTS = Set.of(
		"org.prismlauncher.EntryPoint",
		"org.multimc.EntryPoint",
		"org.polymc.EntryPoint"
	);

	/**
	 * Whether the game can be relaunched.
	 *
	 * @return true when {@link #args()} holds a command
	 */
	public boolean canRelaunch() {
		return !args.isEmpty();
	}

	/**
	 * Reads this process's command line.
	 *
	 * @return the command, or an empty one with the reason
	 */
	public static LaunchCommand capture() {
		String directory = Path.of("").toAbsolutePath().toString();
		ProcessHandle self = ProcessHandle.current();
		List<String> args;

		try {
			args = isWindows()
				? windowsArgs(self.pid())
				: posixArgs(self);
		} catch (IOException | RuntimeException e) {
			return new LaunchCommand(List.of(), directory, "cannot read the command line: " + e.getMessage());
		}

		if (args.isEmpty()) {
			return new LaunchCommand(List.of(), directory, "the command line is not readable");
		}

		for (String arg : args) {
			if (STDIN_ENTRY_POINTS.contains(arg)) {
				return new LaunchCommand(List.of(), directory, "the launcher passes the game its arguments itself (" + arg + ")");
			}
		}

		return new LaunchCommand(List.copyOf(args), directory, null);
	}

	/**
	 * The java binary this process runs on, for starting the Patcher.
	 *
	 * @return the executable path
	 */
	public static String javaExecutable() {
		Optional<String> command = ProcessHandle.current().info().command();

		if (command.isPresent()) {
			return command.get();
		}

		String binary = isWindows()
			? "javaw.exe"
			: "java";

		return Path.of(System.getProperty("java.home"), "bin", binary).toString();
	}

	private static List<String> posixArgs(ProcessHandle self) {
		ProcessHandle.Info info = self.info();
		Optional<String> command = info.command();
		Optional<String[]> arguments = info.arguments();

		if (command.isEmpty() || arguments.isEmpty()) {
			return List.of();
		}

		List<String> args = new ArrayList<>();

		args.add(command.get());
		args.addAll(List.of(arguments.get()));

		return args;
	}

	private static List<String> windowsArgs(long pid) throws IOException {
		// output is forced to UTF-8, or a Vietnamese user name comes back as the console's code page
		String script = "[Console]::OutputEncoding=[Text.Encoding]::UTF8;"
			+ "(Get-CimInstance Win32_Process -Filter 'ProcessId=" + pid + "').CommandLine";
		Process process = new ProcessBuilder("powershell.exe", "-NoProfile", "-NonInteractive", "-Command", script)
			.redirectErrorStream(true)
			.start();
		String output;

		try (InputStream input = process.getInputStream()) {
			output = new String(input.readAllBytes(), StandardCharsets.UTF_8).trim();
		}

		try {
			if (!process.waitFor(20, TimeUnit.SECONDS) || process.exitValue() != 0) {
				process.destroyForcibly();

				throw new IOException("powershell did not answer");
			}
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();

			throw new IOException("interrupted");
		}

		if (output.isEmpty()) {
			return List.of();
		}

		return WindowsCommandLine.split(output);
	}

	private static boolean isWindows() {
		return System.getProperty("os.name", "").toLowerCase(Locale.ROOT).startsWith("windows");
	}
}
