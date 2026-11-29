# live-inject

Loads a mod into a Forge server that cannot be restarted yet. The mod is deployed
normally as well, so the next start loads it through FML and this is not needed again.

The mod supplies a static `String inject()` entry point that does what its FML
bootstrap would (see `forge/luna-music/.../LunaMusicLive.java`). Classes loaded this
way cannot be unloaded; a restart is the only undo.

    javac --release 17 -d out LiveInjectAgent.java
    printf 'Agent-Class: LiveInjectAgent\n' > manifest.txt
    jar cfm live-inject.jar manifest.txt -C out .

    # on the server's host, as the process owner, with the server's own JDK
    java Attach.java <pid> live-inject.jar '<mod jar>|<entry class>|inject|/tmp/result.txt'
    cat /tmp/result.txt
