# hordes-goal-cme

The Hordes 1.20.1 (1.6.3g) kicks a player who logs in while their horde is running
("Invalid player data"): `HordeEvent.fixGoals` removes goals from the set it is
streaming. `HordesGoalPatch` makes that stream walk a copy. Seen on apocalypssia
2026-11-30; upstream source: SmileycorpMC/The-Hordes, branch 1.20, HordeEvent.java.

    ASM=asm-9.9.jar:asm-tree-9.9.jar
    javac --release 17 -cp $ASM -d out HordesGoalPatch.java

    # the jar on disk (replace mods/The-Hordes-1.20.1-1.6.3g-all.jar with the output)
    java -cp $ASM:out HordesGoalPatch The-Hordes-1.20.1-1.6.3g-all.jar patched.jar

    # the running server, no restart: an agent jar with ASM inside
    printf 'Agent-Class: HordesGoalPatch\nCan-Retransform-Classes: true\n' > manifest.txt
    (cd out && unzip -qo ../asm-9.9.jar 'org/*' && unzip -qo ../asm-tree-9.9.jar 'org/*')
    jar cfm hordes-patch-agent.jar manifest.txt -C out .
    java ../../live-inject/Attach.java <pid> hordes-patch-agent.jar /tmp/result.txt
