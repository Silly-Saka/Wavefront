// Builds Wavefront for NeoForge on Minecraft 1.20.2 only. Every other NeoForge version is built by
// build.neoforge.gradle.kts. NeoForge's current build tool cannot set up a version that old, so
// this one uses the tool NeoForge had at the time (NeoGradle). The source files are the same.
plugins {
    id("net.neoforged.gradle.userdev") version "7.1.39"
    id("io.freefair.lombok") version "8.14"
    alias(libs.plugins.publishing)
}

val modId = property("mod.id").toString()
val modVersion = property("mod.version").toString()
val mcVersion = property("mod.mc_version").toString()
val neoforgeVersion = property("deps.neoforge_version").toString()
// Minecraft 1.20.2 runs on Java 17, so the mod is compiled for Java 17. The build tool's own
// helpers need Java 21 to run, though, so that is what the build itself uses.
val modern = false
val old = true
val javaVersion = 21

version = "$modVersion+$mcVersion-neoforge"
group = property("mod.group").toString()
base { archivesName.set(modId) }

stonecutter {
    constants["fabric"] = false
    constants["neoforge"] = true
    constants["forge"] = false
}

// Used by the start-up test on GitHub: launches the game with the mod in it.
runs {
    create("client") {
        modSource(sourceSets["main"])
        workingDirectory.set(project.file("run"))
        // Writes out every class the mod's hooks changed, so the test can check they went in.
        systemProperties.put("mixin.debug.export", "true")
    }
    // Used by the server test: a dedicated server with the mod in it.
    create("server") {
        modSource(sourceSets["main"])
        workingDirectory.set(project.file("run-server"))
    }
}

repositories {
    mavenCentral()
    maven("https://maven.neoforged.net/releases")
    // The voice chat API is only looked for where it lives. Asking every download site for
    // everything got builds turned away when many ran at once.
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
    implementation("net.neoforged:neoforge:$neoforgeVersion")
    // Only needed to compile the voice chat hook. Simple Voice Chat itself is optional when playing.
    compileOnly("de.maxhenkel.voicechat:voicechat-api:${property("deps.voicechat_api_version")}")
    // Only needed to compile the Distant Horizons hook (far terrain). Distant Horizons itself is optional.
    compileOnly("maven.modrinth:distanthorizonsapi:7.2.0")
}

java {
    toolchain {
        languageVersion = JavaLanguageVersion.of(javaVersion)
    }
}

tasks.withType<JavaCompile>().configureEach {
    options.release.set(17)
    // Show every mistake at once rather than the first hundred.
    options.compilerArgs.addAll(listOf("-Xmaxerrs", "1000"))
}

tasks.jar {
    // Both licences travel with the jar: Wavefront's own, and the notice of the mod it is built on.
    from(rootProject.file("LICENSE")) {
        rename { "LICENSE-Wavefront.txt" }
    }
    from(rootProject.file("LICENSE-Sound-Physics-Perfected.txt"))
}

apply(from = rootProject.file("gradle/peek.gradle.kts"))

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
    // Which NeoForge versions the jar accepts. Before 26 the Minecraft version already narrows it down.
    "neoforge_range" to if (modern) "[$neoforgeVersion,)" else if (mcVersion.startsWith("1.20")) "[20.2.0-beta,)" else "[21.0.0-beta,)",
    // NeoForge renamed the setting that points at the mod's picture.
    "icon_key" to if (modern) "iconFile" else "logoFile",
    // How the description file says "this is needed" changed in 1.20.4.
    "needed" to if (stonecutter.eval(mcVersion, "<1.20.3")) "mandatory = true" else "type = \"required\"",
)

tasks.processResources {
    val props = resourceValues
    val underOldName = old
    inputs.properties(props)

    filesMatching("**/lang/en_us.json") {
        expand(props)
        filteringCharset = "UTF-8"
    }
    filesMatching("META-INF/neoforge.mods.toml") {
        expand(props)
        // Before 1.20.5, NeoForge still looked for this file under Forge's name for it.
        if (underOldName) name = "mods.toml"
    }

    // Files that only the Fabric and Forge builds use.
    exclude("fabric.mod.json", "META-INF/mods.toml", "wavefront.mixins.json")

    // The language file is written with its names grouped inside one another, which is easier
    // to keep in order. The game only reads a flat list, so the groups are joined with dots here.
    // (The Fabric build has a plugin that does this.)
    val out = destinationDir
    doLast {
        fileTree(out) { include("assets/*/lang/*.json") }.forEach { file ->
            val flat = LinkedHashMap<String, Any?>()
            fun walk(prefix: String, node: Any?) {
                if (node is Map<*, *>) {
                    node.forEach { (key, value) -> walk(if (prefix.isEmpty()) key.toString() else "$prefix.$key", value) }
                } else {
                    flat[prefix] = node
                }
            }
            walk("", groovy.json.JsonSlurper().parse(file, "UTF-8"))
            file.writeText(groovy.json.JsonOutput.prettyPrint(groovy.json.JsonOutput.toJson(flat)), Charsets.UTF_8)
        }
    }
}
