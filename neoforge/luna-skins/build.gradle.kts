plugins {
	alias(libs.plugins.moddevgradle)
}

// Live skin refresh for 1.21.1: applies the textures LunaCore on the proxy
// forwards when SkinsRestorer changes a skin. A copy of the forge module adapted
// to neoforge rather than a shared trunk: it is two classes, and the loader
// wiring is most of them.
dependencies {
	compileOnly(project(":luna-core-api"))
	compileOnly(project(":luna-core-neoforge"))
	compileOnly(project(":luna-core-messaging"))
}

neoForge {
	version = libs.versions.neoforge.get()
}
