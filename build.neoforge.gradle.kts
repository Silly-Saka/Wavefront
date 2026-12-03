// Builds Wavefront for NeoForge. The Fabric build lives in build.gradle.kts; both use the same
// source files, and Stonecutter switches the few loader-specific lines on and off.
plugins {
    id("net.neoforged.moddev") version "2.0.147"
    id("io.freefair.lombok") version "8.14"
    alias(libs.plugins.publishing)
}

val modId = property("mod.id").toString()
val modVersion = property("mod.version").toString()
val mcVersion = property("mod.mc_version").toString()
val neoforgeVersion = property("deps.neoforge_version").toString()

version = "$modVersion+$mcVersion-neoforge"
group = property("mod.group").toString()
base { archivesName.set(modId) }

stonecutter {
    constants["fabric"] = false
    constants["neoforge"] = true
    constants["forge"] = false
}

neoForge {
    version = neoforgeVersion

    mods {
        register(modId) {
            sourceSet(sourceSets["main"])
        }
    }

    // Used by the start-up test on GitHub: launches the game with the mod in it.
    runs {
        register("client") {
            client()
            gameDirectory = project.file("run")
            // Writes out every class the mod's hooks changed, so the test can check they went in.
            jvmArgument("-Dmixin.debug.export=true")
        }
    }
}

repositories {
    mavenCentral()
    maven("https://maven.maxhenkel.de/repository/public") // Simple Voice Chat API
}

dependencies {
    // Only needed to compile the voice chat hook. Simple Voice Chat itself is optional when playing.
    compileOnly("de.maxhenkel.voicechat:voicechat-api:${property("deps.voicechat_api_version")}")
}

java {
    toolchain {
        languageVersion = JavaLanguageVersion.of(25)
    }
}

tasks.jar {
    // Both licences travel with the jar: Wavefront's own, and the notice of the mod it is built on.
    from(rootProject.file("LICENSE")) {
        rename { "LICENSE-Wavefront.txt" }
    }
    from(rootProject.file("LICENSE-Sound-Physics-Perfected.txt"))
}

// The values filled into the mod's description file and language file.
val resourceValues = mapOf(
    "id" to modId,
    "name" to project.property("mod.name").toString(),
    "version" to modVersion,
    "mcdep" to project.property("mod.mc_dep").toString(),
    "description" to project.property("mod.description").toString(),
    "source" to project.property("mod.source").toString(),
    "issues" to project.property("mod.issues").toString(),
    "license" to project.property("mod.license").toString(),
    "forge_version" to neoforgeVersion,
)

tasks.processResources {
    val props = resourceValues
    inputs.properties(props)

    filesMatching("**/lang/en_us.json") {
        expand(props)
        filteringCharset = "UTF-8"
    }
    filesMatching("META-INF/neoforge.mods.toml") { expand(props) }

    // Files that only the Fabric and Forge builds use.
    exclude("fabric.mod.json", "META-INF/mods.toml", "wavefront.mixins.json")
}
