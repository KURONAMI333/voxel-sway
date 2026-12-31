Vanilla banners, hanging chains and lanterns, vines, kelp, cobwebs, grass, crops, leashes, fishing lines, and player capes respond to wind, currents, gravity, and entity contact — voxelized onto the crisp 1/16 world block grid instead of smooth slanted meshes.

<p><img src="https://media.forgecdn.net/attachments/description/1916022/description_73dcc123-c005-41f0-ad2d-ee297571949f.gif" alt="Banners and hanging lanterns swaying on the 1/16 voxel grid with realtime shader shadows" width="776"></p>

Every moving object keeps its real vanilla shape, patterns, and resource-pack textures while swaying in coherent gusts, rain, and thunderstorms, with automatic indoor shelter detection, realtime shader shadows, and configurable simulation rate (default 20 Hz).

## Features

- **Banners and Raid Captain head banners** — Floor (16 directions), wall (4 directions), and raid captain banners billow in the wind while preserving every vanilla pattern, dye layer, and resource-pack texture.
- **Hanging chains and lanterns** — Free-hanging ceiling chains, lanterns, and soul lanterns swing like pendulums according to chain length; floor lanterns, horizontal chains, and floor-to-ceiling chain columns stay untouched vanilla blocks.
- **Hanging plants & cobwebs** — Vines, glow-berry cave vines, weeping/twisting vines, hanging roots, and cobwebs sway in the breeze and react when entities brush past.

<p><img src="https://media.forgecdn.net/attachments/description/1916022/description_305844b3-47f1-4f48-aa1f-cb059992161e.gif" alt="Hanging chains, lanterns, soul lanterns, and glow-berry cave vines swaying in 1/16 voxels" width="776"></p>

- **Static 3D voxel blocks & modded cross-block auto support** — Chains, hanging lantern links, grass, flowers, crops, sugar cane, and compatible modded cross (`X`), crop (`#`), and `ChainBlock` blocks gain crisp 1/16 voxel depth directly inside terrain chunks, with a configurable block blacklist.
- **Grass, flower, and crop foliage parting** — Walking or sprinting through nearby grass, flowers, crops, and sugar cane parts them smoothly in 1/16 voxels. Under active shader packs, `AUTO` keeps static 3D shells synced with shader wind waving (overrideable with `FORCE_ON`).

<p><img src="https://media.forgecdn.net/attachments/description/1916022/description_8ddd76ee-9887-4406-a856-f1dbaeef5f1b.gif" alt="Walking through golden wheat and wildflowers parting smoothly in 1/16 voxel steps" width="776"></p>

- **Underwater plants** — Kelp, seagrass, and live cross corals sway in underwater currents and entity wakes (`AUTO` yields cleanly to active shader packs so static 3D shells match shader water waves).
- **Leashes and third-person fishing lines** — Leashes and third-person or other players' fishing lines drape as 1/16 world-aligned voxel cords with natural sag; your own first-person fishing line stays vanilla for an unobstructed view.
- **Player capes** — Equipped capes ripple in the wind as 1/16 voxel cloth and automatically yield to Wavey Capes, Physics Mod, or Cloth Cloaks when installed.
- **Per-feature toggles and quality control** — Tune quality presets (`OFF` / `LOW` / `STANDARD` / `HIGH`), simulation rate (`12–60 Hz`), wind strength, entity push, block blacklist, and per-feature `AUTO` / `FORCE_ON` / `OFF` toggles via the in-game config screen (MC 1.21.1 / 26.3 NeoForge & Fabric) or `voxel_sway-client.toml` (all versions including MC 1.20.1).

## Dependencies

- Requires [**Cubic Lib**](https://www.curseforge.com/minecraft/mc-mods/cubic-lib) (`1.0.x`) — shared realtime grid-locked voxel animation, physics, and wind library.
- Fabric builds also require Fabric API and Forge Config API Port.

## Compatibility and limits

- Client-side only; works on vanilla multiplayer servers without server installation (safe no-op if placed in a server `mods/` folder).
- Supports Sodium and Iris shader packs (including MC 26.3 Iris pipeline mapping) with shadow-pass silhouette meshing and true face normals.
- Automatically yields overlapping features when Physics Mod, Banner Physics, Wavey Capes, or Cloth Cloaks is detected (configurable per feature).
- Pure visual voxelization of existing blocks and entities; adds no new blocks, items, particles, or world-save data.

<p><a href="https://www.patreon.com/KURONAMI333"><img src="https://media.forgecdn.net/attachments/description/1564253/description_0b5d69f3-bf0d-4a38-8894-6883abaa65e9.png" width="250" height="100" alt="Support my mods on Patreon"></a> <a href="https://x.com/kuronami333"><img src="https://media.forgecdn.net/attachments/description/1564253/description_0ed421f9-f6e1-4334-8e1e-fac25c804fe6.png" width="250" height="100" alt="Follow @kuronami333 on X"></a> <a href="https://www.youtube.com/channel/UCoimycJCVZmxNKyX9Vr7Apg"><img src="https://media.forgecdn.net/attachments/description/1564253/description_b953be14-e0c1-4290-b5d3-5ae75107ce90.png" width="250" height="100" alt="Watch KURONAMI on YouTube"></a></p>

<p><img src="https://media.forgecdn.net/attachments/description/1537959/description_582d8b5a-1840-40ee-b403-c361b7f74006.png" alt="Need a custom mod?" width="776" height="95"></p>

<p align="center" style="text-align: center;">Paid commissions for videos, streams and servers. Send me your idea: <a href="mailto:kuronami.mods@gmail.com">kuronami.mods@gmail.com</a></p>

<p><img src="https://media.forgecdn.net/attachments/description/1537959/description_a7712950-22d2-40cb-94f6-b8edc51870b9.png" alt="" width="776" height="56"></p>

All Rights Reserved. Free to put in any modpack, on any platform, monetised or not - no permission needed, no credit required. Source is published so you can read exactly what it does.
Bugs and questions: comment on the CurseForge page, or DM [@kuronami333 on X](https://x.com/kuronami333).
Source code: https://github.com/KURONAMI333/voxel-sway
