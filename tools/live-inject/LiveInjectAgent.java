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
			String ejected = ejectPrevious(instrumentation, parts[1]);
			ClassLoader game = gameLoader();
			URLClassLoader loader = new URLClassLoader(new URL[] {Path.of(parts[0]).toUri().toURL()}, game);
			Class<?> entry = Class.forName(parts[1], true, loader);
			Method method = entry.getMethod(parts[2]);
			outcome = String.valueOf(method.invoke(null)) + (ejected.isEmpty() ? "" : " (previous copy: " + ejected + ")");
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

	/**
	 * Shut down copies of the entry class left by earlier injections, so two do
	 * not run side by side. A copy is asked through its own static eject(); the
	 * first luna-music build had none, so for that one its runtime field is
	 * closed directly, on the server thread, and cleared.
	 */
	private static String ejectPrevious(Instrumentation instrumentation, String entryName) {
		StringBuilder report = new StringBuilder();

		for (Class<?> loaded : instrumentation.getAllLoadedClasses()) {
			if (!loaded.getName().equals(entryName)) {
				continue;
			}

			try {
				String result;

				try {
					result = String.valueOf(loaded.getMethod("eject").invoke(null));
				} catch (NoSuchMethodException legacy) {
					result = ejectLegacy(loaded);
				}

				report.append(report.length() == 0 ? "" : ", ").append(result);
			} catch (Throwable throwable) {
				report.append(report.length() == 0 ? "" : ", ").append("eject failed: ").append(throwable);
			}
		}

		return report.toString();
	}

	private static String ejectLegacy(Class<?> entry) throws Exception {
		java.lang.reflect.Field field = entry.getDeclaredField("runtime");
		field.setAccessible(true);
		Object runtime = field.get(null);

		if (runtime == null) {
			return "nothing to eject";
		}

		field.set(null, null);

		// the game server is an Executor; its close must run on the server thread
		Class<?> hooks = Class.forName("net.minecraftforge.server.ServerLifecycleHooks", true, entry.getClassLoader());
		java.util.concurrent.Executor server = (java.util.concurrent.Executor) hooks.getMethod("getCurrentServer").invoke(null);
		Method close = runtime.getClass().getMethod("close");

		java.util.concurrent.CompletableFuture.runAsync(() -> {
			try {
				close.invoke(runtime);
			} catch (ReflectiveOperationException exception) {
				throw new IllegalStateException(exception);
			}
		}, server).get(60, java.util.concurrent.TimeUnit.SECONDS);

		return "ejected (legacy)";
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
