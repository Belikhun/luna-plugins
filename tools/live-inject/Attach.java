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
			machine.loadAgent(arguments[1], arguments[2]);
		} finally {
			machine.detach();
		}
	}
}
