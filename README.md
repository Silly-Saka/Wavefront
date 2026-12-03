# Wavefront

A sound physics mod for Minecraft, built on [Sound Physics Perfected](https://github.com/FalseMSP/SoundPhysicsPerfected).

Wavefront expands on Sound Physics Perfected's ray-traced audio system with more detailed sound propagation. It takes block materials, openings, distance, and the surrounding environment into account when calculating how sounds reach the player.

The goal is to make Minecraft's audio behave a bit more like real sound.

**Available for Minecraft 26.1, 26.2, and 26.3, on Fabric and NeoForge.**

| Minecraft | Fabric | NeoForge |
| --- | --- | --- |
| 26.3 | Yes | Yes |
| 26.2 | Yes | Yes |
| 26.1 (including 26.1.1 and 26.1.2) | Yes | Yes |

Each Minecraft version has its own JAR, so pick the one that matches your game. Older versions (1.21.x) and Forge aren't supported yet.

Wavefront is client-side only and doesn't need to be installed on a server.

- **Fabric:** requires [Fabric API](https://modrinth.com/mod/fabric-api). [Mod Menu](https://modrinth.com/mod/modmenu) is needed to open the settings screen.
- **NeoForge:** no other mods required. The settings open from the Config button in NeoForge's mod list.

YetAnotherConfigLib is no longer needed on either.

## Features

- **Sound occlusion** — Walls muffle sounds based on their materials and thickness. Stone, wood, wool, and other blocks affect sound differently.
- **Sound diffraction** — Sound can travel around corners and through openings instead of being completely blocked.
- **Better bass** — Low frequencies behave differently from higher frequencies. Sounds behind walls can still have a noticeable thump.
- **Speed of sound** — Distant sounds take time to reach you.
- **Doppler effect** — Moving sounds can change pitch depending on their movement relative to the player.
- **Echoes** — Large surfaces can reflect sound, including music and looping sounds.
- **Underwater audio** — Sound travels differently through water and lava, including changes to speed, volume, and direction.
- **Sound through blocks** — Footsteps, pistons, explosions, and other impacts can travel through connected solid blocks.
- **Modded block support** — Unknown blocks are assigned approximate acoustic properties based on their tags, sounds, and textures.
- **Simple Voice Chat support** — Voice audio uses the same occlusion and diffraction calculations, and voices can be Doppler-shifted when players move quickly.
- **Sound dots** — An optional accessibility view that shows sounds as marks on the surfaces they reach. Different kinds of sound get different shapes and colours, and louder sounds leave more marks.

Wavefront keeps Sound Physics Perfected's ray-traced reverb system while adding its own calculations for how sound travels through and around the world.

## Configuration

Settings are available through Mod Menu on Fabric, and through the mod list on NeoForge.

There are four quality presets: Performance, Balanced, Realism, and Overkill. Individual settings can also be changed manually, which switches to a Custom preset.

Sound dots have their own row in the settings and are off by default. They work in multiplayer, and nothing is drawn through walls.

There are also debug options for displaying sound paths and the calculated bass field in-game. These draw through walls, so they only work in singleplayer.

## Current state

Wavefront is still experimental. Version 0.1.0 contains the initial implementation, but quite a few things still need proper in-game testing.

Some calculations are approximations, and performance hasn't been thoroughly tested yet. The Realism and Overkill presets may be expensive depending on the situation.

Only the 26.3 Fabric version has actually been played. The other five (26.1 and 26.2 on Fabric, and all three NeoForge versions) have only been checked by an automated test that launches the game and confirms the mod loads, hooks into the sound engine, and reads its language file. That test can't tell whether anything sounds right.

Expect bugs, odd audio behaviour, and changes between versions.

## Building

You'll need JDK 25 and an internet connection for Gradle to download the required dependencies.

Clone the repository:

```bash
git clone https://github.com/Silly-Saka/Wavefront.git
cd Wavefront
```

Build one version by naming the Minecraft version and the mod loader:

```bash
./gradlew :26.3-fabric:build
./gradlew :26.3-neoforge:build
```

The same works for `26.2-fabric`, `26.2-neoforge`, `26.1-fabric`, and `26.1-neoforge`.

The compiled JAR should appear in that version's folder, for example:

```text
versions/26.3-fabric/build/libs/
versions/26.3-neoforge/build/libs/
```

You can also download builds from the GitHub Actions artifacts when a build has completed successfully. There is one artifact per version, named like `wavefront-26.3-fabric` or `wavefront-26.1-neoforge`.

All development happens on the `main` branch, and every version is built from the same source.

## Testing and development

The acoustics code is mostly separated from Minecraft, so some calculations can be tested without launching the game.

The repository includes self-tests for material values, diffraction, sound propagation, bass simulation, and sound through blocks.

GitHub also launches the game once for every version and mod loader after each change, to catch anything that stops the mod from loading.

Research notes and acoustic material data are available in `docs/research/`.

If you find a bug or something doesn't sound right, feel free to open an issue.

## Credits

Wavefront is based on [Sound Physics Perfected](https://github.com/FalseMSP/SoundPhysicsPerfected) by RedLife, with contributions from Souldbminer and Tellinq.

Sound Physics Perfected already uses ray tracing to simulate how sound interacts with the environment, including its reverb system. Wavefront builds on that foundation with material-based occlusion, diffraction, wave-based bass simulation, and other acoustic effects.

The original ray-traced reverb, sound interception, and voice chat integration are largely retained from Sound Physics Perfected.

The ray-traced audio approach also draws from Vercidium's *A First Look At Raytraced Audio*, and the sound dots are based on his idea of showing sound for players who can't hear it.

Wavefront's code was generated with AI assistance. The project is experimental and is being shared as-is.

## License

Wavefront is licensed under **GPL-3.0-only**.

The included Sound Physics Perfected code retains its original MIT license. See `LICENSE` and `LICENSE-Sound-Physics-Perfected.txt` for details. Both are also included inside the JAR.
