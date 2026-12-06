# 07 — Design system

The `ui/*` modules are the shared visual layer: theme tokens, reusable Compose
components, string/drawable resources, the camera scanner, and biometric prompts.
They depend only on `libs/*` and each other — **never on app/feature modules** — so
they can be reused everywhere without creating cycles (see
[01 — Modules & boundaries](01-modules-and-boundaries.md)).

```mermaid
graph TD
    Feature["Feature screen (Compose)"]
    Components[":ui:components — buttons, bars, pills, sheets"]
    Core[":ui:core — primitives, modifiers, RestrictionType"]
    Theme[":ui:theme — colors, type, shapes, spacing"]
    Resources[":ui:resources — strings, drawables"]
    Scanner[":ui:scanner — camera / Kik code capture"]
    Biometrics[":ui:biometrics — biometric prompt state"]
    Libs["libs/* (currency, models, datetime, ...)"]

    Feature --> Components --> Core --> Theme
    Feature --> Resources
    Feature --> Scanner
    Feature --> Biometrics
    Components --> Libs
```

## The modules

| Module | Role |
|--------|------|
| `:ui:theme` | Color, typography, shapes, spacing tokens, read through `CodeTheme`. A light and a dark palette, picked by the system's appearance (see [Theme](#theme)). |
| `:ui:components` | Reusable composables — app bars, buttons, pills, bottom sheets, list rows. Depends on `libs/currency`, `libs/models`, `libs/network/exchange`, and `ui/theme`. |
| `:ui:core` | Lower-level Compose primitives, modifiers, and shared types (e.g. `RestrictionType`). Re-exported by components via `api(...)`. |
| `:ui:resources` | Strings and drawables, behind `ResourceHelper` so non-Compose code can resolve them too. |
| `:ui:navigation` | The navigation runtime used by the app: `CodeNavigator`, `BaseViewModel`, flow-route types. (See [02](02-state-and-dependency-injection.md) and [03](03-navigation.md).) |
| `:ui:scanner` | Camera preview and Kik-code capture surface used by the scanner feature. |
| `:ui:biometrics` | `rememberBiometricsState` and `LocalBiometricsState` for gating sensitive screens. |
| `:ui:testing` | Compose test utilities and `LocalUiTesting` for UI-test affordances. |

## How features consume the UI layer

Feature modules don't declare the UI layer by hand — the
`flipcash.android.feature` convention plugin injects `:ui:core`, `:ui:components`,
`:ui:navigation`, `:ui:resources`, and `:ui:theme` automatically (see
[01](01-modules-and-boundaries.md)). So a screen can use the shared components and
theme tokens immediately, and only adds an explicit dependency for the less common
pieces (`:ui:scanner`, `:ui:biometrics`).

## Compose conventions

- **State in, events out.** Components are stateless where possible: they take state
  plus callback lambdas and let the caller's `BaseViewModel` own the state (see
  [02](02-state-and-dependency-injection.md)).
- **Theme tokens, not literals.** Colors, type, and spacing come from `:ui:theme`
  rather than hard-coded values. Colours come only from `CodeTheme.colors`: a
  `Color.White`, `Color.Black`, `WhiteNN`/`BlackNN` constant or raw hex outside
  `ui/theme` and `apps/flipcash/shared/theme` is wrong in one of the two appearances.
- **Resources via `ResourceHelper`.** Strings/drawables resolve through `:ui:resources`
  / `LocalResources` so logic modules (which have no Compose) can format text too.
- **Ambient controllers via `Local*`.** Cross-cutting UI controllers (toasts,
  scrim, biometrics, navigator) are read from composition locals rather than passed
  down by hand.

## Theme

**Today.** `DesignSystem()` in `:ui:theme` provides one dark `ColorScheme`, the
typography and the dimensions through `CodeTheme`, under an M2 `MaterialTheme`.
Flipcash builds its scheme in `apps/flipcash/shared/theme`
(`FlipcashDesignSystem.kt`). Before redesign PR 16, `FlipcashApp` forced `MODE_NIGHT_YES`.

**Landing over the `android-handoff/*` stack.** The redesign brings Android to the
iOS design, one PR at a time:

- **Colour (02).** The slots take the iOS colour role names; Android's bill-pill
  `action` becomes `billPill`, and the missing iOS roles are added. Every slot has a
  dark and a light value in `FlipcashDarkColors` and `FlipcashLightColors`, chosen by
  `isSystemInDarkTheme()`. The values match iOS and are pinned from the shared
  `tokens/design-tokens.json` in `code-payments/flipcash-design`, with a conformance
  test in `apps/flipcash/shared/theme`. An M3 `MaterialTheme` is bridged from the
  slots, so M3 components stop falling back to the baseline purple. Surfaces that
  stay dark in both appearances (the scanner, the tip card, payment-request cards,
  exports) wrap their content in `ProvideColorScheme(FlipcashDarkColors)`. No
  dynamic colour. Surfaces are tonal, not glass.
- **Type (04).** A bundled variable Roboto replaces Avenir Next, at weights 400,
  500 and 600, on Android and desktop. Content reads `CodeTheme.typography`, whose
  roles match iOS `AppFonts` by name and size; M3 chrome takes the M3 type scale in
  the same face.
- **Light mode (15, 16).** 15 replaces the remaining colour literals with slots, and
  `checkColourLiterals` fails on a new one from 16. From 16 the app follows the system
  appearance, with no flag: `MODE_NIGHT_YES` is removed, `MainActivity` handles `uiMode`
  itself so a switch recomposes in place, the launch window and splash take
  `values`/`values-night` colours, and a debug build can still pin an appearance in
  Labs. The system bars' icons follow the appearance, and a full-screen surface that
  stays dark asks for light icons with `StayDarkSystemBars()` (`SystemBarIcons` in
  `:ui:theme`).
- **Material 3 Expressive** only where it is stable in both pinned stacks (Jetpack
  material3 for androidMain, Compose Multiplatform material3 for commonMain), and
  nothing the design depends on needs more than minSdk 29.

The component catalog and the rules design reviews check are in
`.claude/docs/design/components.md` and `.claude/docs/design/implementation.md`.

## Why this matters

Keeping the design system in `ui/*` with a no-app-dependencies rule means visual
consistency is shared, not copy-pasted, and the convention-plugin baseline means
every feature starts from the same component and theme set with zero boilerplate.
