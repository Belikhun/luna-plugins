plugins {
	alias(libs.plugins.moddevgradle.legacy)
}

import com.github.jengelman.gradle.plugins.shadow.tasks.ShadowJar
import org.gradle.jvm.tasks.Jar

// luna-modsync for Forge 1.20.1: one jar for the dedicated server (the gate and the
// authoring commands) and for players' clients (the updater). It depends on nothing
// else luna ships, because a player's client has no LunaCore; luna-modsync-api rides
// inside the jar, unrelocated, since its package is ours alone.
dependencies {
	compileOnly(project(":luna-modsync-api"))
}

legacyForge {
	version = libs.versions.forge201.get()
}

tasks.named<ShadowJar>("shadowJar") {
	val apiJar = project(":luna-modsync-api").tasks.named<Jar>("jar")
	dependsOn(apiJar)
	from(zipTree(apiJar.get().archiveFile.get().asFile))
	exclude("META-INF/MANIFEST.MF")

	destinationDirectory.set(layout.buildDirectory.dir("libs"))
	archiveBaseName.set("luna-modsync-forge")
	archiveClassifier.set("shaded")
	archiveVersion.set("")
}

val reobfShadowJar = obfuscation.reobfuscate(tasks.named<ShadowJar>("shadowJar"), sourceSets.named("main").get()) {
	destinationDirectory.set(rootProject.layout.projectDirectory.dir("output/forge"))
	archiveBaseName.set("luna-modsync-forge")
	archiveClassifier.set("all")
	archiveVersion.set("")
}

tasks.named("shadowJar") {
	finalizedBy(reobfShadowJar)
}

// The file host's download key rides inside the jar, so blobs on luna-dl stay closed to
// anyone without the mod. It comes from the modsyncDownloadKey property or the
// MODSYNC_DOWNLOAD_KEY environment variable, never from git; a build without one opens
// nothing, which suits a local dl and fails against production with a 404.
val downloadKey = providers.gradleProperty("modsyncDownloadKey")
	.orElse(providers.environmentVariable("MODSYNC_DOWNLOAD_KEY"))
	.orElse("")
val downloadKeyDir = layout.buildDirectory.dir("generated/modsync-key")

val writeDownloadKey = tasks.register("writeDownloadKey") {
	val key = downloadKey
	val out = downloadKeyDir
	inputs.property("downloadKey", key)
	outputs.dir(out)

	doLast {
		val file = out.get().file("lunamodsync/download.key").asFile
		file.parentFile.mkdirs()
		file.writeText(key.get().trim())
	}
}

sourceSets.named("main") {
	resources.srcDir(writeDownloadKey)
}
