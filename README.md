<p align="center">
  <img src="https://raw.githubusercontent.com/Sto3IV/archive-of-images/main/pryzma_8bit.png" width="280" alt="Pryzma Logo">
  <br>
  <a href="https://curseforge.com/minecraft/mc-mods/pryzma"><img src="https://img.shields.io/badge/CurseForge-Available-f16436?style=flat&logo=curseforge&logoColor=ffffff&labelColor=16181c" alt="CurseForge"></a>
  <img src="https://img.shields.io/badge/Loader-NeoForge_26.3-d46a2c?style=flat&labelColor=16181c" alt="NeoForge">
  <img src="https://img.shields.io/badge/Architecture-All--in--One_Engine-3b82f6?style=flat&labelColor=16181c" alt="All-in-One Engine">
</p>

<!-- I apologize for the HTML but it looks so pretty :) -->

# About Pryzma

**Pryzma** is a standalone visual engine, native GLSL shader pipeline, distant terrain LOD renderer, and deep performance mod for [NeoForge](https://neoforged.net/).

Instead of forcing you to stitch together 15–20 fragile visual and optimization mods, Pryzma delivers **full shaderpack support**, **Farlands (built-in distant terrain LODs up to 1024 chunks)**, **classic OptiFine & MCPatcher resource pack emulation**, and **low-level CPU/GPU frame pacing optimizations** in **one single, self-contained JAR**.

# Installation & Important Compatibility Notice

> [!IMPORTANT]
> **One Complete Engine — Do NOT Install Sodium, Iris, or Distant Horizons:**
> Pryzma is **not** an add-on on top of other rendering overhauls. It natively replaces their responsibilities inside one unified pipeline. Keep **Sodium / Embeddium**, **Iris / Oculus**, **Distant Horizons**, **Entity Model Features**, **CIT Resewn**, and **Continuity** out of `.minecraft/mods/` so competing Mixins do not collide at startup.

1. Install **NeoForge** for your Minecraft version (`26.3`).
2. Download the latest **Pryzma** release from [CurseForge](https://curseforge.com/minecraft/mc-mods/pryzma) or [GitHub Releases](https://github.com/Sto3IV/pryzma/releases).
3. Drop `pryzma-x.x.x.jar` directly into `.minecraft/mods/` — no extra dependency libraries required.
4. Launch Minecraft:
   - Press **`O`** (or open **Options → Video Settings → Shaders**) to select a shaderpack (`K` toggles shaders on/off, `R` reloads them live).
   - Drop any **OptiFine / MCPatcher resource packs** into `resourcepacks/` — CTM, CIT, CEM, Custom Skies, Colormaps, and Lightmaps activate automatically.
   - Hold **`C`** anytime for smooth camera zoom.

# Why One Engine Beats a 15–20 Mod Salad

To match Pryzma's feature set with separate single-purpose mods, a typical pack has to juggle **Sodium + Iris + Distant Horizons + Continuity/Fusion + Entity Texture Features + Entity Model Features + CIT Resewn + LambDynamicLights + Zoomify + MoreCulling + BetterGrassify + Polytone**. That fragmented approach creates real structural problems:

| Problem with Mod Salads | How Pryzma Solves It |
| :--- | :--- |
| **Version Lock & Broken Updates** | Waiting for 15 independent authors stalls every Minecraft update for months. Pryzma brings shaders, LODs, optimizations, and pack features together in a single release. |
| **Competing Mixin Hooks** | Ten rendering mods injecting into the same vanilla `LevelRenderer`, model baker, and entity submitters cause silent visual glitches and crashes. Pryzma routes everything through one coordinated render loop. |
| **Cross-Mod Bridge Overhead** | Stitching Distant Horizons, Iris, and Sodium together needs extra compatibility glue and duplicate terrain caches. Pryzma's **Farlands** LOD engine feeds directly into the native shader pipeline. |
| **Fragmented Menus & Configs** | Instead of hunting through a dozen separate config files and keybinds, every setting lives inside one unified **Video Settings** UI. |
| **Legacy Resource Pack Rot** | Classic 10-year-old OptiFine and MCPatcher packs break across partial ports. Pryzma maintains broad format parity — including automatic handling for legacy armor suffixes on modern paths. |

# Feature Comparison Matrix

| Feature | Vanilla | Fragmented Setup (15+ Mods) | Pryzma (1 JAR) |
| :--- | :---: | :---: | :---: |
| **Shaders (GLSL Shaderpacks)** | ❌ None | ⚠️ External loaders + bridges | ✅ Built-in Native |
| **Distant Terrain LODs (Farlands)** | ❌ Chunk cutoff | ⚠️ External LOD mod + bridge | ✅ Native (up to 1024 chunks) |
| **OptiFine Resource Pack Format** | ❌ None | ⚠️ 8+ separate mods | ✅ 100% Native |
| **MCPatcher Legacy Format** | ❌ None | ❌ Mostly dropped | ✅ Supported |
| **Connected Textures (CTM)** | ❌ None | ⚠️ Continuity / Fusion | ✅ Native (+38 built-in rules) |
| **Custom Item Textures (CIT)** | ❌ None | ⚠️ CIT Resewn | ✅ Native Full CIT |
| **Custom Entity Models (CEM)** | ❌ None | ⚠️ Entity Model Features | ✅ Native `.jem`/`.jpm` |
| **Random & Biome Mobs** | ❌ None | ⚠️ Entity Texture Features | ✅ Native Variants & Emissives |
| **Custom Skies & Domes** | ❌ Plain skybox | ⚠️ Custom Skyboxes | ✅ Native Multi-Layer |
| **Custom Colormaps & Lightmaps** | ❌ Static | ⚠️ Polytone | ✅ Native Colormaps & Lightmaps |
| **Handheld Dynamic Lights** | ❌ None | ⚠️ LambDynamicLights | ✅ Included |
| **Smooth Camera Zoom** | ⚠️ Spyglass item | ⚠️ Zoomify | ✅ Built-in (`C` Key) |
| **Better Grass & Better Snow** | ❌ None | ⚠️ Separate visual mods | ✅ Native Options |
| **Decorator Distance & Fast Paintings**| ❌ Always full | ⚠️ Separate culling mods | ✅ Native Engine Culling |
| **Cached F3 & Compact UI Tweaks** | ❌ Cluttered / slow | ⚠️ HUD & menu tweaks | ✅ GPU-Cached F3 + Clean Menus |
| **Total JARs Needed** | **0** | **15–20+ JARs** | **1 Single JAR** |

---

# Feature Breakdown: What Each Feature Does & Why Vanilla Lacks It

> All visual comparisons below were captured directly in **Minecraft NeoForge 26.3** using Pryzma's automated in-engine test harness — toggling only the feature under test while keeping world coordinates, weather, and time identical.

### 1. Native GLSL Shader Pipeline & High-FPS Optimization
Runs classic and modern **Iris / OptiFine GLSL shaderpacks** (BSL, Complementary Reimagined/Unbound, Nostalgia, etc.) with shadow maps, volumetric lighting, water reflections, and PBR support built directly into the renderer.

* **Why Vanilla Doesn't Have It:** Mojang keeps vanilla's built-in shader pipeline closed to custom user-authored multi-pass `gbuffers`/`composite`/`shadow` programs so rendering remains tightly coupled to simple fixed passes across every hardware tier.
* **Measured Dev Benchmark (RX 6950 XT, 1080p window, 32-chunk render distance):** **368 FPS** with **BSL Shaders** and **311 FPS** with **Complementary Reimagined**.

![Vanilla vs Pryzma Shaders](https://raw.githubusercontent.com/Sto3IV/archive-of-images/main/pryzma_cmp_shaders.png)

<details>
  <summary>View 32-chunk 1080p shader benchmarks with F3 telemetry (BSL 368 FPS &amp; Complementary Reimagined 311 FPS)</summary>
  <br>
  <img src="https://raw.githubusercontent.com/Sto3IV/archive-of-images/main/pryzma_showcase_bsl_368fps.png" alt="BSL Shaders at 368 FPS in 1080p on 32 chunks">
  <img src="https://raw.githubusercontent.com/Sto3IV/archive-of-images/main/pryzma_showcase_complementary_311fps.png" alt="Complementary Reimagined at 311 FPS in 1080p on 32 chunks">
</details>

---

### 2. Farlands — Built-In Distant Terrain LOD Engine
Extends visible terrain up to **1024 chunks** beyond your vanilla render distance, rendering distant mountains, cherry groves, oceans, and rivers cleanly without drowning your CPU in full tickable chunks.

* **Why Vanilla Doesn't Have It:** Vanilla renders every loaded chunk at full 1:1 block geometry density and hides everything past `renderDistance` behind a solid wall of fog — scaling vanilla distance above 32–48 chunks overwhelms both memory and mesh rebuild budgets.

![Vanilla vs Pryzma Farlands Distant LODs](https://raw.githubusercontent.com/Sto3IV/archive-of-images/main/pryzma_cmp_farlands.png)

---

### 3. Connected Textures (CTM)
Reads neighboring block states to seamlessly stitch adjacent **glass, bookshelves, sandstone, logs, and custom pack tiles** into unified surfaces without repetitive inner block grid borders — and ships **38 built-in rules** ready out of the box even with no resource pack installed.

* **Why Vanilla Doesn't Have It:** Minecraft's standard block-model baker compiles each block face independently (`top`, `north`, `east`, etc.) without querying neighbors for edge-stitching variants, leaving every window pane and bookshelf framed by heavy pixel borders.

![Vanilla vs Pryzma Connected Textures](https://raw.githubusercontent.com/Sto3IV/archive-of-images/main/pryzma_cmp_ctm.png)

---

### 4. Better Grass & Better Snow
* **Better Grass** wraps full grass textures down the exposed side faces of stepped terrain slopes instead of sharp brown dirt cuts.
* **Better Snow** spreads snow layers naturally beneath fences, flowers, saplings, and tall grass blocks in snowy areas.
* **Why Vanilla Doesn't Have It:** Standard `grass_block` models lock side faces to a flat dirt-with-top-rim texture regardless of adjacent grass height, and vanilla's snow layer block cannot share space inside plant or fence blocks, leaving bare green squares punched through snowdrifts.

![Vanilla vs Pryzma Better Grass and Better Snow](https://raw.githubusercontent.com/Sto3IV/archive-of-images/main/pryzma_cmp_better_grass_snow.png)

---

### 5. Custom Item Textures (CIT) — Armor, Elytra & Named Gear
Allows resource packs to swap **item sprites, 3D models, custom armor sets, elytra wings, and enchantment glints** dynamically based on item names, NBT/components, enchantments, stack size, durability, or off-hand holding — including automatic support for legacy `_layer_1` / `_layer_2` armor keys on modern Minecraft equipment paths.

* **Why Vanilla Doesn't Have It:** Vanilla resource definitions look strictly at base item IDs or modern rigid component overrides (`custom_model_data`), ignoring classic `optifine/cit/` and `mcpatcher/cit/` `.properties` rules used across thousands of RPG and visual packs.

![Vanilla vs Pryzma Custom Item Textures](https://raw.githubusercontent.com/Sto3IV/archive-of-images/main/pryzma_cmp_cit.png)

---

### 6. Custom Entity Models (CEM), Random Mobs & Emissive Textures
Unlocks full **`.jem` / `.jpm` entity geometry overrides** with math-driven animations, **biome/height/name-based random mob variants** (e.g., named creepers or regional cow/pig skins), and glowing **`_e` emissive texture layers** that stay bright in pitch darkness.

* **Why Vanilla Doesn't Have It:** Vanilla entity models are compiled as static geometry structures in Java with one fixed base texture per entity type (with only a tiny handful of hardcoded Easter-egg variants).

![Vanilla vs Pryzma Custom Entity Models and Random Mobs](https://raw.githubusercontent.com/Sto3IV/archive-of-images/main/pryzma_cmp_cem_mobs.png)

---

### 7. Custom Skies (`optifine/sky` & `mcpatcher/sky`)
Layers custom high-resolution starfields, nebulae, atmospheric rings, and multi-pass sky domes that rotate smoothly with celestial time and blend cleanly across sunrise, midnight, and weather states.

* **Why Vanilla Doesn't Have It:** Vanilla draws a single minimalist sky dome with basic geometric stars and square sun/moon quads, offering no multi-layer blend pipeline (`add`, `screen`, `multiply`, fade schedules) for sky packs.

![Vanilla vs Pryzma Custom Skies](https://raw.githubusercontent.com/Sto3IV/archive-of-images/main/pryzma_cmp_custom_sky.png)

---

### 8. Real-Time Dynamic Lights
Holding a **torch, lantern, glowstone, or blazing item** (as well as dropped light sources and burning entities) illuminates surrounding terrain and walls in real time as you move.

* **Why Vanilla Doesn't Have It:** Minecraft calculates block lighting statically on the CPU when blocks are placed or broken inside chunks; moving entities do not emit block light without updating terrain meshes on the fly or injecting dynamic light offsets at render time.

![Vanilla vs Pryzma Dynamic Lights](https://raw.githubusercontent.com/Sto3IV/archive-of-images/main/pryzma_cmp_dynamic_lights.png)

---

### 9. Smooth Camera Zoom
Hold **`C`** at any moment to drop camera FOV 4x with silky smooth-camera mouse damping — zero inventory slot wasted, zero obstructive overlay vignette.

* **Why Vanilla Doesn't Have It:** Mojang added the Spyglass item as an explicit survival progression mechanic that consumes a hotbar slot and intentionally masks the outer half of the screen behind a dark circular overlay.

![Vanilla vs Pryzma Smooth Zoom](https://raw.githubusercontent.com/Sto3IV/archive-of-images/main/pryzma_cmp_zoom.png)

---

### 10. GPU Performance Tuning & Cached F3 HUD
Under the hood, Pryzma cuts wasted CPU and GPU work across the board:
* **F3 Render Cache & Quick Info Overlay:** Vanilla rebuilds thousands of F3 debug text vertices every single frame; Pryzma caches static vertex buffers on the GPU and provides a clean, customizable lightweight HUD.
* **Detail Distance Culling:** Skips dense ground decorators (short grass, flowers, surface clutter) beyond a configurable radius (`48–128` blocks) while keeping solid terrain intact.
* **Fast Paintings & Chunk Workers:** Batches hanging paintings into single draw calls and schedules multi-threaded chunk builds without stuttering main-thread frames.

![Hardware F3 Telemetry Cache](https://raw.githubusercontent.com/Sto3IV/archive-of-images/main/pryzma_f3_panel.png)

---

# Our Story & Philosophy

Pryzma was born out of a simple, personal wish: my partner and I wanted to play together on our own private server while preserving the timeless visual warmth of our favorite 10-year-old **OptiFine and MCPatcher resource packs** — without fighting broken mods or assembling fragile modpacks.

Think of Pryzma as a **warm, quiet campfire**. We are not a commercial live-service studio, and **we will not be taking feature requests for the foreseeable future.** Our focus stays firmly on stability, rendering fidelity, and keeping everything already inside the mod rock-solid.

If you run into a genuine bug or a broken resource pack edge case, please open a report on our [GitHub Issue Tracker](https://github.com/Sto3IV/pryzma/issues). We both work full-time jobs and quietly maintain the repository during our free weekends.

# A Warm Cup of Tea

Pryzma is 100% free, offline, and telemetry-free. There are no paywalled builds, donor-locked features, or artificial tiers.

If Pryzma brought a spark of classic magic back to your Minecraft worlds and you would like to say thank you or treat us to a cup of tea on our weekend evenings:
* **Boosty:** [Tip on Boosty](https://boosty.to/sto3iv)
* **Ko-fi:** [Buy a Tea on Ko-fi](https://ko-fi.com/sto3iv)

# Modpacks

Pryzma may be included freely in any public or private modpack without special permission. Paywalled modpacks are strictly prohibited.

# Platform Distribution Notice

Pryzma is officially published and maintained exclusively on [CurseForge](https://curseforge.com/minecraft/mc-mods/pryzma) and [GitHub Releases](https://github.com/Sto3IV/pryzma/releases).

> [!CAUTION]
> **Strict Prohibition on Re-uploading & Third-Party Platforms:**
> Redistribution, re-hosting, mirroring, or publishing Pryzma (including binary JAR releases, the project name "Pryzma", icons, and branding) to third-party distribution platforms — **specifically including Modrinth** — is strictly forbidden without our prior written consent.
>
> We have not authorized and do not endorse any unofficial ports, mirrors, or re-uploads on Modrinth or elsewhere. Unauthorized uploads will receive an immediate DMCA takedown notice.

# Licensing & Brand Policy

Pryzma is released under an open-source composite license:
* **Pryzma Core, Emulation & Optimizations:** [MIT License](LICENSE)
* **Native GLSL Shader Pipeline (`net.pryzma.shader`):** GNU LGPL-3.0-only
* **Project Name, Branding, Logos & Binary Distribution:** All Rights Reserved. See [Section 6 of LICENSE](LICENSE) for platform distribution and re-upload rules.

---

<details>
  <summary>Badge collection</summary>

<p align="center">
  <img src="./badges/10_available_for_neoforge.png" alt="Available For NeoForge">
  <img src="./badges/01_shaders_support_included.png" alt="Shaders support included">
  <img src="./badges/02_native_shaders_support.png" alt="Native shaders support">
  <br>
  <img src="./badges/06_optifine_packs_supported.png" alt="OptiFine packs supported">
  <img src="./badges/07_mcpatcher_format_supported.png" alt="MCPatcher format supported">
  <img src="./badges/05_pryzma_required.png" alt="Pryzma required">
  <br>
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
