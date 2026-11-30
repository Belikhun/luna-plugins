import java.lang.instrument.Instrumentation;
import java.net.URL;
import java.net.URLClassLoader;

/**
 * The agent's entry, kept tiny and never changed.
 *
 * An agent's classes are appended to the target's system class loader, and a
 * class name there is defined once for the life of the JVM: a second attach
 * with a newer jar runs the first attach's {@code LiveInjectAgent} again,
 * silently. So this class, the only one the system loader ever sees, loads the
 * real agent in a fresh loader on every attach, from the jar Attach names in
 * the arguments, and a changed agent takes effect the next time it is attached.
 * Whatever this class does is fixed for a JVM at its first attach; keep it to
 * this.
 */
public final class LiveInjectBoot {
	private LiveInjectBoot() {
	}

	public static void agentmain(String arguments, Instrumentation instrumentation) throws Exception {
		// the first field is the agent jar Attach was given this time. Not this
		// class's own code source: that is the jar of the first attach, for the
		// life of the JVM, and it may be long gone
		String[] parts = arguments.split("\\|", 2);
		URL jar = java.nio.file.Path.of(parts[0]).toUri().toURL();
		URLClassLoader loader = new URLClassLoader(new URL[] {jar}, ClassLoader.getPlatformClassLoader());
		Class<?> agent = Class.forName("LiveInjectAgent", true, loader);
		agent.getMethod("agentmain", String.class, Instrumentation.class).invoke(null, parts[1], instrumentation);
	}
}
