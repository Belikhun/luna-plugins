// The modpack updater with no game in it: release formats, Ed25519 signing, the
// reconcile planner, the downloader, the release builder and the Patcher that
// swaps files after the game has quit. Every luna-modsync mod shades this jar.
//
// Gson is the only dependency, and it is compileOnly because every game this runs
// in ships it. The Patcher runs outside the game with only the mod jar on its
// classpath, so the classes it reaches (apply/*, OptionsFile) must stay on the JDK.
dependencies {
	compileOnly("com.google.code.gson:gson:2.10.1")
	testImplementation("com.google.code.gson:gson:2.10.1")
}
