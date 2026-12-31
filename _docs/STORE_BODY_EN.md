Animates vanilla banners, chains, lanterns, plants, crops, cobwebs, leashes, fishing lines, and player capes on the 1/16 world voxel grid. Everything reacts to wind, water currents, gravity, and entity contact while keeping vanilla shapes, banner patterns, and resource-pack textures.

<p><img src="https://media.forgecdn.net/attachments/description/1916022/description_73dcc123-c005-41f0-ad2d-ee297571949f.gif" alt="Banners and hanging lanterns swaying on the 1/16 voxel grid with shader shadows" width="776"></p>

## Features

- **Banners and raid captain banners**: Standing (16 directions), wall (4 directions), and raid captain banners sway in wind, rain, and thunderstorms with indoor shelter detection and full pattern/dye support.
- **Hanging chains and lanterns**: Ceiling-hung chains, lanterns, and soul lanterns swing as pendulums based on chain length. Floor lanterns, horizontal chains, and floor-to-ceiling chain columns stay vanilla blocks.
- **Hanging plants and cobwebs**: Vines, glow-berry cave vines, weeping/twisting vines, hanging roots, and cobwebs sway in wind and react when entities brush past.

<p><img src="https://media.forgecdn.net/attachments/description/1916022/description_305844b3-47f1-4f48-aa1f-cb059992161e.gif" alt="Hanging chains, lanterns, soul lanterns, and glow-berry cave vines swaying in 1/16 voxels" width="776"></p>

- **3D voxel terrain blocks and modded plants**: Chains, hanging lantern links, grass, flowers, crops, sugar cane, and compatible modded cross (`X`), crop (`#`), and `ChainBlock` blocks render with 1/16 voxel depth inside terrain chunks, with a configurable block blacklist.
- **Foliage parting**: Walking or sprinting through grass, flowers, crops, and sugar cane parts them in 1/16 voxel steps. With shaders active, `AUTO` leaves static 3D plants to shader waving (set `FORCE_ON` to override).

<p><img src="https://media.forgecdn.net/attachments/description/1916022/description_8ddd76ee-9887-4406-a856-f1dbaeef5f1b.gif" alt="Walking through wheat and wildflowers parting in 1/16 voxel steps" width="776"></p>

- **Underwater plants**: Kelp, seagrass, and live cross corals sway in water currents and entity wakes (`AUTO` yields to active shader packs so static 3D plants match shader water waves).
- **Leashes and third-person fishing lines**: Leashes and third-person or other players' fishing lines hang as 1/16 voxel cords. Your own first-person fishing line stays vanilla.
- **Player capes**: Equipped capes sway as 1/16 voxel cloth and automatically yield when Wavey Capes, Physics Mod, or Cloth Cloaks is installed.
- **Configuration**: Quality presets (`OFF` / `LOW` / `STANDARD` / `HIGH`), simulation rate (`12-60 Hz`, default `20 Hz`), wind strength, entity push, block blacklist, and per-feature `AUTO` / `FORCE_ON` / `OFF` toggles via the in-game config screen (1.21.1 and 26.3) or `voxel_sway-client.toml`.

## Dependencies

- Requires [**Cubic Lib**](https://www.curseforge.com/minecraft/mc-mods/cubic-lib) (`1.0.x`).
- Fabric builds also require Fabric API and Forge Config API Port.

## Compatibility and limits

- Works on vanilla multiplayer servers with no server installation needed (safe no-op if placed in a server `mods/` folder).
- Works with Sodium and Iris shader packs, including shadow-pass silhouettes and MC 26.3 Iris pipeline mapping.
- Overlapping features automatically yield to Physics Mod, Banner Physics, Wavey Capes, and Cloth Cloaks (configurable per feature).
- Visual only; adds no blocks, items, particles, or world-save data.

<p><a href="https://www.patreon.com/KURONAMI333"><img src="https://media.forgecdn.net/attachments/description/1564253/description_0b5d69f3-bf0d-4a38-8894-6883abaa65e9.png" width="250" height="100" alt="Support my mods on Patreon"></a> <a href="https://x.com/kuronami333"><img src="https://media.forgecdn.net/attachments/description/1564253/description_0ed421f9-f6e1-4334-8e1e-fac25c804fe6.png" width="250" height="100" alt="Follow @kuronami333 on X"></a> <a href="https://www.youtube.com/channel/UCoimycJCVZmxNKyX9Vr7Apg"><img src="https://media.forgecdn.net/attachments/description/1564253/description_b953be14-e0c1-4290-b5d3-5ae75107ce90.png" width="250" height="100" alt="Watch KURONAMI on YouTube"></a></p>

<p><img src="https://media.forgecdn.net/attachments/description/1537959/description_582d8b5a-1840-40ee-b403-c361b7f74006.png" alt="Need a custom mod?" width="776" height="95"></p>

<p align="center" style="text-align: center;">Paid commissions for videos, streams and servers. Send me your idea: <a href="mailto:kuronami.mods@gmail.com">kuronami.mods@gmail.com</a></p>

<p><img src="https://media.forgecdn.net/attachments/description/1537959/description_a7712950-22d2-40cb-94f6-b8edc51870b9.png" alt="" width="776" height="56"></p>

All Rights Reserved. Free to put in any modpack, on any platform, monetised or not - no permission needed, no credit required. Source is published so you can read exactly what it does.
Bugs and questions: comment on the CurseForge page, or DM [@kuronami333 on X](https://x.com/kuronami333).
Source code: https://github.com/KURONAMI333/voxel-sway
