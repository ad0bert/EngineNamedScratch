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
- [ ] Character controller and navigation edge cases, in this order:
  1. The v0.15.1 known issues: characters stuck on slightly leaning walls (#126), the slide speed lost on
     `restore` (#124), agents meeting head-on in passages two capsules wide (#119), and physics robustness: far
     bodies (#129), unlimited ray casts hitting capsules and cylinders they only pass near (#141, first), and one
     NaN body spreading to others (#132).
  2. Their follow-ups, found by QA: sphere and capsule casts with an unlimited distance missing colliders (#145,
     first), invalid rigidbody masses and reset bodies drawn non-finite (#146), two character controllers stopping
     side by side between walls (#147).
  3. Parked: capsule agents freezing next to a wall on a detour (#80), leaving a group that shut an agent in (#85),
     the stair-side hop (#86).
- [ ] Close the gaps a game built on the engine (a 3D platformer, issues #90-#108) ran into, small and general first:
  1. Small API gaps: the frame's interpolation factor for HUD markers (#135, from #133), wall and ceiling contact
     of character controllers (#111), engine key constants (#95), mesh shapes and a mesh builder (#92), images in `UiCanvas`
     (#93), entity hierarchy and active flag (#94), glTF from memory and vertex colours (#99).
  2. Rendering correctness and hooks: shadows of custom vertex shaders (#101), post-pass camera uniforms and a
     per-frame hook (#106), bounds for displaced meshes (#107), debug aids and frame times (#104).
  3. Larger rendering features, split before they are planned: triplanar mapping (#100), scene depth for
     transparent shaders (#102), fog (#103), sky shader and clouds (#105), decals (#96), splat masks and particle
     trails (#108); an orbit camera in `kits` (#91).
  Done: nav agents avoiding each other and UI text wrapping (v0.11.0); splat weights by height and slope (#48),
  `isReachable` agreeing with `findPath` (#47) and detours next to wall ends (#39) (v0.13.0); built-in terrain splat
  shader (#57), detours round short walls (#58) and capsules no longer popping onto each other (#59) (v0.14.0);
  the v0.14.0 regressions (#72, #68, #78), heightfield colliders for terrain (#66, #79), capsules walking down stairs
  (#67) and sliding along turned walls (#69) (v0.15.0); landing on uphill slopes (#110), the air slide on
  steep slopes (#118), packed spots on walkways and stairs (#84), GJK for tilted cylinders and rotated boxes (#88),
  `saveScreenshot` with `exitAfterFrames` (#112) (v0.15.1).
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
