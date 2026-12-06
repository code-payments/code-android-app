# CLAUDE.md

This file provides guidance to Claude Code (claude.ai/code) when working with code in this repository.

## Project Overview

Code/Flipcash is a mobile wallet app for instant, global, private payments using self-custodial blockchain (Solana/Kin) technology. The Android app is a multi-module Gradle project with 100+ modules.

## Build Commands

```bash
# Build debug APK
./gradlew :apps:flipcash:app:assembleDebug

# Build release bundle
./gradlew :apps:flipcash:app:bundleRelease

# Run unit tests (all modules)
./gradlew test

# Run unit tests for a specific module
./gradlew :apps:flipcash:features:<feature>:test

# Run instrumented tests
./gradlew connectedAndroidTest

# Run tests via Fastlane (used in CI)
bundle exec fastlane android flipcash_tests
```

**Requirements**: Java 21 (Corretto), `google-services.json` in `apps/flipcash/app/` (CI provisions it at `apps/flipcash/app/src/`; the Google Services plugin accepts either), API keys in `local.properties` (BUGSNAG_API_KEY, MIXPANEL_API_KEY, COINBASE_ONRAMP_API_KEY, GOOGLE_CLOUD_PROJECT_NUMBER). Keys resolve via `tryReadProperty` (local.properties → env var → empty), so a missing key won't fail the build but disables the dependent feature. See `docs/architecture/10-build-and-run.md`.

## Module Structure

```
apps/flipcash/
  app/              — Main application entry point (FlipcashApp, MainActivity)
  core/             — Base Compose utilities, payment models, billing state, cache policies
  features/         — 20+ isolated feature modules (login, cash, balance, etc.)
  shared/           — 30+ shared modules (auth, tokens, payments, notifications, etc.)

services/
  flipcash/         — Flipcash gRPC services and models
  opencode/         — Open Code Protocol gRPC services
  *-compose/        — Compose wrappers for services

libs/               — 20+ internal libraries
  crypto/           — Solana, Kin, Ed25519, encryption, key management
  network/          — Connectivity, JWT, exchange rates, Coinbase
  models, messaging, logging, etc.

ui/                 — Shared UI layer
  core/, components/, theme/, resources/
  navigation/, scanner/, biometrics/, analytics/

vendor/             — Third-party: Kik scanner, TipKit, OpenCV
build-logic/        — Convention plugins for consistent module setup
```

## Convention Plugins (build-logic)

All modules use convention plugins applied via `build.gradle.kts`:
- `flipcash.android.library` — Base Android library config (compile SDK 36, min SDK 29, Java 21)
- `flipcash.android.library.compose` — Adds Jetpack Compose support
- `flipcash.android.feature` — Full feature module: Compose + Hilt + KSP + Parcelize + common UI dependencies

The feature plugin automatically includes `:libs:logging`, `:ui:core`, `:ui:components`, `:ui:navigation`, `:ui:resources`, `:ui:theme`, and `:apps:flipcash:core`.

## Architecture

- **Pattern**: MVI/MVVM hybrid with Compose-driven UI and reactive state (`BaseViewModel<State, Event>`)
- **DI**: Hilt — all feature modules get Hilt via the convention plugin
- **Navigation**: Jetpack **Navigation 3** (`androidx.navigation3`) wrapped by a custom `CodeNavigator`; a custom `Router` resolves deeplinks. (No Voyager.)
- **Networking**: gRPC with Protobuf for backend services; Retrofit/OkHttp for REST
- **Async**: Kotlin Coroutines + Flow (no RxJava); dispatchers injected via `DispatcherProvider`
- **Persistence**: Room with a per-user database name derived from account entropy (not SQLCipher-encrypted); DataStore for preferences
- **Crypto**: Ed25519, mnemonic/key derivation, Solana SDK for on-chain operations

> Full architecture documentation lives in `docs/architecture/` (modules, state & DI, navigation, networking, persistence, payments, testing, and a "build & run" / "adding a feature" guide).

## Key Patterns

- **CompositionLocal injection**: `MainActivity` provides dozens of controllers/services via `CompositionLocalProvider` — features access dependencies through `Local*` composition locals rather than direct injection
- **Feature modules are self-contained**: Each has its own state, controllers, and UI; communicates via shared modules
- **Protobuf models**: Backend models come from the published `com.flipcash:{ocp,flipcash2}-client-protocol` artifacts, not from protos in this repo; the contracts are generated in their own repos
- **Checking a proto field**: to decide whether a message has a field, read the `.proto` shipped in the artifact jar, not generated accessor names. Wire names a `bool` accessor `is_typing_notifications()` with no `get` prefix, so a getter grep missed a field that exists.
- **Colours only via `CodeTheme.colors`**: no `Color.White`, `Color.Black`, `WhiteNN`/`BlackNN` constants (`White10`, `Black40`, …) or raw hex outside `ui/theme` and `apps/flipcash/shared/theme`. The app follows the system appearance (redesign PR 16), and `checkColourLiterals` (in `flipcashTestDebug`) fails on a literal; one that must stay carries `// colour-literal: <reason>`. Exemptions are in `.claude/docs/design/implementation.md`
- **Mode state lives at screen level**: drive mode transitions (select, edit) from screen-level state. A composable whose structure changes with the mode rebuilds its children and drops their running transitions (the chat list's select circle lost its slide-in this way).

## Design review

The House Standard and the `critique`, `design-spec` and `walkthrough` skills come from [`code-payments/flipcash-design`](https://github.com/code-payments/flipcash-design). `.claude/settings.json` registers its marketplace once you trust this folder; install it once per machine with `claude plugin install flipcash-design@flipcash-design --scope local`, then run the skills as `/flipcash-design:<skill>`. Every worktree of this repo loads that install, and `--scope project` would rewrite the tracked `.claude/settings.json`. To review a UI, motion or haptics change, run `/flipcash-design:critique`; the Android checks it adds are in `.claude/docs/design/implementation.md`.

## Definition of Done

A code change is done when the touched modules' unit tests pass and `./gradlew :apps:flipcash:app:compileDebugKotlin` succeeds.

A change that touches UI, motion or haptics is also done only after `/flipcash-design:critique` runs on it and each finding is fixed or answered with a reason.

A bug fix adds a regression test that fails before the fix and passes after it. If the bug only reproduces on a device, the report says so and names the Loupe check that stands in for the test.

Tests for gestures and pointer input replay the sequence a finger makes on the device, such as a partial reveal followed by a full swipe. A semantics action or a single fling can pass while the real gesture fails: the leading swipe's reset and the desktop peek toggle both did.

After editing a build script, run one of its tasks with the configuration cache on before any `--no-configuration-cache` run. A run with the cache off says nothing about whether the script is cache-compatible.

Before writing a fix for a failed dependency download, get the failing request's HTTP status and URL from the log (Gradle prints them as `Could not GET '<url>'. Received status code <n>`). #2040 moved Robolectric's jar downloads into Gradle without knowing why they failed; the cause was a Maven Central 429, and the same download failed again from Gradle. A build change that adds or moves downloads is not done until the workflows that run the affected tasks pass from an empty cache. The `Flipcash2 tests (cold cache)` check does that for the test tasks of Flipcash2's `test` job, not its lint, on PRs that touch build scripts or version files.

A timeout bounds the whole operation its budget covers (a receiver's `goAsync` window, a locked sheet), and its tests make each await in it never answer, the last one included. A notification reply's first bound covered its sign-in wait but not the send after it, so an offline reply still spun past the receiver's window.

## Pipeline

Cross-platform work is coordinated from `code-payments/flipcash-client-orchestrator`, whose
`docs/pipeline.md` sets the stages a change passes before its PR opens: verify, then parity when
the change exists on both apps, hotspot-check when it touches shared logic (key derivation, curve
math, transaction and intent building, Ed25519, Base58, amount models), then review. A session here
does not load that file, so a brief from its `/route` lists the stages to run. Without a brief,
verify the change and review it before opening a PR. Review may be skipped only when the whole diff
is copy, a flag flip or config, and the report says so.

End the report with one line per stage entered, `stage: <from> → <to>`, naming the skip rule for
any skipped stage, e.g. `stage: verify → open PR (review skipped: config-only)`.

If a PR changes behaviour that also exists on iOS, add the `adopt` label. It hands the PR to the orchestrator, which drafts a spec and test vectors from the diff and ports the change to iOS. Only people with triage access can apply labels, and a PR without the label is not adopted. Skip the label when the PR body says "Android only by design".

## Namespaces

- App: `com.flipcash.app.android` (no `applicationIdSuffix` — debug and release share the ID, so installing one replaces the other)
- Legacy/shared: `com.getcode`
- Features: `com.flipcash.features.*`
- Shared modules: `com.flipcash.shared.*`
- UI: `com.getcode.ui.core`

## Git Conventions

- Conventional commits: `feat:`, `fix:`, `chore:`, with optional scope in parens (e.g., `feat(oc):`, `fix(tokens):`)
- Main branch: `code/cash` (on the `origin` remote). There is **no** `main` branch — open PRs against `origin/code/cash` and branch new work from it. Ignore any tooling that reports the default/base branch as `main`.
- CI runs on all PRs (tests via Fastlane)
- Start a PR body from `.github/pull_request_template.md`. `gh pr create --body`, `--body-file` and the API don't add it. Delete its craft checklist when the PR changes no UI.