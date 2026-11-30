plugins {
	alias(libs.plugins.moddevgradle.legacy)
}

import com.github.jengelman.gradle.plugins.shadow.tasks.ShadowJar
import org.gradle.jvm.tasks.Jar

// The game-side trunk is core/luna-music-mc, which every mod loader compiles;
// only the bootstrap is this module's own. The engine underneath is
// luna-music-api, which is not a mod and rides inside this jar.
val lunaMusicMc = rootProject.layout.projectDirectory.dir("core/luna-music-mc/src")

sourceSets.named("main") {
	java.srcDir(lunaMusicMc.dir("main/java"))
	java.srcDir(lunaMusicMc.dir("player-1x/java"))
	resources.srcDir(lunaMusicMc.dir("main/resources"))
}

dependencies {
	compileOnly(project(":luna-core-api"))
	compileOnly(project(":luna-core-forge"))
	compileOnly(project(":luna-music-api"))
	compileOnly(libs.voicechat.api)
	// provided by luna-core's jar at runtime, unrelocated
	compileOnly(libs.adventure.minimessage)
}

legacyForge {
	version = libs.versions.forge201.get()
}

tasks.named<ShadowJar>("shadowJar") {
	val apiJar = project(":luna-music-api").tasks.named<Jar>("jar")
	dependsOn(apiJar)
	from(zipTree(apiJar.get().archiveFile.get().asFile))
	exclude("META-INF/MANIFEST.MF")

	destinationDirectory.set(layout.buildDirectory.dir("libs"))
	archiveBaseName.set("luna-music-forge")
	archiveClassifier.set("shaded")
	archiveVersion.set("")
}

val reobfShadowJar = obfuscation.reobfuscate(tasks.named<ShadowJar>("shadowJar"), sourceSets.named("main").get()) {
	destinationDirectory.set(rootProject.layout.projectDirectory.dir("output/forge"))
	archiveBaseName.set("luna-music-forge")
	archiveClassifier.set("all")
	archiveVersion.set("")
}

tasks.named("shadowJar") {
	finalizedBy(reobfShadowJar)
}
