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
 * real agent from its own jar in a fresh loader on every attach, and a changed
 * agent takes effect the next time it is attached.
 */
public final class LiveInjectBoot {
	private LiveInjectBoot() {
	}

	public static void agentmain(String arguments, Instrumentation instrumentation) throws Exception {
		URL jar = LiveInjectBoot.class.getProtectionDomain().getCodeSource().getLocation();
		URLClassLoader loader = new URLClassLoader(new URL[] {jar}, ClassLoader.getPlatformClassLoader());
		Class<?> agent = Class.forName("LiveInjectAgent", true, loader);
		agent.getMethod("agentmain", String.class, Instrumentation.class).invoke(null, arguments, instrumentation);
	}
}
