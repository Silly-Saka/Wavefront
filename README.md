# Wavefront

A sound physics mod for Minecraft, built on [Sound Physics Perfected](https://github.com/FalseMSP/SoundPhysicsPerfected).

Wavefront expands on Sound Physics Perfected's ray-traced audio system with more detailed sound propagation. It takes block materials, openings, distance, and the surrounding environment into account when calculating how sounds reach the player.

The goal is to make Minecraft's audio behave a bit more like real sound.

**Available for Minecraft 1.20 through 26.4.1, on Fabric, NeoForge, and Forge.**

| Your Minecraft version | JAR to use | Fabric | NeoForge | Forge |
| --- | --- | --- | --- | --- |
| 26.4, 26.4.1 | `26.4` | Yes | Yes | Yes |
| 26.3 | `26.3` | Yes | Yes | Yes |
| 26.2 | `26.2` | Yes | Yes | Yes |
| 26.1, 26.1.1, 26.1.2 | `26.1` | Yes | Yes | Yes |
| 1.21.11 | `1.21.11` | Yes | Yes | Yes |
| 1.21.9, 1.21.10 | `1.21.10` | Yes | Yes | Yes |
| 1.21.6, 1.21.7, 1.21.8 | `1.21.8` | Yes | Yes | Yes |
| 1.21.5 | `1.21.5` | Yes | Yes | Yes |
| 1.21.4 | `1.21.4` | Yes | Yes | Yes |
| 1.21.2, 1.21.3 | `1.21.3` | Yes | Yes | 1.21.3 only |
| 1.21, 1.21.1 | `1.21.1` | Yes | Yes | 1.21.1 only |
| 1.20.5, 1.20.6 | `1.20.6` | Yes | Yes | 1.20.6 only |
| 1.20.3, 1.20.4 | `1.20.4` | Yes | Yes | Yes |
| 1.20.2 | `1.20.2` | Yes | Yes | Yes |
| 1.20, 1.20.1 | `1.20.1` | Yes | Use the Forge JAR | Yes |

The JAR's file name ends with the version and the mod loader, for example `wavefront-0.1.2+1.21.1-fabric.jar`. Pick the one that matches your game.

Forge never made a version for Minecraft 1.20.5. NeoForge only became its own mod loader after 1.20.1, so on 1.20.1 it runs Forge mods: use the `1.20.1` Forge JAR there.

Sound dots and the two debug views need Minecraft 1.21.11 or newer. Older versions have no built-in way to draw them, so those settings are left out of the settings screen there.

On Minecraft 1.20 to 1.20.4 the game's audio library is too old to start a sound at an exact moment, so Wavefront times sounds itself there. The speed-of-sound delay, echoes and the blast wave all still work, but they are accurate to a few hundredths of a second rather than exact. That is fine for an echo. It isn't enough for the interference between two identical sounds (where they partly cancel each other out), so that effect isn't accurate on those versions.

Everything else is the same on every version.

Wavefront is a client mod: it doesn't need to be installed on a server, and it works on servers that don't have it. It can be put on a server too, for a few extras (see "On a server" below).

- **Fabric:** requires [Fabric API](https://modrinth.com/mod/fabric-api). [Mod Menu](https://modrinth.com/mod/modmenu) is needed to open the settings screen.
- **NeoForge:** no other mods required. The settings open from the Config button in NeoForge's mod list.
- **Forge:** no other mods required. The settings open from the Config button in Forge's mod list.

YetAnotherConfigLib is no longer needed on any of them.

## Features

- **Sound occlusion** — Walls muffle sounds based on their materials and thickness. Stone, wood, wool, and other blocks affect sound differently.
- **Sound diffraction** — Sound can travel around corners and through openings instead of being completely blocked.
- **Better bass** — Low frequencies behave differently from higher frequencies. Sounds behind walls can still have a noticeable thump.
- **Blast wave** — A loud bang between walls rolls in: its low rumble keeps arriving for about half a second after the bang itself. In the open it doesn't. The mod tells a bang by listening to the sound (sudden, bassy, played to carry far) rather than by its name, so bangs from other mods count too.
- **Speed of sound** — Distant sounds take time to reach you.
- **Weather and biome air** — The air follows the biome, height, weather and time of day, also for biomes from other mods. Damp air carries high notes further (rain makes far sounds crisper), cold air is slower and warm air faster, and caves have damp cave air.
- **Wet, frozen and snowy ground** — Snow, carpet and moss on a floor soak up sound; rain-soaked ground reflects more, and so does frozen ground.
- **Voices face a way** — Mobs, players and voice chat are quieter and duller from behind.
- **Water surfaces** — Ponds and lakes give echoes, and sound gets into water only from nearly straight above.
- **Hills past the render distance** — On a server running Wavefront, or with Distant Horizons installed, far gunshots and explosions behind a distant hill bend over it instead of coming straight through ground the game hasn't loaded.
- **Doppler effect** — Moving sounds can change pitch depending on their movement relative to the player.
- **Echoes** — Large surfaces can reflect sound, including music and looping sounds.
- **Underwater audio** — Sound travels differently through water and lava, including changes to speed, volume, and direction.
- **Sound through blocks** — Footsteps, pistons, explosions, and other impacts can travel through connected solid blocks.
- **Modded block support** — Unknown blocks are assigned approximate acoustic properties based on their tags, sounds, and textures.
- **Simple Voice Chat support** — Voice audio uses the same occlusion and diffraction calculations, and voices can be Doppler-shifted when players move quickly.
- **Subtitles that follow the sound** — Minecraft's own subtitles appear when a sound reaches you, go greyer for quieter sounds, and add one word when it clearly applies: (muffled), (higher-pitched), or (lower-pitched). A clear echo gets its own line marked (echo).
- **Sound dots** — An optional accessibility view that shows sounds as marks on the surfaces they reach. Different kinds of sound get different shapes and colours, and louder sounds leave more marks. Needs Minecraft 1.21.11 or newer.

Wavefront keeps Sound Physics Perfected's ray-traced reverb system while adding its own calculations for how sound travels through and around the world.

## On a server

Wavefront is a client mod: it works on any server, including vanilla ones. It can also be put on a server (optional). Players without it can still join, and get a chat message saying where to get it (`modMessage`), unless the server turns them away (`requireMod`). The server can limit Sound Dots (`soundDots`, 0 turns them off) and allow the sound-path views (`soundPaths`). It also sends players who have Wavefront the height of the ground in the chunks it has loaded past their render distance (`farTerrain`, `farTerrainRange`), so far gunshots and explosions bend over distant hills without Distant Horizons. Settings are in `config/wavefront-server.json` and can be changed with `/wavefront` from the server console or by operators in game; `/wavefront help` lists the commands.

With `serverCalculations` on (off unless the server turns it on), the server also works out how each sound it sends reaches each player with Wavefront, at the server's own quality, and sends them the answer: their game plays the sound straight away and glides to the server's answer a moment later. That helps slow computers, and players can turn it off in their settings (Let the Server Work Out Sounds). `serverCalculationsBudget` caps the time it takes from each tick (10 ms unless changed), and it never makes the server load land. The server's physics settings are its own `config/Wavefront.json5`, if it has one. `/wavefront testSound` works out one sound and says how long it took.

With `vanillaPlayers` on (also off unless turned on), players without Wavefront get the server's worked-out sound in the way Sound Physics Perfected changes a sound: it comes from the direction it really arrives from, is as loud as Wavefront would play it (quieter behind walls), arrives late by the time sound takes to travel, and has up to four echoes. Their game cannot muffle a sound, so it is quieter through a wall but not duller.

## Configuration

Settings are available through Mod Menu on Fabric, and through the mod list on NeoForge and Forge.

There are four quality presets: Performance, Balanced, Realism, and Overkill. Individual settings can also be changed manually, which switches to a Custom preset.

Subtitles Follow Sound is on by default and only matters when Minecraft's own Show Subtitles option is on. It keeps the game's subtitle box and wording, so resource packs and other subtitle mods still apply. With sound dots on, each subtitle takes the colour of its dots.

Sound dots have their own row in the settings and are off by default. They work in multiplayer, and nothing is drawn through walls.

Automatic Quality lets the mod run lighter for a while when it is getting in the way of the game, and go back to your settings when things calm down. It is on in the Performance and Balanced presets and off in Realism and Overkill. Show Timings puts one line above the hotbar saying what the mod is costing and what Automatic Quality is doing.

There are also debug options for displaying sound paths and the calculated bass field in-game. These draw through walls, so they only work in singleplayer.

## Current state

Wavefront is still experimental. Version 0.1.0 was the first release. It contains the initial implementation, but quite a few things still need proper in-game testing.

Some calculations are approximations, and performance hasn't been thoroughly tested yet. The Realism and Overkill presets may be expensive depending on the situation.

Only the 26.3 Fabric version has actually been played. The other forty-three JARs have only been checked by an automated test that launches the game and confirms the mod loads, hooks into the sound engine, and finds its settings text. That test can't tell whether anything sounds right, and it never opens the settings screen.

Where one JAR covers several Minecraft versions, the test runs on the newest of them. So the `1.21.8` JAR is tested on 1.21.8, not on 1.21.6 or 1.21.7. The `26.4` JAR is the other way round: it is built and tested on 26.4, the oldest it covers, because a NeoForge JAR built on 26.4.1 would refuse to load on 26.4. Its code was also built and started once on 26.4.1, on all three loaders, as a client and as a server.

Two cases could not be tested at all, because the game would not start on the test machine there even without the mod: Forge on Minecraft 1.20 (as opposed to 1.20.1), and NeoForge on 1.20.1. The `1.20.1` Forge JAR is built to run on both, but nothing has confirmed it.

Expect bugs, odd audio behaviour, and changes between versions.

## Building

You'll need an internet connection for Gradle to download the required dependencies, and a JDK: JDK 25 for the Minecraft 26 versions, and JDK 25 plus an older one for the rest (Gradle itself runs on 25): JDK 21 for Minecraft 1.20.5 to 1.21.11, JDK 17 for 1.20 to 1.20.4. The Forge builds for 1.20 to 1.20.4 also ask for JDK 8.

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

The same works for every row in the table above, such as `1.21.1-fabric`, `1.21.11-neoforge`, or `26.3-forge`.

Gradle sets up every Minecraft version before it builds one, which takes a while the first time. To set up only the one you're building, add `-Pwavefront.only=` with the same name:

```bash
./gradlew :1.21.1-fabric:build -Pwavefront.only=1.21.1-fabric
```

The compiled JAR should appear in that version's folder, for example:

```text
versions/26.3-fabric/build/libs/
versions/26.3-neoforge/build/libs/
```

You can also download builds from the GitHub Actions artifacts when a build has completed successfully. There is one artifact per version, named like `wavefront-26.3-fabric` or `wavefront-1.21.1-neoforge`.

All development happens on the `main` branch, and every version is built from the same source.

## Testing and development

The acoustics code is mostly separated from Minecraft, so some calculations can be tested without launching the game.

The repository includes self-tests for material values, diffraction, sound propagation, bass simulation, and sound through blocks.

GitHub also launches the game once for every version and mod loader after each change, to catch anything that stops the mod from loading. The Fabric JARs for Minecraft 1.20 and 1.21, and the Forge JARs for 1.20 to 1.20.4, are launched the way a player would have them: the real game with the finished JAR in its mods folder.

There is also a listening test (the "Listening test" workflow, code in `dev/listen/`). It starts Minecraft 26.3 with Fabric and the mod, makes it rain, and stands, walks and sprints a test player about on a grassy terraced hillside, with lightning now and then, first with the weather left to vanilla and then with Wavefront. The game's sound is written to a file instead of a sound card, measured part by part (loudness, how much it jumps, dips, clicks), and kept to download and listen to. It is how faults that only show while moving are found without a person at the game. It cannot tell whether something sounds good, only whether it is steady and how it compares with vanilla.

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
