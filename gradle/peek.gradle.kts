// Writes down where the game's code is kept on this machine. The "Look inside Minecraft"
// workflow on GitHub uses the list to show what a class of the game contains in one version,
// which is how the differences between Minecraft versions are found.
val gameAndLibraries = project.extensions.getByType<SourceSetContainer>()["main"].compileClasspath

tasks.register("writeClasspath") {
    val classpath = gameAndLibraries
    val out = layout.buildDirectory.file("classpath.txt")
    // Some of the game's code is only put together by other build steps, so those run first.
    inputs.files(classpath)
    doLast {
        val file = out.get().asFile
        file.parentFile.mkdirs()
        file.writeText(classpath.asPath)
    }
}
