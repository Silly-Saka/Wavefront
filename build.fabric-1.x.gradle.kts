// Builds Wavefront for Fabric on Minecraft 1.20 and 1.21. Minecraft 26 and newer are built by
// build.gradle.kts. The difference: up to 1.21.11 the game's code is shipped with scrambled
// names, so this build translates the mod to those names at the end ("remapping"), and it runs
// on an older Java. The source files are the same for every version.
plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.loom.remap)
    alias(libs.plugins.publishing)
    alias(libs.plugins.blossom)
    alias(libs.plugins.ksp)
    alias(libs.plugins.fletchingtable.fabric)
    id("io.freefair.lombok") version "8.14"
}

val modId = property("mod.id").toString()
val modVersion = property("mod.version").toString()
val mcVersion = property("mod.mc_version").toString()
val mcDep = property("mod.mc_dep").toString()
val fabricLoaderVersion = property("deps.fabric_loader_version").toString()
val fabricApiVersion = property("deps.fabric_api_version").toString()
val modmenuVersion = property("deps.modmenu_version").toString()
val voicechatApiVersion = property("deps.voicechat_api_version").toString()
// Minecraft 1.20 to 1.20.4 runs on Java 17. From 1.20.5 to 1.21.11 it is Java 21.
val javaVersion = if (stonecutter.eval(mcVersion, "<1.20.5")) 17 else 21

version = "$modVersion+$mcVersion-fabric"
group = property("mod.group").toString()
base { archivesName.set(modId) }

stonecutter {
    constants["fabric"] = true
    constants["neoforge"] = false
    constants["forge"] = false
}

blossom {
    replaceToken("@MODID@", modId)
}

loom {
    runConfigs.all {
        ideConfigGenerated(false)
        runDir = "../../run"
        // Writes out every class the mod's hooks changed, so the start-up test can check they went in.
        vmArg("-Dmixin.debug.export=true")
    }

    // Used by the server test: a dedicated server with the mod in it, in a folder of its own.
    runConfigs["server"].runDir = "../../run-server"
}

// Fills in the list of hooks and flattens the language file, as in the main build.
fletchingTable {
    mixins.create("main") {
        mixin("default", "$modId.mixins.json")
    }

    lang.create("main") {
        patterns.add("assets/$modId/lang/**")
    }
}

repositories {
    maven("https://maven.nucleoid.xyz/") // Placeholder API, which Mod Menu asks for
    maven("https://api.modrinth.com/maven") // Modrinth
    // Mod Menu and the voice chat API are each only looked for where they live. Asking every
    // download site for everything got builds turned away when many ran at once.
    exclusiveContent {
        forRepository { maven("https://maven.terraformersmc.com") }
        filter { includeGroup("com.terraformersmc") }
    }
    // The Distant Horizons API, only looked for where it lives.
    exclusiveContent {
        forRepository { maven("https://api.modrinth.com/maven") }
        filter { includeGroup("maven.modrinth") }
    }
    exclusiveContent {
        forRepository { maven("https://maven.maxhenkel.de/repository/public") }
        filter { includeGroup("de.maxhenkel.voicechat") }
    }
}

dependencies {
    minecraft("com.mojang:minecraft:$mcVersion")
    mappings(loom.officialMojangMappings())

    modImplementation("net.fabricmc:fabric-loader:$fabricLoaderVersion")
    modImplementation("net.fabricmc.fabric-api:fabric-api:$fabricApiVersion+$mcVersion")
    // Only needed to compile the two optional hooks. Neither mod has to be installed to play.
    modCompileOnly("com.terraformersmc:modmenu:$modmenuVersion") { isTransitive = false }
    compileOnly("de.maxhenkel.voicechat:voicechat-api:$voicechatApiVersion")
    // Only needed to compile the Distant Horizons hook (far terrain). Distant Horizons itself is optional.
    compileOnly("maven.modrinth:distanthorizonsapi:7.2.0")
}

// The game exactly as a player would run it: the real, scrambled-name Minecraft with the finished
// jar and Fabric API dropped in as mods. The start-up test on GitHub uses this, because it is
// the only way to see that the translated names in the jar are right.
val playedWith by configurations.creating { isTransitive = false }
dependencies {
    playedWith("net.fabricmc.fabric-api:fabric-api:$fabricApiVersion+$mcVersion")
}
tasks.register<net.fabricmc.loom.task.prod.ClientProductionRunTask>("prodClient") {
    mods.from(tasks.remapJar)
    mods.from(playedWith)
    runDir = project.file("run")
    // The game is started with the Java it was made for, whatever this build itself is running on.
    javaLauncher = javaToolchains.launcherFor { languageVersion = JavaLanguageVersion.of(javaVersion) }
    // Writes out every class the mod's hooks changed, so the test can check they went in.
    jvmArgs.add("-Dmixin.debug.export=true")
}

java {
    toolchain {
        languageVersion = JavaLanguageVersion.of(javaVersion)
    }
}

apply(from = rootProject.file("gradle/peek.gradle.kts"))

tasks.withType<JavaCompile>().configureEach {
    // Show every mistake at once rather than the first hundred.
    options.compilerArgs.addAll(listOf("-Xmaxerrs", "1000"))
}

tasks.jar {
    from("src/main/resources") {
        include("META-INF/services/**")
    }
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
    "mcdep" to mcDep,
    "description" to project.property("mod.description").toString(),
    "source" to project.property("mod.source").toString(),
    "issues" to project.property("mod.issues").toString(),
    "license" to project.property("mod.license").toString(),
    "modrinth" to project.property("mod.modrinth").toString(),
    "discord" to project.property("mod.discord").toString(),
    "yacl_version" to project.property("deps.yacl_version").toString(),
    "voicechat_api_version" to voicechatApiVersion,
    "fabric_loader_version" to fabricLoaderVersion,
    "modmenu_version" to modmenuVersion,
)

tasks.processResources {
    val props = resourceValues
    inputs.properties(props)

    filesMatching("**/lang/en_us.json") {
        expand(props)
        filteringCharset = "UTF-8"
    }
    filesMatching("fabric.mod.json") { expand(props) }

    // Files that only the NeoForge and Forge builds use.
    exclude("META-INF/neoforge.mods.toml", "META-INF/mods.toml", "wavefront.neoforge.mixins.json")
    // This file says which game version the mod's resources were made for, with one fixed
    // number. Left out, Fabric fills in the right number for the game it is running in.
    exclude("pack.mcmeta")
}
