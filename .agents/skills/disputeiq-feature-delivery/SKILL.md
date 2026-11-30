---
name: disputeiq-feature-delivery
description: >-
  Use when implementing, modifying, or shipping any feature, enhancement, or behavior change in a
  DisputeIQ repository before writing code, opening a PR, or claiming completion.
---

# DisputeIQ Mandatory Feature Delivery Lifecycle

## Overview

Every feature, enhancement, or bugfix across `disputeiq-io` MUST clear **all 5 delivery gates** in order. Unit tests alone or pushing straight to `main` are never considered done.

**Core Iron Law:**

```text
NO MERGE OR COMPLETION CLAIM WITHOUT:
1. Superpowers checks -> 2. Playwright E2E (diq-e2e) -> 3. Reviewed PR -> 4. Solved PR comments -> 5. Updated README & repo description
```

---

## Gate 1 — Superpowers Plugin Checks (No Unplanned or Untested Edits)

Before editing code in any `diq-*` repository, activate and follow the `superpowers` plugin skills:

1. **`superpowers:brainstorming`**: Confirm scope, requirements, tenancy/contract impact, and UX/architecture tradeoffs before designing changes.
2. **`superpowers:writing-plans`**: Write an explicit step-by-step plan covering affected repos (`diq-web` / Java service + `diq-e2e`).
3. **`superpowers:test-driven-development`**: Follow strict **RED -> GREEN -> REFACTOR** (`No production code without a failing test first`).
4. **`superpowers:executing-plans`** (or `subagent-driven-development` + `systematic-debugging` on failures): Execute in small atomic commits on a feature branch (`feat/DIQ-<id>-<slug>` or `fix/DIQ-<id>-<slug>`).
5. **`superpowers:verification-before-completion`**: Re-run every applicable check AFTER the final edit and observe exit `0`:
   - `diq-web`: `npm run format:check`, `npm run lint` (`--max-warnings=0`), `npm run typecheck`, `npm run test`, `npm run build`.
   - Java services: `.\gradlew.bat check --no-daemon` (Spotless, Checkstyle, JUnit, JaCoCo).
   - `diq-e2e`: `npx tsc --noEmit` and `npx playwright test`.
   - Helm / GitOps / standards repos: `helm lint`, PowerShell AST/parser checks, Markdown/link verification.

---

## Gate 2 — Playwright End-to-End Verification (`diq-e2e` & Playwright MCP)

For any runtime, API, or UI change (`N/A` for docs/standards-only repos), **verify end-to-end against `diq-e2e` before merging or claiming completion** (shipping any `diq-e2e` spec changes in their own dedicated `diq-e2e` PR per `disputeiq-engineering` §2.6):

1. **Deploy Updated Artifacts to Kubernetes** (when the cluster is running):
   - Rebuild only the changed service/UI image (`docker compose -f <workspace-root>/diq-infra/docker/docker-compose.stack.yml build <svc>`) and run `kubectl -n disputeiq rollout restart deployment/<svc>` + wait for `rollout status`.
2. **Update & Run Playwright E2E Specs (`<workspace-root>/diq-e2e`)**:
   - Add or update Page Objects (`playwright/pages/`) and specs (`playwright/tests/`) covering new behavior and viewports (`09-responsive-viewports.spec.ts` when layout/UI changes).
   - Run `npx tsc --noEmit` and `npx playwright test` against live `http://localhost:5173` (strict zero `console.error`, zero `pageerror`, and zero unexpected `/api/` 404/5xx). Only use `E2E_OFFLINE_SEED=1` (`-OfflinePreview`) when Kubernetes is stopped, and report that scope explicitly.
3. **Interactive Playwright MCP Check (UI Changes)**:
   - Use the `playwright` MCP tools (`browser_navigate`, `browser_resize`, `browser_snapshot`, `browser_close`) to inspect rendered layout, accessibility, and browser console health.

---

## Gate 3 — Pull Request with Independent Code Review

**Never commit or push feature work directly to `main`.**

1. Push your feature branch:
   ```powershell
   git push -u origin feat/DIQ-<id>-<slug>
   ```
2. Open a Pull Request using `.github/pull_request_template.md` (`What changed`, `Why`, `Verification`, `Cross-repo impact`, `Rollback plan`), keeping the PR title `<= 72` chars (`commitlint`):
   ```powershell
   gh pr create -R disputeiq-io/<repo> --base main --head feat/DIQ-<id>-<slug> --title "<type>(<scope>): <summary>" --body-file <pr-body.md>
   ```
3. Run **`superpowers:requesting-code-review`**: Dispatch a fresh reviewer subagent against `git diff origin/main...HEAD` verifying correctness, tenancy/security isolation, test coverage, accessibility, and adherence to `disputeiq-engineering`.
4. Post the review summary onto the PR (`gh pr comment <pr-num> -R disputeiq-io/<repo> --body-file <review.md>`) and fetch any GitHub reviewer comments:
   ```powershell
   gh pr view <pr-num> -R disputeiq-io/<repo> --comments
   gh api repos/disputeiq-io/<repo>/pulls/<pr-num>/comments
   ```

---

## Gate 4 — Solve Every PR Review Comment Before Merging

Follow **`superpowers:receiving-code-review`** before resolving or merging any PR:

1. Verify every reviewer comment/finding technically (never dismiss without checking code/tests).
2. Fix all Critical, Important, and valid reviewer items on the PR branch using TDD, re-run Gate 1 + Gate 2 checks, and push follow-up commits to the PR branch.
3. Reply to each PR comment/thread with the exact commit SHA and verification command result, confirm all GitHub review threads are resolved and CI checks pass, then finish cleanly via **`superpowers:finishing-a-development-branch`** (`gh pr merge --squash --delete-branch` with `<= 72`-char subject, or `--rebase --delete-branch`, followed by updating local `main`).

---

## Gate 5 — Update Repository Description & `README.md`

Before considering the feature shipped:

1. **Update `<repo>/README.md`**: Ensure documented features, UI workspace sections, endpoints, ports, scripts, and E2E test lists accurately reflect the change.
2. **Update `package.json` `"description"`** (for Node repos: `diq-web`, `diq-e2e`, `diq-template-web`) if capabilities changed.
3. **Sync GitHub Repository Description**: Inspect `gh repo view disputeiq-io/<repo> --json description` and update via `gh repo edit disputeiq-io/<repo> --description "..."` whenever repo scope, stack, or capabilities change.

---

## Anti-Rationalization Guardrails

| Rationalization | Why It Is Invalid | Required Action |
|---|---|---|
| "It's a tiny UI/CSS tweak — push straight to `main`" | Bypasses code review, `protect-main`, and PR audit history | Create `feat/` or `fix/` branch, open PR, run review |
| "Vitest/JUnit passed, so skip Playwright E2E" | Unit mocks miss nginx routing, Postgres races, or layout overflow | Rebuild service/UI image (or preview) and run `diq-e2e` |
| "`One repo per change set` means skip `diq-e2e`" | Feature delivery includes a dedicated `diq-e2e` PR cleanly in sequence | Ship feature PR cleanly, then add/run `diq-e2e` coverage |
| "Review comments are minor — fix later" | Unresolved PR comments degrade quality and remain open on the PR | Fix via TDD, push to PR branch, reply with SHA & resolve |
| "`README.md` already mentions filtering / endpoints" | Stale docs omit new options, routes, specs, and repo descriptions | Inspect and update `README.md`, `package.json`, and `gh repo edit` |
