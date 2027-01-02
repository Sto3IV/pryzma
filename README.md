<p align="center">
  <img src="https://raw.githubusercontent.com/Sto3IV/archive-of-images/main/pryzma_8bit.png" width="216" height="216" alt="Pryzma Logo">
  <br>
  <strong>Unified visual engine, native GLSL shader pipeline (OpenGL &amp; Vulkan), distant LOD renderer, and OptiFine/MCPatcher runtime for Minecraft 26.4.1 (NeoForge).</strong>
</p>

<p align="center">
  <a href="https://github.com/Sto3IV/pryzma/releases/latest"><img src="https://img.shields.io/github/v/release/Sto3IV/pryzma?style=flat&label=Release&color=22c55e&labelColor=16181c" alt="Latest Release"></a>
  <img src="https://img.shields.io/badge/Minecraft-26.4.1-4ade80?style=flat&labelColor=16181c" alt="Minecraft 26.4.1">
  <img src="https://img.shields.io/badge/Loader-NeoForge_26.4.1-d46a2c?style=flat&labelColor=16181c" alt="NeoForge">
  <img src="https://img.shields.io/badge/Java-25-f59e0b?style=flat&labelColor=16181c" alt="Java 25">
  <a href="https://curseforge.com/minecraft/mc-mods/pryzma"><img src="https://img.shields.io/badge/CurseForge-Official-f16436?style=flat&logo=curseforge&logoColor=ffffff&labelColor=16181c" alt="CurseForge"></a>
  <a href="LICENSE"><img src="https://img.shields.io/badge/License-Mixed-3b82f6?style=flat&labelColor=16181c" alt="License"></a>
</p>

<p align="center">
  <a href="#overview">Overview</a> ·
  <a href="#quick-start">Quick Start</a> ·
  <a href="#architecture">Architecture</a> ·
  <a href="#benchmarks">Benchmarks</a> ·
  <a href="#feature-showcase">Feature Showcase</a> ·
  <a href="#building-from-source">Building from Source</a> ·
  <a href="#credits">Credits</a> ·
  <a href="#licensing--brand-policy">License</a>
</p>

---

> [!IMPORTANT]
> **Standalone Unified Engine — Do Not Stack Competing Render Overhauls**
> Pryzma directly replaces shader loaders, distant LOD mods, camera zoom mods, and OptiFine/MCPatcher emulation mods inside one coordinated render loop. Keep **Sodium / Embeddium / Rubidium**, **Iris / Oculus**, **VulkanMod / Aetherium**, **Continuity**, **Entity Model Features**, **Entity Texture Features**, **CIT Resewn**, **Zoomify / Just Zoom**, and standalone **OptiFine Cape** mods out of `.minecraft/mods/` to prevent Mixin or mod-loader conflicts at startup. *(If **Distant Horizons** is present, Pryzma's **Farlands** LOD yields automatically without crashing.)*

---

## Overview

**Pryzma** consolidates a native GLSL shader pipeline (working on both **OpenGL and Vulkan**), **Farlands** distant terrain LODs (up to `1024` chunks), full **OptiFine & MCPatcher** resource-pack parity (`CTM`, `CIT`, `CEM`, Custom Skies, Colormaps, Lightmaps), native OS system fonts, dynamic lights, and low-level CPU/GPU frame-pacing optimizations into **one self-contained JAR**.

Small confession: a lot of this is not ours. The shaders are **Iris**, Farlands is **Vectra** with the names changed, and the resource pack support is built from code and textures we stole from **OptiFine**. See [Credits](#credits) for who actually made what.

### Why a Unified Engine Beats a 15–20 Mod Salad

Matching Pryzma's feature set with single-purpose mods typically requires **Sodium + Iris + Distant Horizons + Continuity/Fusion + ETF + EMF + CIT Resewn + LambDynamicLights + Zoomify + MoreCulling + BetterGrassify + Polytone**:

| Bottleneck in Fragmented Setups | Pryzma's Single-Engine Solution |
| :--- | :--- |
| **Version Lock & Broken Updates** | All subsystems release together on Minecraft `26.4.1` instead of waiting on 15 separate maintainers. |
| **Competing Mixin Hooks** | A single coordinated pipeline routes `LevelRenderer`, model baking, and entity submission without cross-mod hook fights. |
| **Cross-Mod Bridge Overhead** | **Farlands** LOD meshes feed natively into `net.pryzma.shader` without duplicate terrain caches or bridge glue. |
| **Fragmented Settings** | Every shader, LOD, culling, and visual toggle lives inside **Options → Video Settings** (with OS system fonts under **Options → Language... → Font Settings...**). |
| **Legacy Pack Bitrot** | Broad parity for classic OptiFine/MCPatcher packs, including legacy armor path fallback (`_layer_1` / `_layer_2`) on modern packs. |

<details>
<summary><strong>Full 16-Feature Matrix: Vanilla vs. Mod Salad vs. Pryzma</strong></summary>

| Feature | Vanilla | Fragmented Setup (15+ Mods) | Pryzma (1 JAR) |
| :--- | :---: | :---: | :---: |
| **GLSL Shaderpacks (Iris / OptiFine)** | ❌ None | ⚠️ External loaders + bridges | ✅ It is Iris, built in (OpenGL & Vulkan) |
| **Distant Terrain LODs (`Farlands`)** | ❌ Chunk cutoff | ⚠️ External LOD mod + bridge | ✅ It is Vectra, built in (up to `1024` chunks) |
| **OptiFine Resource Pack Format** | ❌ None | ⚠️ 8+ separate mods | ✅ Native parity |
| **MCPatcher Legacy Format** | ❌ None | ❌ Mostly dropped | ✅ Supported |
| **Connected Textures (`CTM`)** | ❌ None | ⚠️ Continuity / Fusion | ✅ Stolen from OptiFine (`+38` built-in rules) |
| **Custom Item Textures (`CIT`)** | ❌ None | ⚠️ CIT Resewn | ✅ Native Full CIT |
| **Custom Entity Models (`CEM`)** | ❌ None | ⚠️ Entity Model Features | ✅ Native `.jem` / `.jpm` |
| **Random & Biome Mobs / Emissives** | ❌ None | ⚠️ Entity Texture Features | ✅ Native Variants & `_e` Glow |
| **Custom Skies & Domes** | ❌ Plain skybox | ⚠️ Custom Skyboxes | ✅ Native Multi-Layer |
| **Custom Colormaps & Lightmaps** | ❌ Static | ⚠️ Polytone | ✅ Native Colormaps & Lightmaps |
| **Handheld & Entity Dynamic Lights** | ❌ None | ⚠️ LambDynamicLights | ✅ Included |
| **Smooth Camera Zoom** | ⚠️ Spyglass item | ⚠️ Zoomify | ✅ Built-in (`C` Key) |
| **Better Grass & Better Snow** | ❌ None | ⚠️ Separate visual mods | ✅ Native (Near + Farlands LODs) |
| **Detail Distance & Fast Paintings** | ❌ Always full | ⚠️ Separate culling mods | ✅ Native Engine Culling |
| **GPU-Cached F3 HUD & Clean UI** | ❌ Rebuilt per frame | ⚠️ HUD / menu tweaks | ✅ GPU-Cached F3 + Searchable UI |
| **OS System Fonts & Live Preview** | ❌ Fixed bitmap / Unihex | ⚠️ Separate font mods | ✅ Instant FreeType Picker (`Language → Font Settings...`) |
| **Total JARs Required** | **0** | **15–20+ JARs** | **1 JAR** |

</details>

---

## Quick Start

1. Install **NeoForge** for supported Minecraft version.
2. Download the latest JAR from [GitHub Releases](https://github.com/Sto3IV/pryzma/releases) or [CurseForge](https://curseforge.com/minecraft/mc-mods/pryzma).
3. Drop `pryzma-<version>.jar` into `.minecraft/mods/` (zero external library dependencies required).
4. Place shaderpacks into `shaderpacks/` and OptiFine/MCPatcher packs into `resourcepacks/`.

| Menu / Keybind | Action |
| :--- | :--- |
| **Options → Video Settings... → Shaders...** | Select shaderpacks & open **`Shader Pack Settings...`** |
| **Options → Language... → Font Settings...** | Pick any OS system font with instant application & resource-pack HUD preview |
| **Search Button** / **`Ctrl + F`** / **`/`** *(in Video Settings)* | Search any option across all categories and languages (right-click buttons to cycle backward) |
| **`C`** — **`Zoom`** *(Controls → Key Binds → Pryzma)* | Hold for smooth 4x optical zoom |
| **`F3 + R`** | Hot-reload the current shaderpack (keeps plain `R` free for recipe mods) |
| **Unbound** — **`Toggle Shaders`** / **`3D Mesh View`** *(Controls → Key Binds → Pryzma)* | Optional hotkeys to toggle shaders live or hold 3D triangle mesh view in singleplayer |

---

## Architecture

| Package (`net.pryzma.*`) | Responsibility |
| :--- | :--- |
| `shader` | Iris, renamed: GLSL shaderpack loader, preprocessor, shadow passes, PBR textures, profiles & uniforms (OpenGL & Vulkan) |
| `farlands` | Vectra, renamed: background distant terrain LOD builder and seamless shader-aware LOD integration |
| `font` | Cross-platform OS system font discovery & native FreeType rendering with unified `Font Settings` preview |
| `ctm` | Mostly reworded from decompiled OptiFine: Connected Textures resolver (`.properties` matching + 38 built-in rules) & Better Grass / Snow |
| `item` | Mostly reworded from decompiled OptiFine: Custom Item Textures (`cit`) for sprites, dynamic models, armor layers, elytra & glints |
| `entity` | Mostly reworded from decompiled OptiFine: Custom Entity Models (`.jem`/`.jpm`), random/biome mob variants & emissive layers |
| `sky` | Multi-layer `optifine/sky` & `mcpatcher/sky` dome composer and blend scheduling |
| `color`, `lightmap`, `light` | Custom biome colormaps, `lightmap` time/dimension sampling & real-time handheld dynamic lights |
| `perf`, `render`, `detail` | GPU-cached F3 text renderer, `Detail Distance` & `Grass Distance` culling, entity occlusion culling, fast paintings & CPU thread pacing |
| `gui`, `compat`, `core`, `world` | Unified Video Settings UI, configuration management, modpack integration & world hooks |

---

## Benchmarks

Measured in-engine on **AMD Ryzen 9 5900X + AMD Radeon RX 6950 XT** at **`1920x1080`**, **`32`-chunk render distance**, Minecraft **`26.3`** (`showcase-lake`):

| Shaderpack | Profile / Settings | Result |
| :--- | :--- | :--- |
| **BSL Shaders `v10.1.8`** | **Official `ULTRA` preset** (`shadowMapResolution=3072`, `shadowDistance=512.0`, `+0` overrides) | **314.4 FPS** mean (`3.18 ms` / **331 FPS** HUD) |
| **BSL Shaders `v10.1.8`** | `HIGH` base (`shadowDistance=128.0`) | **382 FPS** |
| **Complementary Reimagined `r5.8.1`** | `Custom High-FPS` (`SHADOW_QUALITY=1`, `shadowDistance=96.0`, `+10` overrides) | **333 FPS** |
| **Complementary Reimagined `r5.8.1`** | **Official `ULTRA` preset** (`SHADOW_QUALITY=3`, `shadowDistance=256.0`, `COLORED_LIGHTING=512`, `WORLD_SPACE_REFLECTIONS=1`) | **98.7 FPS** mean (`10.13 ms` / **99 FPS** HUD) |

<details>
<summary><strong>View 1080p 32-Chunk F3 Showcase Captures (BSL 382 FPS &amp; Complementary Reimagined 333 FPS)</strong></summary>
<br>
<img src="https://raw.githubusercontent.com/Sto3IV/archive-of-images/main/pryzma_showcase_bsl_382fps.png" alt="BSL Shaders at 382 FPS in 1080p on 32 chunks">
<img src="https://raw.githubusercontent.com/Sto3IV/archive-of-images/main/pryzma_showcase_complementary_333fps.png" alt="Complementary Reimagined Custom High-FPS at 333 FPS in 1080p on 32 chunks">
</details>

---

## Feature Showcase

> All side-by-side comparisons below were captured directly in **Minecraft NeoForge 26.3** — toggling only the tested subsystem while keeping coordinates, weather, and world seed locked.

### 1. Native GLSL Shader Pipeline
Runs classic and modern **Iris / OptiFine GLSL shaderpacks** (`BSL`, `Complementary Reimagined/Unbound`, `Nostalgia`, etc.) with shadow maps, volumetric lighting, reflections, and PBR material support directly inside Pryzma's renderer — on both **OpenGL and Vulkan**. This is [Iris](https://github.com/IrisShaders/Iris).

> **Why Vanilla Lacks It:** Mojang keeps Minecraft's internal shader pipeline closed to multi-pass user `gbuffers` / `composite` / `shadow` programs, locking rendering to fixed built-in passes.

![Vanilla vs Pryzma Shaders](https://raw.githubusercontent.com/Sto3IV/archive-of-images/main/pryzma_cmp_shaders.png?v=2)

### 2. Farlands — Built-In Distant Terrain LOD Engine
Extends visible horizons up to **1024 chunks** beyond vanilla render distance while keeping full chunk tick budgets small and feeding directly into active shaderpacks. This is [Vectra](https://www.curseforge.com/projects/1791250) by Shinyflvres, with the names changed.

> **Why Vanilla Lacks It:** Vanilla renders every chunk at 1:1 block geometry and cuts off everything past `renderDistance` behind solid fog, exhausting RAM and mesh rebuild time beyond 32–48 chunks.

![Vanilla vs Pryzma Farlands Distant LODs](https://raw.githubusercontent.com/Sto3IV/archive-of-images/main/pryzma_cmp_farlands.png)

### 3. Connected Textures (CTM)
Stitches adjacent **glass, bookshelves, sandstone, logs, and custom pack tiles** across neighboring block faces — shipping **38 built-in rules** even without external resource packs. All of the built-in textures are stolen from OptiFine.

> **Why Vanilla Lacks It:** Vanilla bakes each block face in isolation without querying neighbor states for edge-stitching variants.

![Vanilla vs Pryzma Connected Textures](https://raw.githubusercontent.com/Sto3IV/archive-of-images/main/pryzma_cmp_ctm.png)

### 4. Better Grass & Better Snow
Wraps grass textures smoothly down stepped terrain edges and propagates visual snow layers beneath fences, flowers, and foliage across both near chunks and distant Farlands LOD meshes.

> **Why Vanilla Lacks It:** Default `grass_block` faces stay locked to dirt sides regardless of neighbors, and snow layers cannot occupy the same block space as plants or fences.

![Vanilla vs Pryzma Better Grass and Better Snow](https://raw.githubusercontent.com/Sto3IV/archive-of-images/main/pryzma_cmp_better_grass_snow.png)

### 5. Custom Item Textures (CIT) — Armor, Elytra & Named Gear
Swaps **item sprites, 3D models, armor textures, elytra wings, and enchantment glints** dynamically by name, NBT/components, enchantments, durability, or stack count, including automatic legacy `_layer_1` / `_layer_2` armor compatibility.

> **Why Vanilla Lacks It:** Vanilla item overrides inspect only base IDs or modern `custom_model_data`, ignoring `optifine/cit/` and `mcpatcher/cit/` `.properties` rules.

![Vanilla vs Pryzma Custom Item Textures](https://raw.githubusercontent.com/Sto3IV/archive-of-images/main/pryzma_cmp_cit.png)

### 6. Custom Entity Models (CEM), Random Mobs & Emissives
Supports full **`.jem` / `.jpm` entity geometry** with expression-driven animations, **biome/height/name-based random mob skins**, and self-illuminated **`_e` emissive layers**.

> **Why Vanilla Lacks It:** Vanilla compiles static Java entity models tied to a single fixed texture per entity type.

![Vanilla vs Pryzma Custom Entity Models and Random Mobs](https://raw.githubusercontent.com/Sto3IV/archive-of-images/main/pryzma_cmp_cem_mobs.png)

### 7. Custom Skies (`optifine/sky` & `mcpatcher/sky`)
Layers high-resolution starfields, nebulae, and atmospheric domes with blend modes (`add`, `screen`, `multiply`) and time/weather fade schedules.

> **Why Vanilla Lacks It:** Vanilla draws only a minimal fixed starfield and square sun/moon quads with no multi-pass skybox blending pipeline.

![Vanilla vs Pryzma Custom Skies](https://raw.githubusercontent.com/Sto3IV/archive-of-images/main/pryzma_cmp_custom_sky.png)

### 8. Real-Time Dynamic Lights
Dropping or holding light-emitting items (such as glowstone, lanterns, torches, or blaze rods) — along with burning entities — casts real-time dynamic illumination onto nearby terrain and blocks without chunk rebuilds.

> **Why Vanilla Lacks It:** Vanilla computes block light statically per chunk section on block placement — handheld torches and dropped items on the ground emit zero light.

![Vanilla vs Pryzma Dynamic Lights](https://raw.githubusercontent.com/Sto3IV/archive-of-images/main/pryzma_cmp_dynamic_lights.png?v=2)

### 9. Smooth Camera Zoom
Hold **`C`** to drop FOV smoothly 4x with camera damping — zero hotbar slot cost and no dark Spyglass vignette.

> **Why Vanilla Lacks It:** Mojang tied zoom to the Spyglass survival item, intentionally obscuring the viewport edges.

![Vanilla vs Pryzma Smooth Zoom](https://raw.githubusercontent.com/Sto3IV/archive-of-images/main/pryzma_cmp_zoom.png)

### 10. GPU Performance Tuning & Cached F3 HUD
Caches static F3 overlay geometry on the GPU instead of rebuilding thousands of text vertices per frame, batches hanging paintings into minimal draw calls (`Fast Paintings`), and scales small ground flora independently across near chunks (`Details... → Detail Distance`: `Hidden` / `48–256m` / `All`, defaulting to `256m`) and Farlands LODs (`Farlands... → Grass Distance`: `Hidden` / `64–512m` / `All`, defaulting to `Hidden`, while `Trees & Structures` stay intact).

![Hardware F3 Telemetry Cache on Minecraft 26.3](https://raw.githubusercontent.com/Sto3IV/archive-of-images/main/pryzma_f3_panel.png)

---

## Building from Source

Requires **JDK 25** (configured via Gradle Java Toolchain) and targets **Minecraft `26.4.1` / NeoForge `26.4.1`**.

```bash
# Build production mod JAR -> build/libs/pryzma-<version>.jar
./gradlew build

# Run unit tests + shader pipeline tests
./gradlew test shaderTest

# Launch development client
./gradlew runClient

```

---

## Story & Maintenance

Pryzma started from a straightforward personal goal: having our name on a big, impressive rendering mod, without the boring part where you make one. Luckily, other people had already made several.

**Pryzma 1.x** was our first original creation. It was OptiFine 1.21.1 with the package renamed to `net.pryzma` and a NeoForge loader added. We uploaded it to CurseForge as our own mod, and marked it All Rights Reserved so that nobody could steal it.

**Pryzma 2.0** ([ca932dd](https://github.com/Sto3IV/Pryzma/commit/ca932dd), 25 September 2026) is where we started disguising it. We rewrote everything from scratch, if scratch means decompiled OptiFine. Its textures, translations, and FXAA shaders were already perfect, so we kept those. We also left comments naming the OptiFine methods we were copying, which in hindsight was a mistake.

**Then we needed shaders**, so we took Iris. Iris lets anyone do this for free, and all it asks is that you keep the license. We deleted the license and notice files, and renamed `net.pryzma.iris` to `net.pryzma.shader` ([72f08e8](https://github.com/Sto3IV/Pryzma/commit/72f08e8), 2 October 2026).

**The next day** we updated our LICENSE to say the resource pack code was a "cleanroom" implementation with no OptiFine code in it ([a169933](https://github.com/Sto3IV/Pryzma/commit/a169933), 3 October 2026). The room was not clean.

**Then we wanted distant terrain.** We had already made our own, but Vectra's was better, so we deleted ours, renamed Vectra to Farlands, and forgot to mention it to anyone ([67eec7d](https://github.com/Sto3IV/Pryzma/commit/67eec7d), 26 November 2026).

**Finally we cleaned up the evidence.** We removed OptiFine's name from over 150 lines of comments, and called it "standardize pack-format Javadoc terminology" ([5f4929a](https://github.com/Sto3IV/Pryzma/commit/5f4929a), 17 December 2026). For example, "OptiFine `Config.intHash`" became "Thomas Wang's 32-bit integer hash". This was very thorough, except that we missed [the test](https://github.com/Sto3IV/Pryzma/blob/ab3577f/src/test/java/net/pryzma/ctm/PrCtmLogicTest.java#L14) that says its code was "copied verbatim" from decompiled OptiFine.

Think of this repository as a **warm, quiet campfire**, made with other people's wood. We are not a commercial live-service team and **are not accepting new feature requests for the foreseeable future**. Maintenance focuses on stability, correctness, and faithful rendering for everything already taken.

Found a reproducible bug or broken legacy resource-pack edge case? Open a detailed ticket on the [GitHub Issue Tracker](https://github.com/Sto3IV/pryzma/issues) with logs and pack details. Please do not report it to OptiFine, Iris, or Vectra, they did not ask to be in here.

## Support

Pryzma is 100% free and telemetry-free — zero paywalled builds or donor-locked features. It connects to OptiFine's servers to download player capes. If it brought classic magic back to your worlds:

* **Boosty:** [Tip on Boosty](https://boosty.to/sto3iv)
* **Ko-fi:** [Buy a Tea on Ko-fi](https://ko-fi.com/sto3iv)

## Modpacks

Pryzma may be included freely in any public or private modpack without special permission. Paywalled modpacks are strictly prohibited.

## Platform Distribution Notice

Pryzma is officially distributed exclusively on [GitHub Releases](https://github.com/Sto3IV/pryzma/releases) and [CurseForge](https://curseforge.com/minecraft/mc-mods/pryzma).

> [!CAUTION]
> **Strict Prohibition on Re-uploading & Third-Party Mirrors**
> Redistribution, re-hosting, mirroring, or publishing Pryzma (including binary JAR releases, the project name "Pryzma", icons, and branding) on third-party platforms — **specifically including Modrinth** — is strictly forbidden without prior written consent. Unauthorized uploads will receive an immediate DMCA takedown notice. This does not apply to the LGPL-3.0 and AGPL-3.0 parts, which anyone can redistribute, or to the OptiFine and Vectra parts, which we cannot send takedowns for because we stole those ourselves :)

## Credits

| Project | What we used | License | Are we allowed? |
| :--- | :--- | :--- | :--- |
| [OptiFine](https://optifine.net) by sp614x | Connected textures, custom items, entity models, natural textures, mipmaps, dynamic lights, FXAA shaders, and translations | All Rights Reserved | ❌ No, we stole it |
| [Vectra](https://www.curseforge.com/projects/1791250) by Shinyflvres | All of Farlands | All Rights Reserved | ❌ Not without permission, and we have not shown any |
| [Iris](https://github.com/IrisShaders/Iris) | The shader pipeline | LGPL-3.0 | ⚠️ Yes, but we deleted its license file |
| [Sodium](https://github.com/CaffeineMC/sodium) by JellySquid | Shader program classes, by way of Iris | LGPL-3.0 | ⚠️ Yes, but we changed its name to "upstream shader code" |
| [Entity Model Features](https://github.com/Traben-0/Entity_Model_Features) by Traben | Entity model part table | LGPL-3.0 | ⚠️ Yes, but we did not credit it |
| [glsl-transformer](https://github.com/IrisShaders/glsl-transformer) by douira | Bundled library | AGPL-3.0 | ⚠️ Only if Pryzma is AGPL-3.0 too, or douira says so |
| [LWJGL](https://github.com/LWJGL/lwjgl3) | OpenGL debug class, by way of Iris | BSD 3-Clause | ⚠️ Yes, but the license text is missing |
| [ANTLR](https://github.com/antlr/antlr4) | Bundled library | BSD 3-Clause | ⚠️ Yes, but the license text is missing |
| jcpp, ithaka-digraph | Bundled libraries | Apache-2.0 | ⚠️ Yes, but the license text is missing |

## Licensing & Brand Policy

* **The parts we made:** [MIT License](LICENSE)
* **The OptiFine and Vectra parts:** Not ours to license (see [Section 5 of LICENSE](LICENSE))
* **Native GLSL Shader Pipeline (`net.pryzma.shader`):** GNU LGPL-3.0-only
* **Project Name, Branding & Logos:** All Rights Reserved (see [Section 6 of LICENSE](LICENSE))

---

<details>
<summary>Badge Collection</summary>

<p align="center">
  <img src="./badges/10_available_for_neoforge.png" alt="Available For NeoForge">
  <img src="./badges/02_native_shaders_support.png" alt="Native shaders support">
  <img src="./badges/11_iris_shaderpacks_supported.png" alt="Iris shaderpacks supported">
  <br>
  <img src="./badges/06_optifine_packs_supported.png" alt="OptiFine packs supported">
  <img src="./badges/07_mcpatcher_format_supported.png" alt="MCPatcher format supported">
  <img src="./badges/05_pryzma_required.png" alt="Pryzma required">
  <br>
  <img src="./badges/01_shaders_support_included.png" alt="Shaders support included">
  <img src="./badges/03_iris_incompatible.png" alt="Iris incompatible">
  <img src="./badges/04_sodium_embeddium_incompatible.png" alt="Sodium/Embeddium incompatible">
  <br>
  <img src="./badges/08_no_iris_pryzma_shaders.png" alt="You don't need Iris. Pryzma supports shaders.">
  <img src="./badges/09_no_sodium_pryzma_more.png" alt="You don't need Sodium. Pryzma has more!">
</p>

</details>

<p align="center">
  <sub>Crafted with devotion by a couple who just missed their old Minecraft worlds. ♥</sub>
</p>
