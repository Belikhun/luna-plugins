import com.sun.tools.attach.VirtualMachine;

/**
 * Attach the live-inject agent to a running JVM.
 *
 * Usage: java Attach.java <pid> <agent jar> <agent arguments>
 * Run as the user that owns the target process, with a JDK of the same major version.
 */
public final class Attach {
	public static void main(String[] arguments) throws Exception {
		VirtualMachine machine = VirtualMachine.attach(arguments[0]);

		try {
			// the jar's path rides in front of the arguments: LiveInjectBoot loads the
			// agent from it, since its own code source is frozen at the first attach
			String jar = java.nio.file.Path.of(arguments[1]).toAbsolutePath().toString();
			machine.loadAgent(jar, jar + "|" + arguments[2]);
		} finally {
			machine.detach();
		}
	}
}
