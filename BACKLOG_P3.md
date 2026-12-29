# P3 Polish & Static-Only Candidate Backlog (`v1.4.14` Audit)

All items below were triaged out of the **`v1.4.15` Production Stabilization** wave under the **Hard Feature Freeze**. Only the **6 P1** and **9 P2** bugs from `D:\ai-assistant-local-qa\v1.4.14\QA_AUDIT_v1.4.14.md` are fixed in `v1.4.15`.

Status for every entry: **DEFERRED** (post-`v1.4.15`).

---

## P3 — UI/UX Polish, Truncation, Contrast & Copy (9 items)

- **P3-01: Sidebar bottom nav truncates `"Marketplace"` to `"Marke..."` even at `600dp` width**
  - **Source:** `AntigravitySidebarDrawer.kt` (`L858`)
  - **Notes:** 3 text+icon pills (`Models`, `Marketplace`, `Settings`) + theme icon share one narrow drawer row (~315dp). Evidence: `screenshots\02_sidebar.png`.
  - **Status:** DEFERRED

- **P3-02: Android gesture navigation bar overlaps bottom item (`Live Voice Mode`) of `+` sheet**
  - **Source:** `+` `ModalBottomSheet` content
  - **Notes:** Missing `navigationBarsPadding()` / bottom spacer lets the gesture pill slice through `"Full-duplex conversation with hardware echo cancellation"`. Evidence: `screenshots\30_plus_menu.png`.
  - **Status:** DEFERRED

- **P3-03: Raw Markdown backticks shown literally in Auxiliary Review Pane empty state**
  - **Source:** `app/src/main/java/com/localagent/app/ui/components/AuxiliaryReviewPane.kt` (`L112`)
  - **Notes:** Displays literal `` `/plan` `` and `` `write_artifact` ``. Evidence: `screenshots\31a_aux_artifacts.png`.
  - **Status:** DEFERRED

- **P3-04: `QUICK INSERT` model chips hard-truncate mid-word without ellipsis**
  - **Source:** `ChatEmptyState.kt` (`L255`)
  - **Notes:** Uses `target.shortLabel.take(18)` instead of `maxLines = 1, overflow = TextOverflow.Ellipsis` (e.g., `@gemma-3-27b-it:fre`, `@nemotron-3.5-light`). Evidence: `screenshots\01_cold_launch.png`, `screenshots\37_chat_light.png`.
  - **Status:** DEFERRED

- **P3-05: Synthetic local messages (`/doctor`, `/cost`, `#note`, `!cmd`) do not auto-scroll into view and still show `Retry` / `Rewind` / `Fork` buttons**
  - **Source:** `MainViewModel.kt` (`appendSyntheticExchange`) & `ChatTimeline.kt` action row
  - **Notes:** `Shell (!)` card clipped right above composer until manually scrolled. Evidence: `screenshots\26_cost_memory_bang.png`.
  - **Status:** DEFERRED

- **P3-06: Horizontal scroll rows lack edge fade/scroll affordance**
  - **Source:** Multiple screens (`ChatEmptyState.kt`, `ModelRosterSheet.kt`, `AuxiliaryReviewPane.kt`, Settings category pills, theme presets, language row)
  - **Notes:** Observed clipped text (`@termina`, `Mistra`, `Worktr`, `Connected Tool`, `Neon Viole`, hidden `繁體中文`). Evidence: `01_cold_launch.png`, `24_model_roster.png`, `31a_aux_artifacts.png`, `34b_app_settings_dark.png`, `35_settings_appearance_dark.png`, `36_settings_appearance_light.png`.
  - **Status:** DEFERRED

- **P3-07: Skill `Remove` action has neither confirmation dialog nor Undo snackbar**
  - **Source:** `MarketplaceScreen.kt` / `MainViewModel.kt`
  - **Notes:** Tapping `Remove` immediately deletes `.harness/skills/code-review.md`, inconsistent with Swipe-to-Delete Undo elsewhere. Evidence: `screenshots\05_skill_removed.png`.
  - **Status:** DEFERRED

- **P3-08: `Skills & Slash Commands` autocomplete popup lacks scrim/shadow over `QUICK INSERT` chips, and `/review` overlaps conceptually with Marketplace `/code-review`**
  - **Source:** Slash autocomplete overlay & skill catalog naming
  - **Notes:** Evidence: `screenshots\11_chat_slash_codereview.png`.
  - **Status:** DEFERRED

- **P3-09: `LoRA Adapter` card stays interactive with 0 base `.gguf` models installed; landscape Split View shows peeking edges of starter cards above composer**
  - **Source:** `InstalledModelsTab.kt` & `ChatScreen.kt`
  - **Notes:** Evidence: `screenshots\13_models_installed_empty.png`, `screenshots\33_landscape_split_browser.png`.
  - **Status:** DEFERRED

---

## Static-Only Candidate Findings (7 items — Not Triggered Live)

- **STATIC-01: `WorktreeReviewCard` button overflow**
  - **Source:** `AuxiliaryReviewPane.kt:L380-L405`
  - **Notes:** `View Diff`, `Merge to Workspace`, and `Discard` sit in one non-wrapping `Row`; likely overflows on `<400dp` widths.
  - **Status:** DEFERRED

- **STATIC-02: `OfflineLatexFormatter.tryMatchInlineDollarMath` currency check unimplemented**
  - **Source:** `OfflineMermaidAndMathRenderer.kt:L154`
  - **Notes:** Comment claims pure-numeric currency values are skipped, but the guard is missing.
  - **Status:** DEFERRED

- **STATIC-03: `OfflineMermaidParser.parseGraph` chained edges**
  - **Source:** `OfflineMermaidAndMathRenderer.kt:L366`
  - **Notes:** Chained edges like `A --> B --> C` do not split into two edges.
  - **Status:** DEFERRED

- **STATIC-04: `BrowserScreen.kt` `AndroidView.update` re-attaches WebView on every recomposition**
  - **Source:** `BrowserScreen.kt:L269-L277`
  - **Notes:** Calls `persistentWebViewHost.attachToContainer` repeatedly, re-running `wv.onResume()` and `applyDesktopModeSettings(...)`.
  - **Status:** DEFERRED

- **STATIC-05: `SmartApprovalCard` skips client-side JSON syntax validation on edited args**
  - **Source:** `ChatActionCards.kt:L444`
  - **Notes:** Edited JSON args are forwarded directly to `onApprove`.
  - **Status:** DEFERRED

- **STATIC-06: Dead ternary in `LocalAgentApp.kt`**
  - **Source:** `LocalAgentApp.kt:L165-L171`
  - **Notes:** `+ if (state.pendingApproval != null || state.pendingQuestion != null) 0 else 0`.
  - **Status:** DEFERRED

- **STATIC-07: `forkConversation` lacks in-flight guard against rapid double-tap**
  - **Source:** `MainViewModel.kt:L3364`
  - **Notes:** Rapid double-tap could create duplicate fork threads.
  - **Status:** DEFERRED
