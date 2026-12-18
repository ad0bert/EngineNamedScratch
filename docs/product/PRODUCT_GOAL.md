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
  1. Fix what v0.14.0 shipped broken: agents gathering next to a wall end circling their group (#72), each splat
     terrain keeping its own splat map (#68), then the side effects of the gathering fix (#78: a turn-back round a
     row next to a long wall, groups stopping as queues).
  2. Heightfield colliders for terrain (instead of triangle meshes): the collider (#66), then navigation baking and
     `Terrain.build` using it (#79), bringing the demo's first-frame navigation bake (about 5 s since #70) back down.
  3. Character controller and navigation edge cases: capsules walking down stairs (#67) and sliding along walls that
     are not axis-aligned (#69), capsule agents freezing next to a wall on a detour (#80).
  Done: nav agents avoiding each other and UI text wrapping (v0.11.0); splat weights by height and slope (#48),
  `isReachable` agreeing with `findPath` (#47) and detours next to wall ends (#39) (v0.13.0); built-in terrain splat
  shader (#57), detours round short walls (#58) and capsules no longer popping onto each other (#59) (v0.14.0).
- [x] Make the networking from v0.10.0 easy to adopt: a small multiplayer example and docs (v0.11.0: co-op example
      in `demo` and "Multiplayer quick start" in README; clearer errors in v0.12.0; follow-up #49 parked)
- [ ] Keep `mvn test` fast and GPU-free; every new feature testable headless

## Success criteria
- Every story ships with tests, README/javadoc updates and a release-note line if the public API changed.
- CI (`.github/workflows/build.yml`) stays green.
- A new developer can follow README.md to a running game without reading engine source.

## Non-goals
- Genre-specific features in `engine` (they belong in `kits`).
- New heavyweight dependencies without Peter's approval.
- Editor tooling / visual editor (for now).
