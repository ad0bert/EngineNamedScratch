# EngineNamedScratch: notes for Claude

Java 25 / Maven multi-module game engine. Read README.md (layout, Run, Architecture, Known limitations) first.

## Modules
- `engine/`: the general-purpose library (`engine.*`). Keep it general: no genre code here.
- `kits/`: optional genre pieces, built only on the engine's public API.
- `demo/`: example game and CI smoke test, not published.

## Commands
- `mvn -q test`: unit tests, no GPU needed. Must pass before any hand-off.
- `mvn -q package`: builds engine jar and `demo/target/dist/demo.jar`.
- Headless smoke run: `java -Dengine.headless=true -Dengine.exitAfterFrames=300 -jar demo/target/dist/demo.jar`

## Conventions
- UTF-8, 2-space indent, final newline (.editorconfig). Lombok is available.
- Public API changes need javadoc, a README update, an `api:addition` / `api:breaking` label on the ticket and a
  "Release note" section in the PR. Release notes files are written at release time (see Releases).
- Never commit `target/`, jars or `demo-scene.json`.

## Agent workflow (PO -> Developer -> QA), runs in Claude Code cloud sessions
Roles live in `.claude/agents/`: `product-owner`, `developer`, `qa-tester`.
- Product goal: `docs/product/PRODUCT_GOAL.md` (owned by Peter). The PO may propose changes to it as a PR from
  branch `po/product-goal` (only that file, never merged by an agent). Ticket body: `docs/product/TICKET_TEMPLATE.md`.
- **The backlog is GitHub issues** of ad0bert/EngineNamedScratch. Nothing about tickets is kept in files.
- GitHub access only with `gh api` (REST). `gh issue` / `gh pr` use GraphQL, which cloud sessions block.
  Pass text from a file with `-F body=@file`; `-f body=@file` posts the literal string `@file`.
  Never PUT or DELETE, never another repository.

### Labels
| Label | Meaning |
|---|---|
| `type:story`, `type:bug` | a ticket written by the PO (community issues have no type label) |
| `P1`, `P2`, `P3` | priority: must / should / could |
| `size:S`, `size:M`, `size:L` | effort; L gets split |
| `status:todo` -> `status:in-progress` -> `status:ready-for-qa` -> `status:done` | the flow; exactly one per ticket |
| `status:rejected` | QA failed it: back to the developer (report on the PR) |
| `status:blocked` | unclear or impossible: back to the PO |
| `triaged` | a community issue the PO has answered |
| `from:AISlopTeroids` | a request from the AISlopTeroids game's PO agent, copied here by that repository's Action |
| `api:addition`, `api:breaking` | the ticket adds public API / changes existing public API (drives the version bump) |
| `release` | the one open release proposal, kept up to date by the PO |

### Flow
1. PO triages community issues, writes tickets (`status:todo`), answers QA findings, sets priorities.
2. Developer takes the top ticket, works on branch `ticket/<n>-<slug>`, opens a PR with "Closes #<n>",
   sets `status:ready-for-qa`. Never pushes to master, never merges.
3. QA checks out the PR branch, verifies every criterion, comments the report on the PR, sets `status:done` or
   `status:rejected`.
4. Peter reviews and merges PRs. Merging closes the ticket (and the community issue it came from).

### Releases
- Versions are `MAJOR.MINOR.PATCH`, tags `v<version>`. Pushing a tag runs `.github/workflows/release.yml`
  (GitHub Packages + GitHub release with notes from `builds/release-notes/<tag>.md`). Only Peter pushes tags.
- Bumps while the version is 0.x: a merged `api:breaking` or a new feature (`type:story`, `api:addition`) ->
  next minor (0.10.0 -> 0.11.0); only fixes, docs and internal changes -> next patch (0.10.0 -> 0.10.1).
  From 1.0 on: breaking -> major, feature -> minor, fix -> patch. Going to 1.0 is Peter's call; the PO may
  propose it when the API is stable.
- master's pom version is the next planned version with `-SNAPSHOT`.
- Flow: the PO keeps one open `release` issue with the proposed version, the reasons, included PRs and draft notes
  -> Peter approves (comment) -> the developer agent prepares `release/v<X.Y.Z>` (notes file, releaseHistory.txt,
  pom SNAPSHOT version) as a PR -> Peter merges and pushes the tag -> the PO closes the issue.
- Release checklist (in the release issue): all included PRs merged; `mvn test` green on master; notes file and
  releaseHistory.txt in the release PR; breaking changes have migration notes; release PR merged; tag pushed;
  workflow green; issue closed.

### Running a sprint (cloud session at claude.ai/code on this repository)
> Run one sprint. 1) Use the product-owner agent to triage open GitHub issues and update the backlog, with at most
> 3 new tickets. 2) For each of the top 3 tickets in status:todo or status:rejected, use the developer agent to
> implement it, then the qa-tester agent to verify it. If QA rejects, give it back to the developer once, then QA
> again. 3) Run the product-owner on the QA results. 4) Summarize: PRs ready for my review, rejected and blocked
> tickets, and anything I must check by hand (GPU, sound, gamepad).

### Cloud environment
- No GPU, no sound device, no display: everything an agent verifies must work headless.
- JDK 25 is installed by `.claude/hooks/ensure-jdk25.sh` (SessionStart) if the environment does not have it.
  Check with `java -version`; Maven must run on 25.
