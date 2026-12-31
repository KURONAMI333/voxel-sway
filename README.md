# Voxel Sway

Client-side grid-locked voxel physics for vanilla and modded blocks, powered by [Cubic](https://github.com/KURONAMI333/cubic).

<p><img src="https://media.forgecdn.net/attachments/description/1916022/description_73dcc123-c005-41f0-ad2d-ee297571949f.gif" alt="Banners and hanging lanterns swaying on the 1/16 voxel grid with realtime shader shadows" width="776"></p>

Brings banners, raid captain head banners, hanging chains & lanterns, hanging plants, underwater plants, cobwebs, grass/flower/crop foliage parting, static 3D voxel blocks, leashes, third-person fishing lines, and player capes to life on the crisp 1/16 world block grid — preserving real vanilla patterns and resource-pack textures while staying safe for vanilla servers and shader packs.

<p><img src="https://media.forgecdn.net/attachments/description/1916022/description_305844b3-47f1-4f48-aa1f-cb059992161e.gif" alt="Hanging chains, lanterns, soul lanterns, and glow-berry cave vines swaying in 1/16 voxels" width="776"></p>
<p><img src="https://media.forgecdn.net/attachments/description/1916022/description_8ddd76ee-9887-4406-a856-f1dbaeef5f1b.gif" alt="Walking through golden wheat and wildflowers parting smoothly in 1/16 voxel steps" width="776"></p>

## Features

- **Banners & Raid Captain Head Banners**: Floor (16 directions), wall (4 directions), and raid captain banners billow smoothly in weather-driven gusts with indoor shelter detection.
- **Hanging Chains & Lanterns**: Free-hanging ceiling chains, lanterns, and soul lanterns swing as pendulums according to chain length; floor lanterns, horizontal chains, and floor-to-ceiling chain columns stay untouched vanilla blocks.
- **Static 3D Voxel Blocks & Modded Cross/Crop Auto Support**: Chains, lantern links, cross (`X`) plants, crop (`#`) blocks, and compatible modded plant/chain blocks gain 1/16 voxel 3D depth in terrain chunks with a configurable blacklist.
- **Foliage Parting, Hanging Plants, Underwater Plants & Cobwebs**: Grass, flowers, crops, sugar cane, vines, glow-berry vines, weeping/twisting vines, hanging roots, kelp, seagrass, live corals, and cobwebs react to wind, water currents, and passing entities. Under active shader packs, `AUTO` keeps static 3D plant shells synchronized with shader waving.
- **Leashes & Third-Person Fishing Lines**: Leashes and third-person / other-player fishing lines render as 1/16 world-aligned voxel cords; first-person fishing line stays vanilla for clear visibility.
- **Player Capes**: Equipped capes sway in 1/16 voxel space with automatic compatibility yield for Wavey Capes, Physics Mod, and Cloth Cloaks.
- **Configuration**: Quality presets (`OFF` / `LOW` / `STANDARD` / `HIGH`), simulation rate (`12–60 Hz`, default `20 Hz`), wind strength, entity push, vanilla shading mode, block blacklist, and per-feature toggles — available via the in-game config screen on MC 1.21.1 & 26.3 (NeoForge / Fabric) and via `voxel_sway-client.toml` across all supported versions including MC 1.20.1.

## Requirements

- [Cubic Lib](https://www.curseforge.com/minecraft/mc-mods/cubic-lib) (`>= 1.0.0 < 2.0.0`)
- Fabric builds also require Fabric API and Forge Config API Port.

## License

All Rights Reserved. Free to put in any modpack, on any platform, monetised or not - no permission needed, no credit required. Source is published so you can read exactly what it does. See [LICENSE](LICENSE).

## Bugs & Questions

Comment on the CurseForge page, or DM [@kuronami333 on X](https://x.com/kuronami333).
