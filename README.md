# Voxel Sway

Client-side 1/16 grid-locked voxel physics for vanilla and modded blocks, powered by [Cubic](https://github.com/KURONAMI333/cubic).

<p><img src="https://media.forgecdn.net/attachments/description/1916022/description_73dcc123-c005-41f0-ad2d-ee297571949f.gif" alt="Banners and hanging lanterns swaying on the 1/16 voxel grid with shader shadows" width="776"></p>

Animates banners, raid captain head banners, hanging chains and lanterns, hanging plants, underwater plants, cobwebs, grass/flower/crop foliage parting, static 3D voxel blocks, leashes, third-person fishing lines, and player capes on the 1/16 world block grid while keeping vanilla patterns and resource-pack textures.

<p><img src="https://media.forgecdn.net/attachments/description/1916022/description_305844b3-47f1-4f48-aa1f-cb059992161e.gif" alt="Hanging chains, lanterns, soul lanterns, and glow-berry cave vines swaying in 1/16 voxels" width="776"></p>
<p><img src="https://media.forgecdn.net/attachments/description/1916022/description_8ddd76ee-9887-4406-a856-f1dbaeef5f1b.gif" alt="Walking through wheat and wildflowers parting in 1/16 voxel steps" width="776"></p>

## Features

- **Banners and raid captain banners**: Standing (16 directions), wall (4 directions), and raid captain banners sway in wind, rain, and thunderstorms with indoor shelter detection.
- **Hanging chains and lanterns**: Ceiling-hung chains, lanterns, and soul lanterns swing as pendulums based on chain length. Floor lanterns, horizontal chains, and floor-to-ceiling chain columns stay vanilla blocks.
- **3D voxel terrain blocks and modded plants**: Chains, lantern links, cross (`X`) plants, crop (`#`) blocks, and compatible modded plant/chain blocks render with 1/16 voxel depth inside terrain chunks, with a configurable blacklist.
- **Foliage parting, hanging plants, underwater plants, and cobwebs**: Grass, flowers, crops, sugar cane, vines, glow-berry vines, weeping/twisting vines, hanging roots, kelp, seagrass, live corals, and cobwebs react to wind, water currents, and passing entities. Under active shader packs, `AUTO` leaves static 3D plant shells to shader waving.
- **Leashes and third-person fishing lines**: Leashes and third-person or other players' fishing lines hang as 1/16 voxel cords. Your own first-person fishing line stays vanilla.
- **Player capes**: Equipped capes sway in 1/16 voxel space and automatically yield to Wavey Capes, Physics Mod, and Cloth Cloaks.
- **Configuration**: Quality presets (`OFF` / `LOW` / `STANDARD` / `HIGH`), simulation rate (`12-60 Hz`, default `20 Hz`), wind strength, entity push, vanilla shading mode, block blacklist, and per-feature toggles via the in-game config screen (1.21.1 and 26.3) or `voxel_sway-client.toml`.

## Requirements

- [Cubic Lib](https://www.curseforge.com/minecraft/mc-mods/cubic-lib) (`>= 1.0.0 < 2.0.0`)
- Fabric builds also require Fabric API and Forge Config API Port.

## License

All Rights Reserved. Free to put in any modpack, on any platform, monetised or not - no permission needed, no credit required. Source is published so you can read exactly what it does. See [LICENSE](LICENSE).

## Bugs and questions

Comment on the CurseForge page, or DM [@kuronami333 on X](https://x.com/kuronami333).
