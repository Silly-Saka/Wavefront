pluginManagement {
	repositories {
		mavenCentral()
		gradlePluginPortal()
		maven("https://maven.fabricmc.net")
		maven("https://maven.neoforged.net/releases")
		maven("https://maven.architectury.dev")
		maven("https://maven.kikugie.dev/snapshots")
		maven("https://maven.kikugie.dev/releases")
		maven("https://repo.polyfrost.cc/releases")
		maven("https://maven.ryanhcode.dev/releases")
	}
}

plugins {
	id("dev.kikugie.stonecutter") version "0.7.10"
}

stonecutter {
	kotlinController = true
	centralScript = "build.gradle.kts"

	create(rootProject) {
		fun mc(mcVersion: String, loaders: Iterable<String>) {
			for (loader in loaders) {
				vers("$mcVersion-$loader", mcVersion)
			}
		}

		mc("26.1", listOf("fabric"))
		mc("26.2", listOf("fabric"))
		mc("26.3", listOf("fabric"))
		// NeoForge is built with its own tools, so it has its own build script.
		for (version in listOf("26.1", "26.2", "26.3")) {
			vers("$version-neoforge", version).buildscript = "build.neoforge.gradle.kts"
		}

		vcsVersion = "26.1-fabric"
	}
}

dependencyResolutionManagement {
    versionCatalogs {
        create("libs")
    }
}

rootProject.name = "Wavefront"
