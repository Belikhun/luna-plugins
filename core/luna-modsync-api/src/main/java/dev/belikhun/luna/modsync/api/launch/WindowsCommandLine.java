package dev.belikhun.luna.modsync.api.launch;

import java.util.ArrayList;
import java.util.List;

/**
 * Splits a Windows command line the way {@code CommandLineToArgvW} and the C runtime
 * do, which is how java.exe itself reads it.
 */
public final class WindowsCommandLine {
	private WindowsCommandLine() {
	}

	/**
	 * Splits a command line into arguments.
	 *
	 * @param line the whole command line, program first
	 * @return the arguments, program first
	 */
	public static List<String> split(String line) {
		List<String> args = new ArrayList<>();
		int i = 0;
		int length = line.length();

		// the program name follows simpler rules: quotes delimit it, backslashes are literal
		while (i < length && Character.isWhitespace(line.charAt(i))) {
			i++;
		}

		if (i >= length) {
			return args;
		}

		StringBuilder program = new StringBuilder();

		if (line.charAt(i) == '"') {
			i++;

			while (i < length && line.charAt(i) != '"') {
				program.append(line.charAt(i++));
			}

			i++;
		} else {
			while (i < length && !Character.isWhitespace(line.charAt(i))) {
				program.append(line.charAt(i++));
			}
		}

		args.add(program.toString());

		while (true) {
			while (i < length && Character.isWhitespace(line.charAt(i))) {
				i++;
			}

			if (i >= length) {
				break;
			}

			StringBuilder arg = new StringBuilder();
			boolean quoted = false;

			while (i < length) {
				char c = line.charAt(i);

				if (c == '\\') {
					int slashes = 0;

					while (i < length && line.charAt(i) == '\\') {
						slashes++;
						i++;
					}

					if (i < length && line.charAt(i) == '"') {
						arg.append("\\".repeat(slashes / 2));

						if (slashes % 2 == 1) {
							arg.append('"');
							i++;
						}
					} else {
						arg.append("\\".repeat(slashes));
					}

					continue;
				}

				if (c == '"') {
					// "" inside a quoted run is a literal quote
					if (quoted && i + 1 < length && line.charAt(i + 1) == '"') {
						arg.append('"');
						i += 2;

						continue;
					}

					quoted = !quoted;
					i++;

					continue;
				}

				if (!quoted && Character.isWhitespace(c)) {
					break;
				}

				arg.append(c);
				i++;
			}

			args.add(arg.toString());
		}

		return args;
	}
}
