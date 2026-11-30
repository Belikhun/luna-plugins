# live-inject

Loads a mod into a Forge server that cannot be restarted yet. The mod is deployed
normally as well, so the next start loads it through FML and this is not needed again.

The mod supplies a static `String inject()` entry point that does what its FML
bootstrap would (see `forge/luna-music/.../LunaMusicLive.java`). Classes loaded this
way cannot be unloaded; a restart is the only undo. Injecting again is supported:
the agent first calls the previous copy's static `eject()`, which shuts it down, and
the new copy's commands replace the old ones in the dispatcher. luna-music's
`inject()` also stops the copy FML loaded at boot, whose runtime lives on its mod
object where no static `eject()` reaches.

Two class loader traps, both handled, both silent when they bite:

- The mod jar is loaded **jar-first**. A plain child `URLClassLoader` asks the game
  first, and once FML has loaded an older copy of the mod the game knows every class
  name in the jar, so the "new" copy is the old code started a second time.
- The agent's own classes land in the target's system class loader, where a name is
  defined once per JVM: a second attach would run the first attach's agent. The
  manifest therefore names `LiveInjectBoot`, which never changes and loads
  `LiveInjectAgent` in a fresh loader on every attach, from the jar path `Attach`
  puts in front of the arguments. The boot class itself is frozen at a JVM's first
  attach, so it stays that small.

    javac --release 17 -d out LiveInjectBoot.java LiveInjectAgent.java
    printf 'Agent-Class: LiveInjectBoot\n' > manifest.txt
    jar cfm live-inject.jar manifest.txt -C out .

    # on the server's host, as the process owner, with the server's own JDK
    java Attach.java <pid> live-inject.jar '<mod jar>|<entry class>|inject|/tmp/result.txt'
    cat /tmp/result.txt
