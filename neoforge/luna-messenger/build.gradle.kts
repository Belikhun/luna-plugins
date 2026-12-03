plugins {
	alias(libs.plugins.moddevgradle)
}

import com.github.jengelman.gradle.plugins.shadow.tasks.ShadowJar

// The runtime is core/luna-messenger-mc, compiled by every mod loader; only the
// bootstrap below is this module's own.
val lunaMessengerMc = rootProject.layout.projectDirectory.dir("core/luna-messenger-mc/src")

sourceSets.named("main") {
	java.srcDir(lunaMessengerMc.dir("main/java"))
	// chat shares, for the game lines whose hover and click events are constructors
	java.srcDir(lunaMessengerMc.dir("share/java"))
}

dependencies {
	compileOnly(project(":luna-core-api"))
	compileOnly(project(":luna-core-neoforge"))
	compileOnly(project(":luna-core-messaging"))
	compileOnly(libs.luckperms.api)
	compileOnly(libs.spark.api)
	compileOnly(libs.adventure.minimessage)
}

neoForge {
	version = libs.versions.neoforge.get()
}

tasks.named<ShadowJar>("shadowJar") {
	// luna-core ships Adventure under this name; the chat share renderer compiles
	// against the real one and has to end up pointing at luna-core's copy
	relocate("net.kyori.adventure", "dev.belikhun.luna.shadow.net.kyori.adventure")
	relocate("net.kyori.examination", "dev.belikhun.luna.shadow.net.kyori.examination")
	relocate("net.kyori.option", "dev.belikhun.luna.shadow.net.kyori.option")
}
