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

## Success criteria
- Every story ships with tests, README/javadoc updates and a release-note line if the public API changed.
- CI (`.github/workflows/build.yml`) stays green.
- A new developer can follow README.md to a running game without reading engine source.

## Non-goals
- Genre-specific features in `engine` (they belong in `kits`).
- New heavyweight dependencies without Peter's approval.
- Editor tooling / visual editor (for now).
