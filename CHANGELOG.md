# Changelog

Each released version has its own heading. Once a version has been uploaded, its number is never
used again: the next update, however small, goes under the next number (0.1.1, 0.1.2, 0.1.3).

## 0.1.1 (not released yet)

- Now also for Minecraft 1.20 to 1.20.6, on Fabric, NeoForge and Forge: eleven more JARs, forty-one in all. On 1.20 and 1.20.1 the Forge JAR is the one for NeoForge too, because NeoForge only split off from Forge after that. Forge never made a version for 1.20.5.
- On Minecraft 1.20 to 1.20.4 the game's audio library cannot start a sound at an exact moment, so the mod waits and starts it itself. The speed-of-sound delay, echoes and the blast wave work there, accurate to a few hundredths of a second. Interference between two identical sounds needs exact timing, so it is not accurate on those versions.
- The same fallback now covers unusual audio set-ups on newer versions. Before, those lost the delay, the echoes and the blast wave altogether.
- Blast Wave (on by default, needs Bass Waves): a loud bang between walls now rolls in. The bass simulation works out how much of the bang's low rumble keeps arriving in the half second after it, and the mod adds that as up to four bass-only repeats. Open ground gets none, and neither does a long straight tunnel with open ends. Applies to explosions, thunder, firework blasts and any other short sound played very loud. Has a strength setting. At most eight repeats play at once.
- Blast Wave now tells a bang by listening to the sound instead of going by its name. The first time a short sound is played, its recording is measured in the background: how suddenly it starts, how much bass it has, and how far the game plays it to carry. A sound that is sudden, bassy and powerful gets a blast wave, whatever mod it comes from and whatever it is called, and a smaller bang gets a smaller one. A loud sound that is no bang, such as a horn, no longer gets one. Explosions, thunder and firework blasts still always count. Where a mod keeps its sounds somewhere the game's files are not, the old rule of name and loudness is used. The measurements are kept in `wavefront-sound-measurements.txt` next to the settings file.
- Fixed: rain cut in and out while walking or sprinting, and was muffled even in the open. Three causes, found by recording the game's sound while a test player stood, walked and sprinted in the rain on a terraced hillside:
  - The game places each rain sound inside the block the rain lands on, so nearly all of it had earth between it and your ears. Each rain sound stands for the rain over the area around it, so it is now heard from a block above where it lands (above the surface, for water). On uneven ground the share of rain sounds hidden behind a step went from a third to an eighth.
  - While you moved, every rain sound still playing was worked out again five times a second and flipped between clear and muffled. Each one now keeps what it was worked out to be when it started; the rain as a whole follows you through the new drops.
  - When a sound came out from behind something, its filter jumped most of the way back in a single tick. Filter changes now glide in decibels, taking as long to come back as to fade, and a sound worked out again glides to where it is heard from instead of jumping. This applies to every sound.
- Fixed: a hiss and crackle after thunder and under rain. The reverb was meant to follow your surroundings, but its settings never reached the audio system (a fault carried over from Sound Physics Perfected): every sound, outdoors as much as indoors, went into the start-up reverb, a medium room with a fifteen-second tail. The reverb is now worked out once from each finished round of rays and moved towards the new settings at most twice a second, so it changes smoothly between a field and a cave.
- Fixed: sounds with a beat stuttered (a note block, footsteps while moving). Every sound is worked out in the background before it plays, in rounds, and the sounds of a round all started together when it finished, so evenly spaced sounds came out bunched in pairs with gaps between. Each sound is now timed from when the game made it, held back by the same short time as every other sound, so the spacing is kept. In the listening test, a note block playing every 0.4 s went from three in four notes more than 50 ms off to about one in twenty while walking, as in vanilla. Show Timings shows how long sounds are being held.
- Fixed: with Directional Audio on, the audio lagged and stuttered whenever rain and anything else were playing. Every sound the mod plays had its loudness, pitch, position, filter, extra bass and reverb share sent to the audio system again on every tick, changed or not, and each time the audio system works the sound out afresh (with Directional Audio, how it reaches each ear). Only real changes are sent now: in the listening test, about 1,500 to 2,000 updates a second in the rain were left out and 40 to 130 sent.
- Fixed: a sound the mod does not work on (a menu click, a blacklisted sound) could come out muffled if it was given an audio source a muffled sound had used.
- Fixed: with rain and mobs, rain and moving, or rain and lightning, all sound came late, as if only the audio were lagging. A sound that was ready still waited until a whole round of background work had finished before it started. Ready sounds now start at the next frame, and new sounds have workers of their own so they never queue behind sounds already playing. Sounds are never held back more than 0.15 s to keep their rhythm.
- Fixed: with Directional Audio on, the audio lagged and stuttered once many sounds played at once (rain with mobs, moving or lightning), while the game itself ran smoothly. Directional Audio works out every sound separately for each ear, and on a player's computer it kept up with about 90 sounds at once but fell to about 60% of real time at 130: the audio fell behind. On top of the game's own sounds the mod plays echo copies (one for each wall, floor or ceiling a sound bounces off) and blast-wave copies. Now:
  - Rain gets no echo copies. Its echoes come from everywhere at once, so they are its reverb, which it keeps.
  - Echo and blast-wave copies are only added while fewer than 72 sounds are playing with Directional Audio on, or 160 with it off. When not all of a sound's echoes fit, the loudest are kept.
  - If the audio is measured falling behind, no copies are added for the next three seconds.
  - The sounds the game asked for always play.
- Show Timings shows how many of the sounds playing are the mod's echo and blast-wave copies, says "resting" while copies are held back because the audio fell behind, and, with 40 or more playing, names the three sounds most of them are.
- Show Timings uses shorter labels and leaves off whatever does not fit across the screen, instead of running off both sides.
- New sounds are worked out straight away, each on its own, instead of waiting for the next round of background work. A round also casts the reverb rays, and how long it takes swings with moving, turning and how busy the game is, so the wait before a sound could play kept changing: heard as stutter on starting to move, on changing direction or speed, and on the first lightning strikes. A new sound now waits about one tick, every time. In the listening test, the time sounds are held back to keep their rhythm went from about 0.3 s to about 0.18 s on the slow test machine.
- The hold that keeps sounds in rhythm changes slowly, never at once. When it jumped, every sound fell silent for the difference, which was heard as stutter whenever turning or moving made the game busier for a moment. It covers four in five recent waits and is never more than 0.3 s.
- Fixed: sound cutting in and out with lightning close by. Lightning came out about 10 dB louder than vanilla, enough to set off the game's loudness limiter, which turns every sound down and up again. Lightning no longer gets the mod's extra bass and echo copies (its recordings already hold their own rumble and echoes), and with Directional Audio on, sounds are no longer given a size (with it on, a big source close by was sent whole to both ears).
- Note blocks and other music never get the blast wave.
- Rain and thunder are given a size. The audio system treats every sound as a point, and a point beside you is heard in one ear only. A rain sound now spreads over about 4 blocks each way (it stands for the rain around it) and thunder over about 24 (the whole bolt). In the listening test, close thunder went from about 24 dB louder in one ear than the other to about 11.
- Fixed: thunder cut in and out, and some strikes made no sound at all. The game places thunder where the bolt hits the ground, and a straight line to there runs through every hill and tree on the way. Thunder is now placed up the bolt, at the lowest point you have a clear line to. Indoors and underground it is still muffled by what is over you.
- Less wasted work: a short sound too far away to be heard at all is no longer worked out. The usual case is rain: the game plays about seven rain sounds a second on the surface near you, and deep in a mine every one of them used to be worked out and then played at no volume. Nothing changes in what you hear.
- Thunder is now always worked out, even beyond the Processing Range, so a far strike still arrives after its flash, dulled by the distance and muffled indoors. Before, thunder further off than the range (200 blocks by default) arrived at once and unmuffled.
- Show Timings: one line above the hotbar, once a second, saying what the mod costs: time on the game's own thread, sounds worked out and how long each took, how long the background rounds of work take, the last bass run, background processor use, frame rate.
- Fixed: sounds that simply played to the end were never taken off the mod's list of playing sounds, so the list grew for as long as the game ran (by about seven a second in the rain). Finished sounds are now cleared once a second.
- Automatic Quality (on in Performance and Balanced, off in Realism and Overkill): when the mod itself is getting in the way of the game, it steps down to no heavier than Balanced, then no heavier than Performance, and steps back up when things calm down. A low frame rate with another cause does not trigger it. Saved settings are never changed.
- Fixed: a double chest sounded muffled, and as if it came from the wrong side, when heard from one of its two sides. Its sound starts exactly between the two halves, and one half was being counted as a wall in front of it.
- Fixed: the underwater hum and the background loops of some biomes were treated as if they came from one spot in the world (the block at 0, 0, 0). Close to that spot, or with Processing Range set to unlimited as in Overkill, they came out muffled or silent. Sounds the game places around your head, not somewhere in the world, are now left alone.
- Fixed: a long description in the settings screen ran off the top of the window. The screen now draws the descriptions itself, in a box that gets wider as the text gets longer and always stays inside the window.
- Show Sound Paths and Show Bass Field are greyed out while on a server or in a world opened to LAN, and hovering them says why. Before, they could be switched on there and simply did nothing.

## 0.1.0

Released 4 December 2026.

First version, forked from Sound Physics Perfected 1.17.7 (26.x branch).

- Added the acoustic block database (41 materials, 8 bands, every 26.3 block).
- Added occlusion from real block shapes and materials, with a Wall Strength setting.
- Added partly open blocks (bars, fences, grates) and ignored non-solid blocks.
- Added edge diffraction with up to three routes per sound.
- Opening size: narrow gaps pass less bass than wide ones.
- The per-sound filter can now cut bass as well as treble.
- Blocked sounds now appear to come from the edge or opening they travelled through.
- Voice chat uses the same occlusion and diffraction.
- Speed-of-sound delay with sample-exact start times, which also gives interference between identical sounds started together.
- Air absorption over distance.
- Doppler shift for moving listeners and moving sound sources.
- Distinct echoes off large flat surfaces, as delayed copies placed in the surface's direction. Music and looping sounds echo too.
- Water and lava: faster travel, a loss at each surface crossing, duller and less directional hearing when submerged, and Doppler scaled to the listener's medium.
- Sound through blocks: steps, pistons, doors, block breaking and explosions are heard as thuds through floors and walls. Settings: Sound Through Blocks, Thud Strength, Thud Range.
- Blocks from other mods count as partly open when a fifth or more of their texture is see-through (Guess Openness From Textures).
- Doppler now covers short sounds from things that move: a footstep or a growl is shifted by how fast the player or creature that made it is moving. Before, only sounds that follow their source while playing (minecarts, elytra) and your own movement counted.
- Subtitles Follow Sound (on by default): Minecraft's own subtitles appear when the sound arrives instead of when it is made, are greyer for quieter sounds, and get one word in brackets when it clearly applies: (muffled) when walls dulled the sound, (higher-pitched) or (lower-pitched) when movement shifted its pitch by more than about 2 percent, or 1.5 percent when it is the sound's maker that is moving (someone sprinting at you). Your own walking and running never trigger it. A sound's echoes no longer refresh its own line: a clear echo gets one line marked (echo), shared by all of that sound's echoes, and faint echoes get none. With Sound Dots on, a line takes the colour of its dots. The subtitle box and its wording stay the game's own.
- Forge builds: ten JARs covering 1.21.1 to 26.3 (1.21.1, 1.21.3, 1.21.4, 1.21.5, 1.21.6-1.21.8, 1.21.9-1.21.10, 1.21.11, 26.1, 26.2, 26.3). Same source and features as the NeoForge JARs. The settings open from the Config button in Forge's mod list. None has been played; each is launched by the automated test.
- Minecraft 1.21 builds, on Fabric and NeoForge: seven JARs per loader covering 1.21 to 1.21.11 (1.21-1.21.1, 1.21.2-1.21.3, 1.21.4, 1.21.5, 1.21.6-1.21.8, 1.21.9-1.21.10, 1.21.11). Same source and same features as 26.3, with one exception: Sound Dots, Show Sound Paths and Show Bass Field need 1.21.11 or newer, because older versions have nothing to draw them with. None of these has been played; each is launched by the automated test.
- Minecraft 26.1 and 26.2 builds, on Fabric and NeoForge, made from the same source as 26.3. That makes six jars: 26.1, 26.2 and 26.3, each for Fabric and NeoForge. The automated launch test runs for all of them. Only 26.3 on Fabric has been played.
- NeoForge 26.3 build, made from the same source as the Fabric one. An automated test launches it on GitHub and checks that the mod loads, its five hooks go into the sound engine, the sound engine starts and the language file reads. It has not been played.
- YetAnotherConfigLib is no longer needed. Wavefront reads and writes its own settings file, the same `Wavefront.json5` as before, so existing settings carry over.
- Voice Doppler: other players' voices shift in pitch as you and they move, with a guard that eases the shift off before a live voice can run dry. On for Realism and Overkill.
- Sound Dots: sounds leave marks on the surfaces they reach, for playing without hearing. Shape and colour show the kind of sound, the number shows how loud it is to you. Works on servers; nothing is drawn through walls. The idea is from Vercidium's ray-traced audio work.
- Show Sound Paths and Show Bass Field draw what the mod worked out, in the world. They only work in singleplayer worlds that are not open to LAN, because the lines show through walls.
- Bass waves: the lowest notes (around 63 and 125 Hz) come from a wave simulation of the blocks round the listener, run on background threads. Settings: Bass Waves, Bass Wave Strength, Bass Wave Detail, Bass Wave Range.
- Full Bass: bass can be louder than the rest of a sound, through a second effect channel. Sounds behind walls and round corners keep their thump. Applies to voice chat too.
- The game no longer waits for sound calculations: they run on worker threads with a time limit per round (Search Time). Sounds from the same spot share one calculation, and tightening a route is capped at 400 line checks.
- Own settings screen: a Quality switch and expandable rows for Walls, Diffraction, Reverb, Voice chat and General. Every setting is in these rows.
- Performance, Balanced and Realism are fixed presets covering every setting; changing one asks first, then switches to Custom starting from that preset.
- Defaults are the most realistic values.
- Overkill quality preset: every accuracy setting at its limit.
- Looping sounds gain and drop echoes while they play, so a moving minecart echoes off walls it reaches.
- Rough Surface Echoes setting (on in Overkill): uneven surfaces echo, weakened by roughness and gaps.
- Echoes stay in the direction of their surface as the listener moves, and echoes of moving sounds get their own Doppler shift.
- Leaves and other blocks that let sound through no longer echo like solid walls.
- Every tooltip says how the setting affects realism and performance, with a recommended value for each.
- Plain-language tooltips on the main settings.
- New icon.
