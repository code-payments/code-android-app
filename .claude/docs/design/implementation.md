# Design implementation notes: Android

What the `flipcash-design` plugin's agents and skills need from this repo. The rules live in the
plugin (`docs/design-standard.md`, `docs/design-decisions.md`, `docs/lenses/`). Install the plugin
as `CLAUDE.md` describes. The component catalog is `components.md` beside this file.

Screens are under `apps/flipcash/features/`; the shared UI library is `ui/components`, `ui/theme`
and `ui/core` (see `docs/architecture/07-design-system.md`).

The redesign lands as a stack of `android-handoff/NN-*` branches. Where a rule below names a PR
number, it means that branch; until it merges, the rule describes what is coming, not the code.

## Engineering rules for design review

The critic flags these, and the carpenter follows them.

### Light mode: colours only through slots

From PR 16 the app follows the system appearance, so a colour that does not come from
`CodeTheme.colors` is wrong in one of the two.

- No `Color.White`, `Color.Black`, `WhiteNN`/`BlackNN` constants (`White10`, `Black40`, …) or raw
  hex (`Color(0x…)`) outside `ui/theme` and `apps/flipcash/shared/theme`. `Color.Transparent` and
  `Color.Unspecified` are fine.
- A translucent white maps to the fill slot it stands for (`fillSubtle`, `fillControl`,
  `fillSelected`, `backgroundRow`), never to black at the same alpha.
- The dark app must not move. When no role holds the literal's dark value, use the pairs in
  `apps/flipcash/shared/theme/.../AppearanceColors.kt` (`textMuted`, `hairline`), which keep the
  literal in dark and take a role in light, or add one there with the light value iOS chose for
  that surface. White half-strength text becomes `textMuted()`, not
  `textMain` at 50%: black at 50% fails 4.5:1 on white. White-on-colour (a check on the blue disc,
  a glyph on a swipe action) is `onAction`, white in both.
- A white-baked drawable drawn with `Image` gets `colorFilter = ColorFilter.tint(textMain)`, or is
  drawn with `Icon`; a two-colour one needs a light variant chosen by `CodeTheme.colors.isDark`
  (resources don't follow the in-app appearance), as `SelectionMark` does.
- On a page coloured from an image (inside `ProvideBleedPalette`), content colours come from
  `BleedPalette.current` instead: its page, text, hairline and control colours are solved for
  contrast on that image's colour in each appearance. A `FlipcashButton` there takes them through
  `containerColor` / `contentColor`; nowhere else passes those.
- Exempt: surfaces that stay dark in both appearances, which PR 02 wraps in
  `ProvideColorScheme(FlipcashDarkColors)` (the scanner, gold bar, tip card, received funds, the
  payment-request card, `TimeToPaySheet`, the group card, the chat camera and media viewer, the
  access key), the ones PR 15 added (the bill editor's controls on the bill's backdrop, the You
  tab's unclaimed tip-card stand-in, a search currency card on its bill colours, the staff log
  console, and the You tab's gear while a cover photo is under it), and the exporters that render
  them. A module that can't see `FlipcashDarkColors` (`ui/*`) uses
  `ProvideColorScheme(LocalDarkColorScheme.current)`, or reads `LocalDarkColorScheme.current` for one
  value, as the destructive button's label does.
- In the chat (`apps/flipcash/shared/chat-ui`, `features/messenger`), a value that is an alpha
  of white in dark goes through a `ChatStyle` helper that keeps the dark value and names the light
  one: `ChatStyle.ink(dark, light)` (`textMain` at an alpha: labels, glyphs, borders drawn as ink),
  `ChatStyle.wash(dark, light)` (white in dark, the `#787880` system grey in light: highlight
  discs, skeletons, link pills), `ChatStyle.recess(dark, light)` (black in dark, `#747480` in
  light: wells sunk into a card), `ChatStyle.hairline(dark)` (white at that alpha in dark,
  `rowSeparator` in light) and `ChatStyle.boostCount`. Opaque chat surfaces are `ChatColors` roles
  (`stripSurface`, `attachTint`, `alertTint`, `alertRing`, `glassTint`). A name colour drawn on a
  light ground goes through `readableOnLightGround()` (`ChatQuote.lightNameColor()`,
  `MentionSuggestionList`).
- Also exempt, kept as literals: alpha masks (`DstIn` gradients drawn in `Color.Black`); chrome over
  a photo (badges, scrims, the unavailable label, icon buttons over a cover); an object's own
  colours (the ticket's `PAPER`/`INK`, the alert avatar's pastel palette and its black initials, a
  glyph on a coloured disc); shadows (`bubbleShadow`); white on the focus-blue badge; and preview-
  or inspection-only code. The user card and a photo's reply quote stay dark, as on iOS, through
  `ProvideColorScheme(FlipcashDarkColors)`. The composer chip's remove button is not exempt: its
  glyph is `textMain` over a `backgroundMain` dot, so it is a black disc in light, even over a
  photo (iOS `ComposerChipStrip`).
  Each kept literal carries `// colour-literal: <reason>` naming which of these it is.
- Check a diff with:
  ```bash
  git diff origin/code/cash... -U0 -- '*.kt' ':!ui/theme/**' ':!apps/flipcash/shared/theme/**' \
    | grep -nE '^\+.*(Color\.(White|Black)\b|Color\(0x|\b(White|Black)[0-9]{2}\b)'
  ```
- `./gradlew checkColourLiterals` (in `flipcashTestDebug`) fails on any colour literal in a main
  source set under `ui` or `apps` outside the exempt roots (`ui/theme/`,
  `apps/flipcash/shared/theme/`, `ui/resources/`, the scanner, the bills, the staff log console
  `features/device-logs`, `TimeToPaySheet.kt`, the chat media viewer), matched from the start of
  the path, so a `ui/theme` package inside `ui/components` is still checked. Don't exempt a module
  whose components are hosted on a page: the bill editor's playground also draws on the currency
  creator's page, so its chrome takes slots and only its colour art and the scaffold's top bar
  (on the bill's backdrop) are marked. A literal that must stay carries
  `// colour-literal: <reason>` on its line or the line above. PR 15 swept the literals and PR 16
  made the check an error; `-Pflipcash.colourLiterals.strict=false` lists them as warnings
  instead, for a local sweep.
- A colour one component draws that no slot carries goes in `ui/theme/.../ComponentColors.kt`,
  keyed by `isDark`, under iOS's name for it; never a literal at the call site.
- A picture with a light variant ships it as `<name>_light` and is picked by
  `CodeTheme.colors.isDark`; a white-baked drawable without one is tinted `textMain` where it is
  drawn.
- Stay dark in light as well: the TopBar's coloured banner (its ink and divider are fixed) and
  `TokenCard`, which is pinned to the dark scheme like the other money cards.

### System bars: the icons follow what is under them

From PR 16 the app follows the system appearance, so the status and navigation bars' icons are
dark in light and light in dark, applied to the window at the app's root (`SystemBarsAppearance`
in `App.kt`, from the `SystemBarIconsState` MainActivity provides as `LocalSystemBarIcons`).

- **A full-screen surface that stays dark calls `StayDarkSystemBars()`** (`ui/theme`
  `SystemBarIcons.kt`) beside its `ProvideColorScheme(FlipcashDarkColors)`: the scanner, the
  photo viewer (`ChatPhotoOverlay`, until it starts closing), the group card, the staff log
  console. A wrapper alone keeps the colours dark but leaves dark icons on them in light.
- **A screen whose backdrop under a bar is not the app's** asks for that bar with
  `SystemBarIcons(lightStatusBarIcons, lightNavigationBarIcons)`; null leaves the bar to what is
  composed beneath. The public group profile asks for light status icons over its cover photo
  and the page colour's own past it and on the navigation bar; the person and private group
  profiles and the You tab ask the same of the status bar alone (`isCoverUnderBar`). A stay-dark panel that runs under
  the navigation bar over a page asks for that bar alone: the received-cash modal
  (`ReceivedFundsConfirmation`) asks for light navigation icons and leaves the status bar.
- **A bill over a page is presented dark**, as iOS presents it: `BillOverlay` raises the shared
  scrim with `ScrimController.show(stayDark = true)`, so `ScrimOverlay` draws the dark scheme's
  60% scrim and asks for light icons on both bars while it is up, in either appearance
  (`BillScrimTest`). Over the scanner there is no scrim; the scanner's own request stands.
- **The newest composed request for a bar wins**, and leaving composition withdraws it, so don't
  save and restore the window's flags by hand. Never write `isAppearanceLightStatusBars` on the
  activity's window from a screen.
- **A full-screen window of our own over the activity's takes the bars.** The system reads their
  icons from the top full-screen window of the visible activity, even one whose content is hidden,
  so a raw `Dialog` window that spans the screen gives its own window the icons the screen
  resolved (`LocalSystemBarIcons`), as the attach surface's does (`AttachSurfaceBarIconsTest`).
  Left alone, its theme's light icons drew white on a light chat.
- **Sheets:** the sheet scene asks for the sheet's appearance on the navigation bar (and on the
  status bar for a fullscreen sheet) and leaves the status bar over the scrim to the screen
  beneath; a tray's card runs under the navigation bar, so it asks for that bar too, and so does
  the in-window sheet (`InWindowSheet`). An M3 `ModalBottomSheet` draws in its
  own dialog window, and M3 rewrites that window's flags from `properties` on every recomposition
  of the sheet (falling back to the sheet's content colour), so never write them from the sheet's
  content: pass `properties = sheetBarIconProperties()` (messenger), read in the sheet's scheme. It
  gives the status bar the resolved icons of the screen beneath and keys the navigation bar to the
  sheet's own scheme, so `TimeToPaySheet`, which stays dark, gets light ones.
- **The launch window and splash** take `splash_background` and `splash_mark` from
  `values`/`values-night` (backgroundMain and textMain); the launcher's own mark stays white.
- **An appearance switch recomposes, it doesn't recreate.** MainActivity declares
  `configChanges="uiMode"`; state that reads the appearance outside composition (a cached
  bitmap, a resource read once) must re-read it on a configuration change.
  `FollowSystemAppearanceTest` holds the in-place switch.
- The Labs Appearance override (System, Light, Dark) is debug-only and defaults to System; the
  splash still follows the system under it, as resources can't see it. Once the app draws,
  `AppTheme` (`SystemBars.kt`) repaints the window in the theme's backgroundMain and keeps it in
  step through an in-place switch.

### Type: a role, three weights, the bundled face

- Content text starts from a `CodeTheme.typography` role; chrome (M3 components) takes
  `MaterialTheme.typography`, which the bridge sets to the M3 scale in the same Roboto.
- Weights are 400, 500 and 600 only. No `FontWeight.Bold`/`W700`: the family has no 700, so a
  bold request draws 600. `bolded()` is 600.
- A `TextStyle(...)` built without a role names no family and draws the system face, which an OEM
  can replace (and desktop draws its OS sans). Copy a role instead.
- Amounts set `fontFeatureSettings = "tnum"` (the display roles and the keypad's digits already
  do). `nonScaledSp` is for the cash bill only.
- Check a diff with:
  ```bash
  git diff origin/code/cash... -U0 -- '*.kt' ':!ui/theme/**' \
    | grep -nE '^\+.*(FontWeight\.(Bold|ExtraBold|Black|W[789]00)|\bTextStyle\(|nonScaledSp)'
  ```

### Buttons: FlipcashButton, and the gate stays in it

- A titled button is a `FlipcashButton` (`ui/components` commonMain); `CodeButton` is a deprecated
  shim from PR 05 that no production code calls. A custom tap target that is not a button uses `Modifier.pressable`. Press
  feedback is the bounded ripple only: no scale, no M3 Expressive shape morph.
- A money action passes its in-flight state as `isLoading` / `isSuccess`. The button never calls
  `onClick` in either, whatever `enabled` says; don't rebuild that gate at the call site, and
  don't draw a spinner or check inside a button's label.
- Heights come from `ButtonMetrics` (56 dp, 40 dp compact, 32 dp pill, 48 dp text link), never a
  `Modifier.height` at the call site. Keep M3's 48 dp minimum touch target: don't provide
  `LocalMinimumInteractiveComponentSize` 0 or M2's enforcement flag around a button.
- Check a diff with:
  ```bash
  git diff origin/code/cash... -U0 -- '*.kt' \
    | grep -nE '^\+.*(CodeButton\(|ButtonState\.|LocalMinimumInteractiveComponent)'
  ```

### The bottom edge: `bottomEdgePadding`, not the navigation bar's inset

- A screen whose last thing is an action pads the view that meets the bottom with
  `Modifier.bottomEdgePadding()`, or `bottomEdgePaddingUnderTextLink()` when the action is a text
  link (`ui/core`). In gesture navigation that puts the button 32 dp from the glass (the handle is drawn about
  10 dp from the edge, so 20 dp sat just above it); it sits 20 dp above the 3-button bar and rides
  the keyboard by itself.
- No `navigationBarsPadding()` or `windowInsetsPadding(WindowInsets.navigationBars)` on that view or
  any ancestor of it: the ancestor consumes the gesture handle's inset and adds it back. Content
  beside the actions that should stay clear of the bar pads itself.
- No `imePadding()` with it: the modifier takes the keyboard's inset, so the keyboard lifts the
  actions once.
- Stacked actions sit `ButtonMetrics.Gap` apart.
- Not for sheets (trays inset themselves from 10), the tab bar, the chat composer, a scrolling
  list's footer, or a screen that ends in text.
- Check a diff with:
  ```bash
  git diff origin/code/cash... -U0 -- '*.kt' \
    | grep -nE '^\+.*(navigationBarsPadding\(\)|WindowInsets\.navigationBars|imePadding\(\))'
  ```
### The swipe: one commit rule, one commit path

- A swipe that commits money is `SlideToConfirm`. Its commit rule (past 70% of the thumb's travel,
  or past 50% with a fling headed 200 dp further, never from rest) and its single commit path
  (release and TalkBack, gated on `enabled`, `isLoading`, `isSuccess` and a waiting commit) live in
  the component. Don't rebuild either at a call site, and don't call `onConfirm` from elsewhere.
- The swipe stays closed until the thumb has settled back at Start, and only a drag that began
  there can commit. Phase returns to Rest as the thumb starts back, and a touch then would commit
  on the last swipe's position; gate on the settle, not the phase.
- Compose delivers a system cancel (a shade pull, palm rejection) to a drag as a release with zero
  velocity; only the pointer event tells them apart (a cancel arrives already consumed). The swipe
  checks this so a cancelled drag past 70% never commits; keep that check if you touch its input.
- The rule's numbers are tokens (`SwipeMetrics`, `metrics.swipe`). Changing them, or the rule,
  changes when money moves: it needs an Android dev's sign-off and must keep `SlideToConfirmTest`
  and `SwipeTokenConformanceTest` passing.
- A screen around a swipe reads `onProgress` to dim or lock itself (amount entry dims to 10% and
  locks its keypad while the thumb is off rest); it doesn't read the drag.

### minSdk 29, and Material 3 Expressive only where stable

- **Stable APIs only.** No `@OptIn(ExperimentalMaterial3ExpressiveApi::class)`. An Expressive
  component is used only where it is stable in the stack its source set compiles against: Jetpack
  material3 from the Compose BOM (`compose-bom` in `gradle/libs.versions.toml`) for androidMain,
  Compose Multiplatform material3 (`compose-multiplatform-material3`) for commonMain. Otherwise use
  the plain M3 component with Flipcash springs and shapes. The existing `ModalBottomSheet` opt-ins
  stay.
- **Nothing the design depends on needs more than API 29.** Anything above 29 is an enhancement,
  with a fallback that still carries the design:
  - no dynamic colour;
  - blur (`Modifier.blur`, `RenderEffect`, API 31) only over a scrim or tonal surface that reads
    without it;
  - no AGSL `RuntimeShader` (API 33);
  - predictive back as an enhancement, `BackHandler` below;
  - haptic constants above API 29 have a Compose fallback;
  - status-bar icon appearance goes through `WindowInsetsControllerCompat`.
- **No `android.os.Build` in commonMain.** Desktop compiles it.
- Check a diff with the grep below, then read each `SDK_INT` gate for an `else` that draws the
  design:
  ```bash
  git diff origin/code/cash... -U0 -- '*.kt' \
    | grep -nE '^\+.*(ExperimentalMaterial3ExpressiveApi|dynamic(Light|Dark)ColorScheme|RuntimeShader|Build\.VERSION)'
  ```

### Top bars and the tab shell

From PR 07:

- **A screen's top bar is `AppBarWithTitle`; a tab home's is `TabTopAppBar`.** Don't build
  a `Row` of a back button and a `Text`. Controls in either bar are `AppBarDefaults` controls or
  `AppBarDefaults.IconAction`, not `CircularIconButton`. The public group profile (PR 14) is a
  transparent `AppBarWithTitle` over its cover, its controls in `LocalDarkColorScheme` while the
  photo is behind them, filling with the page colour once the cover has scrolled under it. A popup
  a control opens (the ⋯ menu) wraps itself in `ProvidePageColorScheme` to take the app's scheme
  back, as a Popup inherits the bar's locals. The
  private group profile and `ChatProfileScreen` hold their bar in `LocalDarkColorScheme` the same
  way while a cover photo is under it (`isCoverUnderBar`), but their ⋯ stays on
  `CircularIconButton` glass and `glassNavigation` puts the back on the same glass, so both read
  on any photo; You's `ProfileBarButton` puts its close on its gear's glass the same way. Search
  and the scanner's gallery button are floating chrome, not bars.
- **A tab home's large title is the list's first item, not part of the bar.** `TabTopAppBar`
  holds only the pinned controls (Groups' +, Money's avatar). `TabLargeTitle` goes first in the
  list, which is padded by the bar's height less `TabTitleDefaults.RowHeight`, so at rest the title
  sits in the bar's row on the 16 dp keyline and scrolls away with the list. There is no collapsed
  or centred title. A full-height empty or loading item uses `fillParentMaxSizeBelowTabTitle()`, or
  the list overflows by the title's row. A list with horizontal padding passes it as
  `listHorizontalPadding` so the title still lands on the keyline.
- **`contentPadding` on a bar is M3's:** its top and bottom add to the 64 dp. Pass horizontal
  padding only, or none.
- **Bar geometry is M3's.** 64 dp, controls on 48 dp targets, glyphs on the 16 dp keyline
  (`AppBarDefaults.ControlInset`). A test that taps the bar reads node bounds rather than
  hard-coding offsets.
- **Floating chrome is tonal.** The tab bar, its search button and the search pill use
  `Modifier.floatingSurface`; new floating chrome does too, not `floatingGlass`.
- **Robolectric drags lose the touch slop** (16 px at mdpi) before any scroll arrives, and events
  inside `performTouchInput` are processed only after the block. Add the slop to a drag that must
  scroll an exact amount, and read state after `waitForIdle`.

### Trays: the card on the sheet seam

- **A tray is a `Tray` / `TrayStack` on a `TraySheet` route or in `InWindowTraySheet`,** never
  M3 `ModalBottomSheet`. The sheet draws no surface; the card draws its own. An alert, error or
  confirm goes through `BottomBarManager`, which draws it as a tray: don't build one by hand.
- **A pick that applies a request is select-then-confirm** (Mute, Restrict): `TrayOptionRow`s
  only select, one CTA applies, `isLoading` while the request runs (the button's gate holds a
  second tap) and the rows `enabled = false`; the tray closes when the answer is in, not on the
  tap, and a failure raises the error tray after it. A choice that acts at once (the Add Money
  picker) is the row alone, with no action bar.
- **A tray closes by sliding down, and a touch can catch that slide.** Code that hides a tray and
  then acts (runs a callback, pops a route) retries the hide until it is down and disables the
  sheet's gestures while closing, as `BottomBarContainer` does; a caught slide otherwise strands
  the tray.
- **The detent never animates.** The card reports its taller height at once and its shorter one
  only after `TrayMotion.Resize` settles, and the keyboard lifts the card by an `offset`, outside
  the measure. A change that feeds an animated height into the card's measure, or puts
  `animateContentSize` or `imePadding` on the card or the tray layer, brings back the #1929
  layout loop (`WrapContentSheetLayoutLoopTest` covers the tray case). The keyboard's height
  enters the measure only as a cap on the card, from the IME animation's end points, so a tall
  card scrolls its page instead of rising under the status bar.
- **The card runs edge to edge,** as Android's own sheets do: full width up to 640 dp on the
  screen's bottom edge, `TrayMetrics.CornerRadius` (M3's extra-large 28 dp) on its top corners
  only. Its surface runs down behind the navigation bar and `TrayCard` pads its contents above
  `WindowInsets.navigationBars`; the keyboard lifts it by the IME's height less that bar's, so the
  strip stays behind the keyboard. At its tallest it stops `TopInset` (8 dp) below the status bar.
- **Tray metrics are tokens.** `TrayTokenConformanceTest` matches `TrayMetrics` to the shared
  `tray` group and `TraySheetDefaults` to `TrayMetrics`; change a value in the tokens first.
- **The 64 dp tray mark draws the 1.5 px `CentralIcon.light` glyph.** Add one by putting the
  icon in `LIGHT` in `scripts/central-icons/CentralIcons.java` and regenerating, never by hand.

## Agents: what the plugin's agents read here

### Surveyor

- **Screen folders:** `apps/flipcash/features/*/`.
- **UI folders:** `ui/components`, `ui/core`, `ui/theme`, `ui/resources`, `apps/flipcash/core-ui`,
  `apps/flipcash/shared/common-ui`, `apps/flipcash/shared/chat-ui`, `apps/flipcash/shared/theme`,
  `apps/flipcash/shared/bills`, the app shell
  `apps/flipcash/app/src/main/kotlin/com/flipcash/app/internal/ui/`, and the sheet and scrim scenes
  under `ui/navigation/src/*/kotlin/com/getcode/navigation/` (`scenes/`, `scrim/`).
  `.github/CODEOWNERS` lists the same UI paths.
- **Locate:** `git grep -n 'fun <Name>(' -- '*.kt'`; consumers:
  `git grep -n '<Name>(' -- apps ui ':!*Test.kt'`.
- **Value greps** on the files:
  - colour: `Color\(0x|Color\.(White|Black)|\b(White|Black)[0-9]{2}\b|\.copy\(alpha`
  - size: `[0-9.]+\.(dp|sp)\b`
  - type: `TextStyle\(|fontSize|FontWeight`
  - shape: `RoundedCornerShape\(|CircleShape`
  - motion: `spring\(|tween\(|keyframes|animate[A-Z]\w*AsState|AnimatedVisibility|AnimatedContent|updateTransition|Animatable`
  - haptics: `LocalVibrator|LocalHapticFeedback|performHapticFeedback`
- **Tokens:** `CodeTheme.colors.*`, `CodeTheme.typography.*`, `CodeTheme.dimens.*`,
  `CodeTheme.shapes.*` and its extensions in `ui/theme/.../Shape.kt`, the specs in `ChatAnimations`,
  the transcript values in `ChatStyle` (`apps/flipcash/shared/chat-ui`), and drawable resources. The `WhiteNN`/`BlackNN` constants count as **literals**: they do not
  change with the appearance.
- **Previews:** `@Preview` with `@PreviewWrapper(FlipcashThemeWrapper::class)`
  (`apps/flipcash/shared/theme/.../FlipcashPreview.kt`). `FlipcashPreview {}` is deprecated.
  Parameter providers are in `ui/components/src/androidMain/.../utils/PreviewParameters.kt`.
- **Range:** `git log <from>..origin/code/cash --format='%h %s' -- <folders>`.

### Carpenter

- **Rule docs:** `CLAUDE.md`, `docs/architecture/07-design-system.md`, and the engineering rules
  above.
- **New shared component:** in `ui/components`, in `src/commonMain` unless it needs an Android API
  (then `src/androidMain`). It gets a KDoc contract, a `@Preview` wrapped in
  `FlipcashThemeWrapper`, and a row in `components.md`.
- **Build:**
  ```bash
  ./gradlew :apps:flipcash:app:compileDebugKotlin
  # also when the touched src/commonMain module is a dependency of :apps:desktop
  ./gradlew :apps:desktop:compileKotlin
  ```
  `:apps:desktop:compileKotlin` compiles only the modules in the desktop app's dependency graph.
  Check the `project(...)` lines in `apps/desktop/build.gradle.kts`, or for transitive ones
  `./gradlew :apps:desktop:dependencies --configuration runtimeClasspath | grep project`. A
  commonMain module outside that graph is covered by `compileDebugKotlin`.
- **Narrowest test:** `./gradlew :<module>:testAndroidHostTest --tests '<Class>'` for a module
  with `src/commonMain` or `src/androidMain`; `./gradlew :<module>:testDebugUnitTest --tests '<Class>'`
  otherwise.
- **Transcript values:** a bubble, row, money-card, pill or mention value lives in `ChatStyle`
  (chat-ui commonMain) under its iOS constant's name, its colour in `ChatColors`. Change it there
  and in the `chat` block of the plugin's `tokens/design-tokens.json` together;
  `ChatStyleTokenConformanceTest` fails until both agree.
- **Named springs:** a chat spring lives in `ChatAnimations` with a comment naming its iOS spring.
  Change both together, and the motion block of the plugin's `tokens/design-tokens.json` in a PR
  there.
- **Off limits:** money and amount logic (`apps/flipcash/shared/payments`,
  `apps/flipcash/shared/amount-entry` outside its screen, amount formatting); navigation structure
  (routes, `CodeNavigator`, `Router`); the cash bill chain (`apps/flipcash/shared/bills`,
  `CustomSwipeToDismiss`); build configuration (`*.gradle.kts`, `build-logic/`, `gradle/`), CI
  (`.github/`), Fastlane, the manifest; `.claude/`. A brief that needs one of these becomes a
  conversation with Brandon.

### Critic

- **Catalog:** `components.md` beside this file. It is a skeleton: judge reuse against it and
  `ui/components`, and treat a planned row as not built yet.
- **Engineering rules:** the sections above.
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

### Walkthrough

- **Main:** `origin/code/cash`. PRs are squash-merged, so one commit is one PR and its `(#N)` is
  the number.
- **Punch list:** `.claude/plans/<YYYY-MM-DD>-walkthrough.md`. `.claude/plans/` is gitignored, so
  the file stays on the machine that ran it; on another machine, pass `--since`.
- **Folders:** the Surveyor's screen and UI folders.
- **Version bump:** `git log origin/code/cash --format='%h %s' --grep='update Flipcash versioning' -1`.
- **Engineer for defects:** Brandon.
- **Build, run, screenshot:** needs the Android SDK; without it, run with `--no-build`. On a machine
  with it: `./gradlew :apps:flipcash:app:installDebug`, then `adb exec-out screencap -p > <file>`.
  The desktop app renders the wallet off-screen with `./gradlew :apps:desktop:snapshot -Pout=<file>`
  (`-Pscreen=link` for the link screen).
