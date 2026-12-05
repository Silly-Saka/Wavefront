import org.jetbrains.kotlin.gradle.targets.js.yarn.yarn

plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.loom)
    alias(libs.plugins.publishing)
    alias(libs.plugins.blossom)
    alias(libs.plugins.ksp)
    alias(libs.plugins.fletchingtable.fabric)
    alias(libs.plugins.fletchingtable.neoforge)
    id("io.freefair.lombok") version "8.14"
}

class ModData {
    val id = property("mod.id").toString()
    val name = property("mod.name")
    val version = property("mod.version")
    val group = property("mod.group").toString()
    val description = property("mod.description")
    val source = property("mod.source")
    val issues = property("mod.issues")
    val license = property("mod.license").toString()
    val modrinth = property("mod.modrinth")
    val discord = property("mod.discord")
}

class Dependencies {
    val forgeVersion = property("deps.forge_version")
    val neoforgeVersion = property("deps.neoforge_version")
    val fabricLoaderVersion = property("deps.fabric_loader_version")
    val fabricApiVersion = property("deps.fabric_api_version")
    val modmenuVersion = property("deps.modmenu_version")
    val voicechat_api_version = property("deps.voicechat_api_version")
    val yaclVersion = property("deps.yacl_version")
    val devauthVersion = property("deps.devauth_version")
    val mixinconstraintsVersion = property("deps.mixinconstraints_version")
    val mixinsquaredVersion = property("deps.mixinsquared_version")
//    val kotlinForgeVersion = property("deps.kotlin_forge_version")
}

class LoaderData {
//    val loader = loom.platform.get().name.lowercase()
    val loader = "fabric"
    val isFabric = loader == "fabric"
    val isNeoforge = loader == "neoforge"
    val isForge = loader == "forge"
}

class McData {
    val version = property("mod.mc_version")
    val dep = property("mod.mc_dep").toString()
}

val mc = McData()
val mod = ModData()
val deps = Dependencies()
val loader = LoaderData()

version = "${mod.version}+${mc.version}-${loader.loader}"
group = mod.group
base { archivesName.set(mod.id) }

stonecutter {
    constants["fabric"] = loader.isFabric
    constants["neoforge"] = loader.isNeoforge
    constants["forge"] = loader.isForge
}

blossom {
    replaceToken("@MODID@", mod.id)
}

loom {
//    splitEnvironmentSourceSets()
//    silentMojangMappingsLicense()
    mixin {
//        useLegacyMixinAp = true
        defaultRefmapName.set("wavefront.refmap.json")
    }
    runConfigs.all {
        ideConfigGenerated(stonecutter.current.isActive)
        runDir = "../../run" // This sets the run folder for all mc versions to the same folder. Remove this line if you want individual run folders.
        // Writes out every class the mod's hooks changed, so the start-up test can check they went in.
        vmArg("-Dmixin.debug.export=true")
    }

    // Used by the server test: a dedicated server with the mod in it, in a folder of its own.
    runConfigs["server"].runDir = "../../run-server"
}

//loom.runs {
//    afterEvaluate {
//        val mixinJarFile = configurations.runtimeClasspath.get().incoming.artifactView {
//            componentFilter {
//                it is ModuleComponentIdentifier && it.group == "net.fabricmc" && it.module == "sponge-mixin"
//            }
//        }.files.firstOrNull()
//
//        configureEach {
//            mixinJarFile?.let { vmArg("-javaagent:$it") }
//
//            property("mixin.hotSwap", "true")
//            property("mixin.debug.export", "true") // Puts mixin outputs in /run/.mixin.out
//        }
//    }
//}

fletchingTable {
    mixins.create("main") {
        mixin("default", "${mod.id}.mixins.json")
    }

    lang.create("main") {
        patterns.add("assets/${mod.id}/lang/**")
    }
}

repositories {
    maven("https://maven.parchmentmc.org") // Parchment
    maven("https://maven.isxander.dev/releases") // YACL
//    maven("https://thedarkcolour.github.io/KotlinForForge") // Kotlin for Forge - required by YACL
    maven("https://maven.nucleoid.xyz/") // Placeholder API - required by Mod Menu
    maven("https://maven.neoforged.net/releases") // NeoForge
    maven("https://maven.minecraftforge.net/") // Forge
    if(!loader.isForge)
        maven("https://pkgs.dev.azure.com/djtheredstoner/DevAuth/_packaging/public/maven/v1") // DevAuth
    maven("https://maven.bawnorton.com/releases") // MixinSquared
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

// Minecraft 26.2 uses Mojang's own build of one library (lwjgl-freetype), which this version of
// Loom looks for in the wrong place. The standard build has the same classes, and it is only
// needed here to compile against, so that one is used instead.
configurations.all {
    resolutionStrategy.eachDependency {
        val wanted = requested.version
        if (requested.group == "org.lwjgl" && wanted != null && wanted.contains("-mojang-")) {
            useVersion(wanted.substringBefore("-mojang-"))
            because("Mojang's own build is not on Maven Central")
        }
    }
}

dependencies {
    minecraft("com.mojang:minecraft:${mc.version}")
//    include(implementation("com.moulberry:mixinconstraints:${deps.mixinconstraintsVersion}")!!)!!
//    include(implementation(annotationProcessor("com.github.bawnorton.mixinsquared:mixinsquared-${loader.loader}:${deps.mixinsquaredVersion}")!!)!!)
    implementation("de.maxhenkel.voicechat:voicechat-api:${deps.voicechat_api_version}")
    // Only needed to compile the Distant Horizons hook (far terrain). Distant Horizons itself is optional.
    compileOnly("maven.modrinth:distanthorizonsapi:7.2.0")

    if (loader.isFabric) {
        implementation("net.fabricmc:fabric-loader:${deps.fabricLoaderVersion}")!!
        implementation("net.fabricmc.fabric-api:fabric-api:${deps.fabricApiVersion}+${mc.version}")
        implementation("com.terraformersmc:modmenu:${deps.modmenuVersion}")
    } else if (loader.isNeoforge) {
        "neoForge"("net.neoforged:neoforge:${deps.neoforgeVersion}")
        implementation("dev.isxander:yet-another-config-lib:${deps.yaclVersion}+${mc.version}-${loader.loader}") { isTransitive = false }
    } else if (loader.isForge) {
        "forge"("net.minecraftforge:forge:${mc.version}-${deps.forgeVersion}")

        implementation("dev.isxander:yet-another-config-lib:${deps.yaclVersion}+${mc.version}-${loader.loader}") { isTransitive = false }
    }

}

apply(from = rootProject.file("gradle/peek.gradle.kts"))

// The listening test (dev/listen): starts the game, makes it rain, moves the player about and
// records what comes out. Only built when asked for, by the "Listening test" workflow, and
// never part of the mod's jar.
if (loader.isFabric && mc.version == "26.3" && findProperty("wavefront.listen") != null) {
    fabricApi {
        configureTests {
            createSourceSet.set(true)
            modId.set("wavefront-listen")
            enableGameTests.set(false)
            enableClientGameTests.set(true)
            eula.set(true)
            clearRunDirectory.set(false)
        }
    }
    sourceSets.named("gametest") {
        java.setSrcDirs(listOf(rootProject.file("dev/listen/java")))
        resources.setSrcDirs(listOf(rootProject.file("dev/listen/resources")))
    }
    // Loom writes a description of the test mod itself; the one in dev/listen, which names the
    // test to run, is the one to keep.
    tasks.named<ProcessResources>("processGametestResources") {
        duplicatesStrategy = DuplicatesStrategy.EXCLUDE
        doLast { println("Test mod description: " + destinationDir.resolve("fabric.mod.json").readText()) }
    }
}

// mc_dep fields must be in the format 'x', '>=x', '>=x <=y'
val rangeRegex = Regex(""">=\s*([0-9.]+)(?:\s*<=\s*([0-9.]+))?""")
val exactVersionRegex = Regex("""^\d+\.\d+(\.\d+)?$""")

val modrinthId = findProperty("publish.modrinth")?.toString()?.takeIf { it.isNotBlank() }
val curseforgeId = findProperty("publish.curseforge")?.toString()?.takeIf { it.isNotBlank() }

// accessTokens should be placed in the user Gradle gradle.properties file
// for example, on Windows this would be "C:\Users\{user}\.gradle\gradle.properties"
// then add:
// modrinth.token=
// curseforge.token=
//publishMods {
//    file = project.tasks.remapJar.get().archiveFile
//
//    displayName = "${mod.name} ${mod.version}"
//    this.version = mod.version.toString()
//    changelog = project.rootProject.file("CHANGELOG.md").takeIf { it.exists() }?.readText() ?: "No changelog provided."
//    type = STABLE
//
//    modLoaders.add(loader.loader)
//
//    dryRun = modrinthId == null && curseforgeId == null
//
//    if (modrinthId != null) {
//        modrinth {
//            projectId = property("publish.modrinth").toString()
//            accessToken = findProperty("modrinth.token").toString()
//
//            if (rangeRegex.matches(mc.dep)) {
//                val match = rangeRegex.find(mc.dep)!!
//                val minVersion = match.groupValues[1]
//                val maxVersion = match.groupValues.getOrNull(2)?.takeIf { it.isNotBlank() } ?: "latest"
//
//                minecraftVersionRange {
//                    start = minVersion
//                    end = maxVersion
//                }
//            } else if (exactVersionRegex.matches(mc.dep)) {
//                minecraftVersions.add(mc.dep)
//            }
//
//            if (loader.isFabric) {
//                requires("fabric-api")
//                requires("yacl")
//                requires("modmenu")
//            } else if (loader.isNeoforge || loader.isForge) {
//                requires("yacl")
//                if (loader.isForge) {
//                    requires("kotlin-for-forge")
//                }
//            }
//        }
//    }
//
//    if (curseforgeId != null) {
//        curseforge {
//            projectId = property("publish.curseforge").toString()
//            accessToken = findProperty("curseforge.token").toString()
//
//            if (rangeRegex.matches(mc.dep)) {
//                val match = rangeRegex.find(mc.dep)!!
//                val minVersion = match.groupValues[1]
//                val maxVersion = match.groupValues.getOrNull(2)?.takeIf { it.isNotBlank() } ?: "latest"
//
//                minecraftVersionRange {
//                    start = minVersion
//                    end = maxVersion
//                }
//            } else if (exactVersionRegex.matches(mc.dep)) {
//                minecraftVersions.add(mc.dep)
//            }
//
//            if (loader.isFabric) {
//                requires("fabric-api")
//                requires("yacl")
//                optional("modmenu")
//            } else if (loader.isNeoforge || loader.isForge) {
//                requires("yacl")
//                if (loader.isForge) {
//                    requires("kotlin-for-forge")
//                }
//            }
//        }
//    }
//}

java {
    toolchain {
        languageVersion = JavaLanguageVersion.of(25)
    }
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

    manifest {
        attributes(
            "MixinConnector" to "com.redsmods.wavefront.MixinConnector"
        )
    }
}

tasks.processResources {
    val props = buildMap {
        put("id", mod.id)
        put("name", mod.name)
        put("version", mod.version)
        put("mcdep", mc.dep)
        put("description", mod.description)
        put("source", mod.source)
        put("issues", mod.issues)
        put("license", mod.license)
        put("modrinth", mod.modrinth)
        put("discord", mod.discord)
        put("yacl_version", deps.yaclVersion)
        put("voicechat_api_version",deps.voicechat_api_version)

        if (loader.isFabric) {
            put("fabric_loader_version", deps.fabricLoaderVersion)
            put("modmenu_version", deps.modmenuVersion)
        }

        if (loader.isNeoforge) {
            put("forge_version", deps.neoforgeVersion)
        }

        if (loader.isForge) {
            put("forge_version", deps.forgeVersion)
//            put("kotlin_forge_version", deps.kotlinForgeVersion)
        }
    }

    props.forEach(inputs::property)

    filesMatching("**/lang/en_us.json") { // Defaults description to English translation
        expand(props)
        filteringCharset = "UTF-8"
    }

    if (loader.isFabric) {
        filesMatching("fabric.mod.json") { expand(props) }
        exclude(listOf("META-INF/neoforge.mods.toml", "META-INF/mods.toml"))
    }

    if (loader.isNeoforge) {
        filesMatching("META-INF/neoforge.mods.toml") { expand(props) }
        exclude(listOf("fabric.mod.json", "META-INF/mods.toml"))
    }

    if (loader.isForge) {
        filesMatching("META-INF/mods.toml") { expand(props) }
        exclude(listOf("fabric.mod.json", "META-INF/neoforge.mods.toml"))
    }
}

if (stonecutter.current.isActive) {
    rootProject.tasks.register("buildActive") {
        group = "project"
        dependsOn(tasks.named("build"))
    }
}

fun <T> optionalProp(property: String, block: (String) -> T?): T? =
    findProperty(property)?.toString()?.takeUnless { it.isBlank() }?.let(block)