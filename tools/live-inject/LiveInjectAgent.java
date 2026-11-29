import java.io.PrintWriter;
import java.io.StringWriter;
import java.lang.instrument.Instrumentation;
import java.lang.reflect.Method;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * Loads a mod jar into a game server that is already running and calls one
 * static entry point in it.
 *
 * The jar is loaded through a child of the server thread's context class
 * loader, which on Forge is the game layer's loader: the mod's classes then see
 * the game, Forge and every loaded mod exactly as they would have at boot. The
 * entry point does whatever FML would have (event listeners, commands); this
 * agent only gets its classes in and reports what it said.
 *
 * Arguments, separated by '|': jar path, class name, static method (no
 * arguments, returns a String), file to write the result to.
 */
public final class LiveInjectAgent {
	private LiveInjectAgent() {
	}

	public static void agentmain(String arguments, Instrumentation instrumentation) {
		String[] parts = arguments.split("\\|");
		Path result = Path.of(parts[3]);
		String outcome;

		try {
			ClassLoader game = gameLoader();
			URLClassLoader loader = new URLClassLoader(new URL[] {Path.of(parts[0]).toUri().toURL()}, game);
			Class<?> entry = Class.forName(parts[1], true, loader);
			Method method = entry.getMethod(parts[2]);
			outcome = String.valueOf(method.invoke(null));
		} catch (Throwable throwable) {
			StringWriter trace = new StringWriter();
			throwable.printStackTrace(new PrintWriter(trace));
			outcome = "FAIL " + trace;
		}

		try {
			Files.writeString(result, outcome + "\n", StandardCharsets.UTF_8);
		} catch (Exception ignored) {
			System.err.println("[live-inject] " + outcome);
		}
	}

	private static ClassLoader gameLoader() {
		for (Thread thread : Thread.getAllStackTraces().keySet()) {
			if ("Server thread".equals(thread.getName()) && thread.getContextClassLoader() != null) {
				return thread.getContextClassLoader();
			}
		}

		throw new IllegalStateException("no \"Server thread\" with a context class loader");
	}
}
