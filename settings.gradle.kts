pluginManagement {
	repositories {
		// Each build tool is looked for on its maker's own download site before anywhere else.
		// Asking the big shared sites first got builds turned away when many ran at once. (If a
		// tool is not on its maker's site after all, the full list below is still gone through.)
		maven("https://maven.kikugie.dev/releases") { content { includeGroupByRegex("dev\\.kikugie.*") } }
		maven("https://maven.kikugie.dev/snapshots") { content { includeGroupByRegex("dev\\.kikugie.*") } }
		maven("https://maven.neoforged.net/releases") { content { includeGroupByRegex("net\\.neoforged.*") } }
		maven("https://maven.minecraftforge.net") { content { includeGroupByRegex("net\\.minecraftforge.*") } }
		maven("https://maven.fabricmc.net") { content { includeGroupByRegex("net\\.fabricmc.*|fabric-loom.*") } }
		mavenCentral()
		gradlePluginPortal()
		maven("https://maven.fabricmc.net")
		maven("https://maven.neoforged.net/releases")
		maven("https://maven.minecraftforge.net")
		maven("https://maven.architectury.dev")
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

		// To build just one jar quickly (the builds on GitHub do this), pass -Pwavefront.only=26.3-fabric.
		// Only that version is then set up, plus the one the source files are kept in.
		val only = providers.gradleProperty("wavefront.only").orNull
		fun wanted(name: String) = only == null || name == only || name == "26.1-fabric"

		// Minecraft 26 and newer: the game's code comes with readable names.
		for (version in listOf("26.1", "26.2", "26.3", "26.4")) {
			if (wanted("$version-fabric")) vers("$version-fabric", version)
			// NeoForge and Forge are each built with their own tools, so each has its own build script.
			if (wanted("$version-neoforge")) vers("$version-neoforge", version).buildscript = "build.neoforge.gradle.kts"
			if (wanted("$version-forge")) vers("$version-forge", version).buildscript = "build.forge.gradle.kts"
		}
		// Minecraft 1.21: the game's code comes scrambled, and the Fabric build has to translate
		// names back and forth, so it has its own build script too. Each jar covers a few versions
		// that are the same underneath: 1.21-1.21.1, 1.21.2-1.21.3, 1.21.4, 1.21.5, 1.21.6-1.21.8,
		// 1.21.9-1.21.10 and 1.21.11.
		for (version in listOf("1.21.1", "1.21.3", "1.21.4", "1.21.5", "1.21.8", "1.21.10", "1.21.11")) {
			if (wanted("$version-fabric")) vers("$version-fabric", version).buildscript = "build.fabric-1.x.gradle.kts"
			if (wanted("$version-neoforge")) vers("$version-neoforge", version).buildscript = "build.neoforge.gradle.kts"
			if (wanted("$version-forge")) vers("$version-forge", version).buildscript = "build.forge.gradle.kts"
		}
		// Minecraft 1.20. The jars cover 1.20-1.20.1, 1.20.2, 1.20.3-1.20.4 and 1.20.5-1.20.6.
		// Up to 1.20.4 Forge ran the game with scrambled names, which takes a build script of its own.
		// NeoForge only split off from Forge after 1.20.1, so for 1.20-1.20.1 the Forge jar serves both.
		for (version in listOf("1.20.1", "1.20.2", "1.20.4", "1.20.6")) {
			if (wanted("$version-fabric")) vers("$version-fabric", version).buildscript = "build.fabric-1.x.gradle.kts"
			// NeoForge's current build tool cannot set up 1.20.2, so that one is built with its older tool.
			if (version != "1.20.1" && wanted("$version-neoforge")) vers("$version-neoforge", version).buildscript = if (version == "1.20.2") "build.neoforge-ng.gradle.kts" else "build.neoforge.gradle.kts"
			if (wanted("$version-forge")) vers("$version-forge", version).buildscript = if (version == "1.20.6") "build.forge.gradle.kts" else "build.forge-srg.gradle.kts"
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
