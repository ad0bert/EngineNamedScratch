# Product goal (DRAFT, Peter: please edit)

> The Product Owner agent plans against this file. The vision, users and non-goals are yours to set;
> the agents may only propose changes. Drafted from README.md and the v0.10.0 release notes.

## Vision
EngineNamedScratch is a small, general-purpose Java game engine that a solo developer or small team can build a
complete 3D game on, without fighting the engine: clear APIs, good docs, and dependable behaviour on Windows and
Linux.

## Users
1. **Game developers** who depend on `engine` (and optionally `kits`): they want obvious APIs, documentation that
   is enough on its own, and no surprises between versions.
2. **Players** of those games: smooth frame rate, correct visuals and sound, working input and saves.
3. **The maintainer** (Peter): wants the core kept general, well tested and easy to release.

## Current focus (next releases)
- [ ] Close the most painful "Known limitations" in README.md (pick and order these, e.g. terrain splatting,
      heightfield colliders, nav agents avoiding each other, UI text wrapping)
- [ ] Make the networking from v0.10.0 easy to adopt: a small multiplayer example and docs
- [ ] Keep `mvn test` fast and GPU-free; every new feature testable headless

## Long-term goals (towards 1.0 and beyond)

> Direction, not backlog. The PO agent plans tickets from "Current focus" only; when a focus item is done it may
> propose the next one from here, and Peter decides. Each goal ends with "Done when", so progress can be checked.
> Drafted from the feature list and "Known limitations" in README.md as of v0.10.0.

### Where we want to stand
The engine already covers a lot for its size (PBR, IBL, cascaded shadows, physics with joints, glTF skinning,
navigation, replication with prediction, hot reload, headless tests). What it lacks to compete with libGDX,
jMonkeyEngine or Godot for a small team is mostly **around** the runtime: getting started, getting content in,
shipping on every desktop, and scaling beyond demo-sized scenes. The niche to own: *the modern-Java 3D engine that is
small, readable, fully testable headless, and pleasant to depend on from Maven.*

### Horizon 1: easy to adopt (cheap, highest leverage)
1. **Frictionless dependency.** Publish to Maven Central, so a game needs no GitHub token in `settings.xml`.
   A Maven archetype (or template repository) that produces a running game in one command.
   *Done when:* `mvn archetype:generate ...` then `mvn package` gives a window with a lit, physics-enabled scene.
2. **Documentation beyond the README.** A docs site (guides per subsystem, javadoc linked), 3-5 tutorials
   (first game, FPS controller, third-person character, co-op multiplayer, UI menu), and 2-3 small sample games
   besides the demo, each also a CI smoke test.
   *Done when:* every package in "Architecture" has a guide page and every tutorial is built in CI.
3. **API stability.** Semantic versioning, a `@Experimental`/`@Deprecated` policy with one minor release of
   overlap, an API diff check in CI (e.g. japicmp against the last release), and a migration note per release.
   *Done when:* 1.0 is tagged and two minor releases follow without breaking a sample game.
4. **macOS as a supported platform.** Tested in CI (macOS runner smoke test), signed and notarized demo builds.
   *Done when:* "macOS is untested" is gone from Known limitations.

### Horizon 2: real games, real content
5. **Content pipeline.** Asynchronous loading on worker threads with progress (loading screens), asset packs
   (one archive per level or DLC) and streaming of large worlds, compressed GPU textures (KTX2 / BCn), an optional
   build-time "cook" step. glTF completeness: morph targets, KHR texture transform, occlusion, lights, cameras,
   multiple uv sets, instancing of skinned meshes.
   *Done when:* a 500 MB sample level loads behind a progress bar without a frame over 50 ms.
6. **Animation for characters.** Animation state machines and blend trees (1D/2D blend spaces), root motion,
   IK (two-bone, look-at, foot placement), additive layers, animation events, retargeting between skeletons,
   ragdoll from a skeleton.
   *Done when:* a third-person sample walks, runs, jumps and turns with blended animations and planted feet.
7. **Physics for gameplay.** Heightfield colliders, mesh-mesh contacts or automatic convex decomposition,
   a vehicle controller (raycast wheels), multi-turn and cone-shaped limits, character rotation on slopes.
   Optionally: a pluggable physics backend, like the render and audio backends.
   *Done when:* the physics items are gone from Known limitations and a vehicle sample drives on terrain.
8. **World building.** Terrain splatting by slope/height and painted masks, foliage/grass instancing, decals,
   water, terrain saved in scene files. Navmesh (polygon) navigation with off-mesh links (jumps, drops, ladders),
   crowd avoidance between agents and asynchronous baking.
   *Done when:* a sample open area of 1 km² with foliage and 50 agents runs at 60 fps on a mid-range GPU.
9. **Game UI.** A retained or layout-driven UI next to `Gui`: layouts (flex-like), themes/skins, text wrapping
   everywhere, gamepad navigation, input method support, localization (string tables, plural rules, right-to-left,
   font fallback) and basic accessibility (scalable UI, subtitles, colour-blind options, remappable everything).
   *Done when:* a localized menu sample in two languages, fully usable with a gamepad only.

### Horizon 3: scale and polish
10. **Rendering that scales.** A modern backend (OpenGL 4.5 with compute, or Vulkan) behind `RenderBackend`;
    clustered (Forward+) lighting for hundreds of lights, shadows from more lights (shadow atlas), temporal
    anti-aliasing, volumetric fog and light shafts, baked lightmaps or probe-based global illumination, screen-space
    reflections, depth of field, motion blur, colour grading LUTs, GPU particles, instanced skinning.
    *Done when:* "at most 8 lights" is gone from Known limitations and a sample with 256 dynamic lights holds 60 fps.
11. **Use all the cores.** A job system: physics islands, animation, culling, particles and audio mixing run in
    parallel, with the scene still safe to touch from game code. Allocation budgets and published benchmarks with
    a performance regression check in CI.
    *Done when:* the 800-crate benchmark steps at least 2x faster on 4 cores and CI fails on a 20 % regression.
12. **Tooling.** In-game console with console variables (all `engine.*` properties settable at run time), GPU
    timings in the profiler, a frame/debug-draw inspector, crash reports with logs, screenshot-diff visual
    regression tests in CI. Later: a scene editor (entity tree, inspector, gizmos, play-in-editor) built with the
    engine's own UI, as a separate module. *This revisits the "Editor tooling" non-goal; Peter decides when.*
    *Done when:* a level from a sample game can be built and saved in the editor without code.
13. **Online and platforms.** Dedicated server packaging, NAT traversal or relay, lobby/matchmaking hooks, and a
    platform-services plugin API (achievements, cloud saves, rich presence) with a Steamworks plugin outside
    `engine`. Save-game versioning and migration. Steam Deck / Linux handhelds as a tested target.
    *Done when:* a co-op sample can be found and joined over the internet without port forwarding.

### Deliberately out of reach (for now)
- Consoles and mobile: the JVM and the needed SDKs make them a project of their own; revisit after 1.0.
- Web: possible only with a separate backend (e.g. TeaVM + WebGL2); not before the render backend is modernized.
- A scripting language: Java (or any JVM language) with asset hot reloading and the IDE's code hot swap is the story.

## Success criteria
- Every story ships with tests, README/javadoc updates and a release-note line if the public API changed.
- CI (`.github/workflows/build.yml`) stays green.
- A new developer can follow README.md to a running game without reading engine source.

## Non-goals
- Genre-specific features in `engine` (they belong in `kits`).
- New heavyweight dependencies without Peter's approval.
- Editor tooling / visual editor (for now).
