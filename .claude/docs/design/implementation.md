# Design implementation notes: Android

> **Work in progress.** This is a base for Android's full design pass, which is still TBD. It holds
> only the critic's Android checks and what the critique skill needs to run here. The per-rule
> mapping to tokens and components that iOS's notes carry, and a `components.md` catalog, are not
> written yet.

What the `flipcash-design` plugin's agents and skills need from this repo. The rules live in the
plugin (`docs/design-standard.md`, `docs/design-decisions.md`, `docs/lenses/`). Install the plugin
as `CLAUDE.md` describes.

Screens are under `apps/flipcash/features/`; the shared UI library is `ui/components`, `ui/theme`
and `ui/core` (see `docs/architecture/07-design-system.md`).

## Agents: what the plugin's agents read here

### Critic

- **No catalog fallback.** This repo has no `components.md` yet; judge reuse against
  `ui/components`.
- **Android checks**, on top of the lenses:
  - Spring and tween specs follow the motion lens, not one-off values.
  - Haptics go through `LocalVibrator` or `LocalHapticFeedback`, one per event, and never fire from
    an animation's end.
  - Text is in `sp` and survives the largest font scale and display size; no fixed height or width
    clips it.
  - When the animator duration scale is 0 (`rememberAnimationScale` in `ui/core`,
    `rememberReducedMotion` in `apps/flipcash/shared/chat-ui`), a reduced-motion path keeps the
    fade and drops the movement.
  - The change matches its iOS counterpart PR. Judge parity only from what the brief supplies.
- **Missing sources:** mark a check "not checked" when its source is missing, such as an iOS PR
  the brief does not name.

## Skills: what the plugin's skills read here

### Critique

- **Base branch:** `origin/code/cash`. This repo has no `main`.
- **Lens triggers:** `motion.md` also when the diff touches haptics (`LocalVibrator`,
  `LocalHapticFeedback`); its rule 17 and its Haptics specifics cover them.
