import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.InsnList;
import org.objectweb.asm.tree.InsnNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.TypeInsnNode;

import java.io.InputStream;
import java.io.OutputStream;
import java.lang.instrument.ClassFileTransformer;
import java.lang.instrument.Instrumentation;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.ProtectionDomain;
import java.util.Enumeration;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;
import java.util.jar.JarOutputStream;

/**
 * Fixes The Hordes 1.20.1 (1.6.3g) kicking a player who logs in during their
 * own horde with "Invalid player data".
 *
 * {@code HordeEvent.fixGoals} streams a mob's goal set and, inside that stream,
 * removes goals from the same set, which throws ConcurrentModificationException
 * out of PlayerLoggedInEvent; Forge then refuses to place the player. The patch
 * puts {@code new LinkedHashSet<>(...)} between {@code getAvailableGoals()} and
 * {@code stream()} wherever the two appear back to back in HordeEvent, so the
 * stream walks a copy. Nothing else changes.
 *
 * Two ways to apply it:
 *   java -cp asm.jar:asm-tree.jar:. HordesGoalPatch in.jar out.jar   patch the mod jar on disk
 *   attach as an agent with "result-file" as argument               patch the loaded class in a running server
 */
public final class HordesGoalPatch {
	private static final String TARGET = "net/smileycorp/hordes/hordeevent/capability/HordeEvent";
	private static final String GOAL_SELECTOR = "net/minecraft/world/entity/ai/goal/GoalSelector";

	private HordesGoalPatch() {
	}

	/** @return the patched class, or null when the pattern is not there (already patched, or another version) */
	static byte[] patch(byte[] original) {
		ClassNode node = new ClassNode();
		new ClassReader(original).accept(node, 0);
		int patched = 0;

		for (MethodNode method : node.methods) {
			InsnList code = method.instructions;

			for (AbstractInsnNode insn = code.getFirst(); insn != null; insn = insn.getNext()) {
				if (!(insn instanceof MethodInsnNode call) || !isGetGoals(call)) {
					continue;
				}

				AbstractInsnNode next = nextReal(insn);

				if (!(next instanceof MethodInsnNode stream)
					|| stream.getOpcode() != Opcodes.INVOKEINTERFACE
					|| !stream.owner.equals("java/util/Set")
					|| !stream.name.equals("stream")) {
					continue;
				}

				// stack: set  ->  copy
				InsnList copy = new InsnList();
				copy.add(new TypeInsnNode(Opcodes.NEW, "java/util/LinkedHashSet"));
				copy.add(new InsnNode(Opcodes.DUP_X1));
				copy.add(new InsnNode(Opcodes.SWAP));
				copy.add(new MethodInsnNode(Opcodes.INVOKESPECIAL, "java/util/LinkedHashSet", "<init>", "(Ljava/util/Collection;)V", false));
				code.insert(insn, copy);
				patched++;
			}
		}

		if (patched == 0) {
			return null;
		}

		// maxs only: no branch is added, so the existing stack map frames stay valid,
		// and computing frames would need the game's classes to be loadable here
		ClassWriter writer = new ClassWriter(ClassWriter.COMPUTE_MAXS);
		node.accept(writer);
		System.err.println("[hordes-goal-cme] patched " + patched + " site(s) in " + TARGET);
		return writer.toByteArray();
	}

	private static boolean isGetGoals(MethodInsnNode call) {
		return call.getOpcode() == Opcodes.INVOKEVIRTUAL
			&& call.owner.equals(GOAL_SELECTOR)
			&& (call.name.equals("m_148105_") || call.name.equals("getAvailableGoals"))
			&& call.desc.equals("()Ljava/util/Set;");
	}

	private static AbstractInsnNode nextReal(AbstractInsnNode insn) {
		AbstractInsnNode next = insn.getNext();

		while (next != null && next.getOpcode() < 0) {
			next = next.getNext();
		}

		return next;
	}

	public static void main(String[] arguments) throws Exception {
		Path in = Path.of(arguments[0]);
		Path out = Path.of(arguments[1]);
		int patchedEntries = 0;

		try (JarFile jar = new JarFile(in.toFile());
			OutputStream file = Files.newOutputStream(out);
			JarOutputStream target = new JarOutputStream(file)) {
			Enumeration<JarEntry> entries = jar.entries();

			while (entries.hasMoreElements()) {
				JarEntry entry = entries.nextElement();
				byte[] bytes;

				try (InputStream input = jar.getInputStream(entry)) {
					bytes = input.readAllBytes();
				}

				if (entry.getName().equals(TARGET + ".class")) {
					byte[] patched = patch(bytes);

					if (patched == null) {
						throw new IllegalStateException("pattern not found; already patched or a different version");
					}

					bytes = patched;
					patchedEntries++;
				}

				JarEntry copy = new JarEntry(entry.getName());
				copy.setTime(entry.getTime());
				target.putNextEntry(copy);
				target.write(bytes);
				target.closeEntry();
			}
		}

		if (patchedEntries != 1) {
			throw new IllegalStateException("expected one HordeEvent class, patched " + patchedEntries);
		}
	}

	public static void agentmain(String arguments, Instrumentation instrumentation) {
		String outcome;

		try {
			Class<?> loaded = null;

			for (Class<?> candidate : instrumentation.getAllLoadedClasses()) {
				if (candidate.getName().equals(TARGET.replace('/', '.'))) {
					loaded = candidate;
				}
			}

			if (loaded == null) {
				outcome = "FAIL HordeEvent is not loaded";
			} else {
				final boolean[] applied = {false};
				ClassFileTransformer transformer = new ClassFileTransformer() {
					@Override
					public byte[] transform(Module module, ClassLoader loader, String name, Class<?> redefined, ProtectionDomain domain, byte[] buffer) {
						if (!TARGET.equals(name)) {
							return null;
						}

						byte[] patched = patch(buffer);
						applied[0] = patched != null;
						return patched;
					}
				};

				instrumentation.addTransformer(transformer, true);

				try {
					instrumentation.retransformClasses(loaded);
				} finally {
					instrumentation.removeTransformer(transformer);
				}

				outcome = applied[0] ? "OK patched the loaded HordeEvent" : "SKIP pattern not found in the loaded class";
			}
		} catch (Throwable throwable) {
			outcome = "FAIL " + throwable;
		}

		try {
			Files.writeString(Path.of(arguments), outcome + "\n", StandardCharsets.UTF_8);
		} catch (Exception ignored) {
			System.err.println("[hordes-goal-cme] " + outcome);
		}
	}
}
