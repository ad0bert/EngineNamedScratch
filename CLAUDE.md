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
- Public API changes need javadoc, a README update and a line in the next `builds/release-notes/` file.
- Never commit `target/`, jars or `demo-scene.json`.

## Agent workflow (PO -> Developer -> QA), runs in Claude Code cloud sessions
Roles live in `.claude/agents/`: `product-owner`, `developer`, `qa-tester`.
- Product goal: `docs/product/PRODUCT_GOAL.md` (owned by Peter). Ticket body: `docs/product/TICKET_TEMPLATE.md`.
- **The backlog is GitHub issues** of ad0bert/EngineNamedScratch. Nothing about tickets is kept in files.
- GitHub access only with `gh api` (REST). `gh issue` / `gh pr` use GraphQL, which cloud sessions block.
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

### Flow
1. PO triages community issues, writes tickets (`status:todo`), answers QA findings, sets priorities.
2. Developer takes the top ticket, works on branch `ticket/<n>-<slug>`, opens a PR with "Closes #<n>",
   sets `status:ready-for-qa`. Never pushes to master, never merges.
3. QA checks out the PR branch, verifies every criterion, comments the report on the PR, sets `status:done` or
   `status:rejected`.
4. Peter reviews and merges PRs. Merging closes the ticket (and the community issue it came from).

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
