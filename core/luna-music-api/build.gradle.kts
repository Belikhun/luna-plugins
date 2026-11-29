// The music engine with no game in it: sources, cache, decoding, the frame pump,
// sessions and the voice-chat channel. Every platform's music module embeds this
// jar and adds only commands, screens and player lookups on top.
//
// voicechat-api is platform-free too (the same artifact serves Paper and every
// mod loader), which is why the voice output can live here rather than per loader.
dependencies {
	compileOnly(project(":luna-core-api"))
	compileOnly(libs.voicechat.api)
	// the game ships gson on every platform this runs on
	compileOnly("com.google.code.gson:gson:2.10.1")
	testImplementation(project(":luna-core-api"))
	testImplementation("com.google.code.gson:gson:2.10.1")
	// luna-core finds its YAML reader by reflection; the platforms embed it, a test run does not
	testRuntimeOnly("org.yaml:snakeyaml:2.2")
}
