# Product goal

> The Product Owner agent plans against this file. The vision, users and non-goals are yours to set;
> the agents may only propose changes: the PO opens a pull request (branch `po/product-goal`) and Peter decides.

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
- [ ] Close the most painful "Known limitations" in README.md, in this order:
  1. Terrain splatting: a built-in splat shader and a `Terrain.build` option (#57).
  2. Heightfield colliders for terrain (instead of triangle meshes): the collider (#66), then navigation baking and
     `Terrain.build` using it.
  3. Navigation avoidance edge cases next to walls: agents re-planning away from detours round short walls
     (#58), then character controller capsules popping onto each other and wall tops (#59).
  Done: nav agents avoiding each other and UI text wrapping (v0.11.0); splat weights by height and slope (#48),
  `isReachable` agreeing with `findPath` (#47) and detours next to wall ends (#39) (v0.13.0).
- [x] Make the networking from v0.10.0 easy to adopt: a small multiplayer example and docs (v0.11.0: co-op example
      in `demo` and "Multiplayer quick start" in README; clearer errors in v0.12.0, follow-up #49)
- [ ] Keep `mvn test` fast and GPU-free; every new feature testable headless

## Success criteria
- Every story ships with tests, README/javadoc updates and a release-note line if the public API changed.
- CI (`.github/workflows/build.yml`) stays green.
- A new developer can follow README.md to a running game without reading engine source.

## Non-goals
- Genre-specific features in `engine` (they belong in `kits`).
- New heavyweight dependencies without Peter's approval.
- Editor tooling / visual editor (for now).
