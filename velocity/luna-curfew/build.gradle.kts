import com.github.jengelman.gradle.plugins.shadow.tasks.ShadowJar

// luna-curfew: a bedtime for chosen accounts, enforced by the proxy.
// Standalone on purpose: it needs nothing from luna-core, so it can be dropped
// or changed without touching the core jar.

dependencies {
	compileOnly(libs.velocity.api)
	annotationProcessor(libs.velocity.api)
	implementation("org.yaml:snakeyaml:2.2")
}

tasks.withType<JavaCompile>().configureEach {
	options.encoding = "UTF-8"
}

tasks.named<ShadowJar>("shadowJar") {
	relocate("org.yaml.snakeyaml", "dev.belikhun.luna.curfew.libs.snakeyaml")
}
