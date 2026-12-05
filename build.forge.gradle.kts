// Builds Wavefront for Forge on Minecraft 1.20.6 and newer. Forge for 1.20 to 1.20.4 is built by
// build.forge-srg.gradle.kts, Fabric by build.gradle.kts (Minecraft 26) and
// build.fabric-1.x.gradle.kts (Minecraft 1.20 and 1.21), NeoForge by build.neoforge.gradle.kts.
// All of them use the same source files, and Stonecutter switches the few loader-specific lines
// on and off.
plugins {
    id("java")
    id("net.minecraftforge.gradle") version "7.0.41"
    id("io.freefair.lombok") version "8.14"
    alias(libs.plugins.publishing)
}

val modId = property("mod.id").toString()
val modVersion = property("mod.version").toString()
val mcVersion = property("mod.mc_version").toString()
// Written as Forge writes it: the Minecraft version, a dash, the Forge version. For example 1.21.1-52.1.20.
val forgeVersion = property("deps.forge_version").toString()
// Minecraft 26 and newer need Java 25. From 1.20.5 to 1.21.11 it is Java 21.
// (Forge for 1.20.4 and older is built by build.forge-srg.gradle.kts.)
val modern = !mcVersion.startsWith("1.")
val javaVersion = if (modern) 25 else 21
// Forge and NeoForge are told about the same hooks, so they share one list of them.
val hooksFile = "wavefront.neoforge.mixins.json"

version = "$modVersion+$mcVersion-forge"
group = property("mod.group").toString()
base { archivesName.set(modId) }

stonecutter {
    constants["fabric"] = false
    constants["neoforge"] = false
    constants["forge"] = true
}

java {
    toolchain {
        languageVersion = JavaLanguageVersion.of(javaVersion)
    }
}

minecraft {
    mappings("official", forgeVersion.substringBefore("-"))

    // Used by the start-up test on GitHub: launches the game with the mod in it.
    runs {
        configureEach {
            workingDir.convention(layout.projectDirectory.dir("run"))
            // Forge has to be told about the hooks: here when launched from the build, and in
            // the jar's own label (further down) when a player runs it.
            args("--mixin.config=$hooksFile")
            // Writes out every class the mod's hooks changed, so the test can check they went in.
            systemProperty("mixin.debug.export", "true")
        }
        register("client")
        // Used by the server test: a dedicated server with the mod in it.
        register("server") {
            workingDir.set(layout.projectDirectory.dir("run-server"))
            args("--nogui")
        }
    }
}

repositories {
    minecraft.mavenizer(this)
    maven(fg.forgeMaven)
    maven(fg.minecraftLibsMaven)
    mavenCentral()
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
    implementation(minecraft.dependency("net.minecraftforge:forge:$forgeVersion"))
    // Only needed to compile the voice chat hook. Simple Voice Chat itself is optional when playing.
    compileOnly("de.maxhenkel.voicechat:voicechat-api:${property("deps.voicechat_api_version")}")
    // Only needed to compile the Distant Horizons hook (far terrain). Distant Horizons itself is optional.
    compileOnly("maven.modrinth:distanthorizonsapi:7.2.0")
}

apply(from = rootProject.file("gradle/peek.gradle.kts"))

tasks.withType<JavaCompile>().configureEach {
    options.encoding = "UTF-8"
    // Show every mistake at once rather than the first hundred.
    options.compilerArgs.addAll(listOf("-Xmaxerrs", "1000"))
}

tasks.named<Jar>("jar") {
    // Both licences travel with the jar: Wavefront's own, and the notice of the mod it is built on.
    from(rootProject.file("LICENSE")) {
        rename { "LICENSE-Wavefront.txt" }
    }
    from(rootProject.file("LICENSE-Sound-Physics-Perfected.txt"))

    manifest {
        attributes["MixinConfigs"] = hooksFile
    }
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
    "forge_range" to project.property("deps.forge_range").toString(),
)

tasks.processResources {
    val props = resourceValues
    inputs.properties(props)

    filesMatching("**/lang/en_us.json") {
        expand(props)
        filteringCharset = "UTF-8"
    }
    filesMatching("META-INF/mods.toml") { expand(props) }

    // Files that only the Fabric and NeoForge builds use.
    exclude("fabric.mod.json", "META-INF/neoforge.mods.toml", "wavefront.mixins.json")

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
