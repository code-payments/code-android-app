# Components: the Flipcash Android catalog

What exists in the shared UI library (`ui/theme`, `ui/core`, `ui/components`) today, when to use
each piece, and what the redesign stack (`android-handoff/02`–`16`) adds. Read it with the
`flipcash-design` plugin's House Standard and `implementation.md` beside this file.

**This is a skeleton.** Each row names a component and its file; it does not yet record every
variant, state and value the way the iOS catalog does. Each redesign PR adds rows for what it
builds and moves its planned row into the catalog. Use counts are left out: the surveyor counts
with a grep when it needs one.

Paths: `C/` = `ui/components/src/commonMain/kotlin/com/getcode/ui/`, `A/` =
`ui/components/src/androidMain/kotlin/com/getcode/ui/`. commonMain pieces also compile for the
desktop app; androidMain pieces do not.

## How to choose (today)

```
I need a button
├── It commits money → SlideToConfirm (label "Swipe to Send" / "Swipe to Pay" / "Swipe to Send Back")
├── It is the screen's next step → FlipcashButton(style = Filled), one per screen
├── It is a secondary action → FlipcashButton(style = Subtle)
├── It confirms something destructive (Leave, Log Out) → FlipcashButton(style = Destructive), in a tray
├── It reads as one more card in a stack → FlipcashButton(style = Filled05)
├── It is a help or escape link under the buttons → FlipcashButton(style = TextLink)
├── It is a stroked pill on an image-coloured page → FlipcashButton(style = Outline)
├── It is a short action with a leading glyph → FlipcashButton(style = Icon(CentralIcon.x))
├── It is an inline pill in a list row → FlipcashButton(size = Pill)
├── It is a small standalone button → FlipcashButton(size = Compact)
├── It is a custom tap target that is not a button → Modifier.pressable
├── It is an icon in a top bar → an AppBarDefaults control, or AppBarDefaults.IconAction
├── It is a round icon over content → CircularIconButton
└── It is a chip → CodeChip (a label), FilterChip (selectable), SlidingChipRow (presets)

I need to tell the user something
├── A choice, confirmation or short form over the screen → a tray: Tray (one step) or TrayStack + rememberTrayFlow (steps), on a TraySheet route or InWindowTraySheet
├── An error, alert, info or success → BottomBarManager.showError / showAlert / showInfo / showSuccess (libs/messaging), drawn as a tray by BottomBarContainer
├── A pick that applies only once confirmed (Mute, Restrict) → a Tray of TrayOptionRows and one CTA, loading while the request runs
├── A banner at the top → TopBarManager (libs/messaging), drawn by TopBarContainer
└── A confirmation that needs no answer → LocalToastController (apps/flipcash/core), drawn by FloatingToastHost

I need a top bar
├── A tab home (Chat, Groups, Wallet, Money; Scan and You have none) → TabTopAppBar for the controls, TabLargeTitle as the list's first item
└── Any other screen → AppBarWithTitle (titleAlignment = CenterHorizontally for a centred title)

I need chrome floating over the bottom of the screen → Modifier.floatingSurface (not floatingGlass)

I need a list item
├── A settings, menu or picker row (icon, chevron, toggle, radio, destructive, disabled) → ListRow
├── A conversation (avatar, title and time, two-line preview) → ChatListRow (apps/flipcash/shared/chat-ui)
├── One card that reads as a single choice → ChoiceRow
├── A row with actions behind a swipe → SwipeActionRow, with a ListRow inside
└── A section title → ListSectionTitle over ListRows; SectionHeader over anything else
```

## Catalog

### Buttons and controls

| Component | File | Use when | Notes |
|---|---|---|---|
| `FlipcashButton`, `FlipcashButtonStyle`, `FlipcashButtonSize`, `FlipcashButtonDefaults` | `C/components/button/FlipcashButton.kt` | any titled button | Styles `Filled` (`action` / `textAction`), `Subtle` (`actionSecondary` / `textMain`), `Destructive` (`bannerError` / the dark scheme's `textMain`, white in both appearances; disabled `bannerError` 10%, iOS's tray destructive capsule), `Filled05` (`action` 5% / `textMain`), `TextLink` (no fill, `textMain` 60%, 48 dp box), `Icon(CentralIcon)` (18 dp glyph, hugs), `Outline` (no fill, a 1.5 dp stroke in the label's colour, `textSecondary`; its size's height is a minimum, so it grows with a large font scale; iOS's `PublicGroupOutlineButtonStyle`). M3 `Button` / `FilledTonalButton` / `TextButton` in a `CircleShape`, bounded M3 ripple, M3's 48 dp touch target. Sizes `Regular` 56 dp, `Compact` 40 dp, `Pill` 32 dp with a `textSmall` label and 14 dp sides (iOS's `JoinRequestCapsuleStyle`, for an action inline in a list row). Disabled: fill at 10% (`Filled`), label `textMain` 20% (`TextLink` 30%). One-line label, shrinks to 0.8× (`TextAutoSize.StepBased`) then ellipsizes. `isLoading` shows a `textSecondary` spinner and `isSuccess` a `textMain` Central check, both over the disabled look; **neither ever calls `onClick`, whatever `enabled` says** (the gate is in `FlipcashButtonCore`, pinned by `FlipcashButtonTest`). Hugs its label: pass `fillMaxWidth()` for a full-width button. `containerColor` / `contentColor` replace the style's fill (enabled and disabled) and enabled label: **only on a Bleed page**, with `BleedPalette.current` colours (`controlTint`, `secondaryStyle.color`); everywhere else the style's own colours stand |
| `CodeButton`, `ButtonState`, `CodeButtonSpacer` | `A/theme/CodeButton.kt` | nothing new: deprecated | A shim over `FlipcashButton`: `Filled`→`Filled`, `Filled05`→`Filled05`, `Subtle`→`TextLink`, `Filled10`/`Filled20`/`Filled50`/`BgBlur20`/`Bordered`→`Subtle`; `overrideContentPadding` → `Compact`; `shape`, `contentPadding`, `style` and `sizeKey` ignored; `textColor` still replaces the enabled label colour. `ButtonState.colors()` returns the mapped style's colours as M2 `ButtonColors`. `CodeButtonSpacer` is an empty disabled text link |
| `CircularIconButton` | `A/components/CircularIconButton.kt` | a round icon-only button | glass over a `hazeState` when one is passed |
| `SlideToConfirm`, `SlideToConfirmDefaults` | `A/components/SlideToConfirm.kt` | the irreversible money commit | iOS's `SwipeControl`, values in `SwipeMetrics`. A 64 dp capsule track at `action` 7.5% with a 4 dp inset; an 84 dp opaque tonal thumb (`fillSelected` over the track) with a Central `arrowRight` 26, no lens. **Commit rule** (`SlideToConfirmDefaults.shouldCommit`): a release past 70% of the thumb's travel, or past 50% when its fling (platform spline decay) would carry it 200 dp further; never from rest, never while the finger is still down, never on a system-cancelled drag. End is where the thumb stops, inside the track. One commit path for a release and TalkBack's double tap (`semantics { onClick }`), gated on `enabled`, `isLoading`, `isSuccess` and a commit already waiting; pinned by `SlideToConfirmTest`. After `onConfirm` the thumb parks at the end with a spinner (`isLoading`) then a check (`isSuccess`); if neither turns on within 200 ms it returns (SendBackSheet relies on this). Press lifts the thumb 1.3× on spring(0.75, 439); snap spring(1, 247); idle nudge 16 dp every 4 s; label `textMedium` centred in the free track beside the resting thumb, alpha 1 − progress, shrinks to 0.7×, a 2.75 s shimmer while idle; disabled 0.4. Optional `isFailure` (a red track, a cross, a shake, Reject; the control owns the 600 ms beat, so a caller may clear it at once) and `onProgress` (0 at rest to 1 at the end, every frame). Haptics: VirtualKey on touch-down, GestureEnd on a release that doesn't commit, GestureThresholdActivate on commit. Reduced motion (`rememberAnimationScale` is 0): no lift (dims to 0.8), no nudge, shimmer or shake, and the thumb crossfades instead of travelling. TalkBack hears the label in every state (`contentDescription`). The commit rule needs Android dev sign-off before 12 merges |
| `CodeToggleSwitch` | `C/theme/CodeSwitch.kt` | an on/off setting outside a row | an M3 `Switch`; in a row use `ListRowDefaults.Toggle` |
| `CodeCheckbox` | `C/theme/CodeCheckbox.kt` | a tick box | the filled primary's pair: an `action` box with a `textAction` tick (white with a black tick in dark, the reverse in light); unchecked `textMain` 50% |
| `CodeRadioButton` | `C/theme/CodeRadioButton.kt` | one choice among several | slot colours in both appearances; in a pickable row use `SelectionMark` |
| `CodeSegmentedControl`, `SegmentedControl` | `C/theme/CodeSegmentedControl.kt`, `C/components/SegmentedControl.kt` | switching between a few views | the selected segment on `fillControl`, the track on `backgroundRow` (the dark `White10` / `White05` it replaced) |
| `CodeChip` | `C/components/Chip.kt` | a label in a capsule, no selection | |
| `FilterChip` | `C/components/FilterChip.kt` | choosing one filter among a few | selection exposed as `Role.RadioButton`; selected fill `chipSelectedFill` (`ComponentColors`) |
| `SlidingChipRow` | `C/components/SlidingChipRow.kt` | a row of presets with one sliding highlight | has a reduced-motion path; chips on `fillControl`, the sliding highlight `action` with `textAction` ink (white in dark, black in light) |
| `SubmenuDropdownMenu` | `A/components/SubmenuDropdownMenu.kt` | an overflow menu with a nested submenu | the submenu morphs out of the menu |
| `Picker` | `A/components/picker/Picker.kt` | a wheel of values | |
| `FullWidthScrollableTabRow` | `C/components/FullWidthScrollableTabRow.kt` | tabs that fill the width and scroll | |

### Inputs and keypad

| Component | File | Use when | Notes |
|---|---|---|---|
| `TextInput` | `A/components/TextInput.kt` | a text field | takes a `TextFieldState` |
| `SearchInput` | `A/components/SearchInput.kt` | a search field | |
| `CodeKeyPad` | `A/theme/CodeKeyPad.kt` | amount entry only | money path: see off-limits in `implementation.md` |
| `CodeSeedView`, `SelectionContainer` | `C/theme/CodeSeedView.kt`, `A/components/SelectionContainer.kt` | the access key words | |

### Rows and lists

| Component | File | Use when | Notes |
|---|---|---|---|
| `ListRow`, `ListRowTone` | `C/components/ListRow.kt` | a settings, menu or picker row | iOS `ListRow`. A 30 dp leading slot, a 16sp Medium title, an optional subtitle (one line unless `subtitleMaxLines`), a trailing `RowScope` (8 dp apart) centred in the row so a switch never grows it; min 60 dp, 20 margin and vertical padding, 12 gap. A bounded ripple across the full row. A hairline `rowSeparator` divider from the text start (62, or 20 with no leading slot) to 20 from the trailing edge; `showDivider = false` on a section's last row. `Destructive` draws title and icon in `textError`; `enabled = false` dims to 0.38 and swallows the tap. A button by default; `selected` makes it a radio target, `toggled` a switch target |
| `ListRowMetrics` | `C/components/ListRow.kt` | lining anything up with a group of rows | fixed dp, the shared tokens' `metrics.listRow`: margin 20, minHeight 60, verticalPadding 20, leadingSlot 30, gap 12, subtitleGap 2, dividerTrailingInset 20, icon 20 at 0.5, flag 28 with a 1 dp ring, chevron 16 at 0.6, sectionTop 24, sectionBottom 0, section opacity 0.5 |
| `ListRowIcon` | `C/components/ListRow.kt` | a row's leading glyph | a `CentralIcon` or a `Painter` at 20 dp in the title colour, half strength unless destructive |
| `ListRowDefaults` | `C/components/ListRow.kt` | a row's trailing chevron or switch, its title style | `Chevron()` is Central `chevronRightMedium` 16 dp in `textSecondary` at 60% (also for a chevron outside a row); `Toggle()` is a display-only M3 `Switch` for a `toggled` row |
| `Modifier.rowDivider` | `C/components/RowDivider.kt` | a row-like layout that is not a `ListRow` or `ChatListRow` but sits among them | the hairline divider both rows draw: `rowSeparator`, from a start (read in the draw phase, so it can animate) to an end inset, mirrored in RTL |
| `ListSectionTitle` | `C/components/ListRow.kt` | the title over a group of `ListRow`s | `textSmall` in `textMain` at 50%, 20 margin, 24 above and 0 below, `heading()` semantics. Not uppercased |
| `SettingsSwitchRow` | `A/components/SettingsSwitchRow.kt` | the user-flags editor only | Labs and Settings use `ListRow(toggled = …)` |
| `ChoiceRow` | `A/components/ChoiceRow.kt` | one rounded card that reads as a single choice | not `ListRow`, which draws a divider and no card |
| `SwipeActionRow` | `C/components/SwipeActionRow.kt` | actions revealed behind a row on swipe | one open row per group |
| `SectionHeader` | `C/components/text/SectionHeader.kt` | a section title over a list the caller pads itself | over `ListRow`s, use `ListSectionTitle` |
| `BulletRow` | `C/components/BulletRow.kt` | an icon and one line in a list of short statements | |
| `VerticalDivider` | `C/components/VerticalDivider.kt` | a vertical rule | |

### Bars, sheets and surfaces

| Component | File | Use when | Notes |
|---|---|---|---|
| `CodeScaffold`, `ScaffoldBarPlacement` | `C/theme/CodeScaffold.kt` | every screen's top bar, bottom bar and content | `Inset` lays content between the bars; `Overlay` draws the bars over it and hands their heights in as padding |
| `AppBarWithTitle`, `AppBarDefaults` | `A/components/TitleBar.kt` | a screen's top bar | M3 `TopAppBar` (`CenterAlignedTopAppBar` for a centred title): 64 dp, transparent, `titleLarge` at SemiBold (`AppBarDefaults.TitleStyle`, the collapsed large title's weight) in `textMain`, inset below the status bar (none in a sheet). `AppBarDefaults` holds the controls, each an M3 `IconButton` (`IconAction`, 48 dp target): `UpNavigation` (Material Symbols `arrow_back`), `Close`, `Add`, `Share`, `Leave`, `Settings`, `Overflow` (Material Symbols `more_vert`), `Reset`, `Title`. `Close(glyph = CentralIcon.crossMedium)` draws a Central ✕ where iOS moved to one (Currency Info); `AppBarWithTitle(glassNavigation = true)` puts the back or close on `CircularIconButton` glass over its `hazeState`, for a bar over a cover photo; `Share` draws Central `shareOs`. A non-empty leading or trailing slot takes 8 dp inside M3's 4 dp slot padding, so a 48 dp control's 40 dp circle sits on the 16 dp keyline at either end (an empty slot takes none, so a title-only bar keeps its title on 16 dp); a control that draws to its own edges (a bare `CircularIconButton`, a text capsule) wears `AppBarDefaults.ControlFrame` to lay out as an `IconButton` does. `ControlInset` (16 dp, where the circles sit) lines content up with the bar's controls; `leadingControlTouchOutset()` grows a leading control's target up to a start-aligned title |
| `AppBarDefaults.IconAction` | `A/components/TitleBar.kt` | any other icon in a top bar's slots | M3 `IconButton` in `textMain`; pass the `Icon` as content |
| `TabTopAppBar`, `TabLargeTitle` | `C/components/TabTitle.kt` | a tab home's controls and title (Chat, Groups, Wallet, Money) | The bar is transparent and holds only the pinned controls in a 64 dp row, 8 dp under the status bar (`TabTitleDefaults.TopSpace`), with 12 dp end padding so a 40 dp control circle sits on the 16 dp keyline as iOS's trailing bar button does. The title is SemiBold `displaySmall` (36 sp) on the 16 dp keyline, placed as the list's first item and resting in the bar's row beside the controls, so it scrolls away with the list and is back at the top; nothing replaces it in the bar. `fillParentMaxSizeBelowTabTitle()` sizes a full-height item under it |
| `BottomBarContainer`, `BottomBarView` | `A/components/bars/BottomBarContainer.kt`, the mapping in `BottomBarTrayMapping.kt` | drawing `BottomBarManager` messages | the app hosts it once (`NavMessagingEntryDecorator`); screens call `BottomBarManager`, whose API is iOS's `DialogItem` seam. Each message is a one-step `TrayStack` on an `InWindowTraySheet` (iOS's `DialogTray`). Tone: `ERROR` and `DESTRUCTIVE` → `TrayStyle.Error` with `TrayIcon.Destructive`, `SUCCESS` → `Success` with `TrayIcon.Success`, `INFO`, `DEFAULT` and `WARNING` → `Standard`, no mark. Buttons (at most two): `Filled` → primary, or the destructive capsule in a `DESTRUCTIVE` message beside another button (an `ERROR`'s recovery action stays the primary); `Filled50`, `Outlined`, `Text` and Cancel → secondary; a lone button → primary; two in one place → the first listed leads. Past two, a dismissible tray drops Cancel (its X closes), an undismissable one keeps Cancel and drops the later action, and the container traces what it left out. A custom-body action (`BottomBarAction.content`, the Add Money picker's cards) is a `TrayOptionRow`, not a button. The checkbox is an M3 `Checkbox` row in the page. `additionalInfo` goes to the trace log only. `isDismissible = false` hides the X and holds back, drag and the scrim; `showScrim = false` leaves the screen behind live. The message leaves the manager on the tap; the action runs once, then `onClose` (or `onTimeout` for `timeoutSeconds`, stretched to the user's accessibility timeout as the toasts are) once the tray is down; a message the manager drops goes down with no callback |
| `TopBarContainer` | `A/components/bars/TopBarContainer.kt` | drawing `TopBarManager` messages | hosted once |
| `Modal` | `C/components/Modal.kt` | legacy: only the received-funds confirmation card (`ReceivedFundsConfirmation`) still draws on it | never build a new alert on it; a message goes through `BottomBarManager`, a sheet through `Tray` |
| `Tray` | `C/components/tray/Tray.kt` | a one-step tray: icon, title, message, optional content, up to two actions | iOS's `Tray`. A single-step `TrayStack`. Draw it on a `TraySheet` route or in `InWindowTraySheet`; it draws its own card, so never wrap it in another surface |
| `TrayStack` | `C/components/tray/Tray.kt` | a tray with steps | `TrayStack(flow, onClose, actions = { step -> … }, icon = { … }, headerTitle = { … }, style) { step -> page }`. The header (icon or one-line `textLarge` title, 20 sp SemiBold, and the ✕) cross-fades per step; the page fades and scales from 0.96 (`TrayMotion`, no blur); the ✕ reads Back while `flow.canGoBack`, and system back goes back a step first (`BackHandler`). `onClose = null` hides the ✕ (an undismissable tray). The card is `backgroundSecondary` and edge to edge: M3's 28 dp on its top corners (`TrayMetrics.CornerRadius`), square at the screen's bottom edge, its surface running down behind the navigation bar with its contents padded above it. It grows and shrinks on `TrayMotion.Resize` with its actions held still: it reports its taller height at once and its shorter one only after the spring settles, so the sheet's detent changes at discrete moments, never per frame (#1929). The page scrolls when the card meets the top. `TrayStyle.Error` washes the card red from the top (darkened in dark appearance only) |
| `TrayPage` | `C/components/tray/TrayPage.kt` | a step's body | title (`headlineSmall` at SemiBold, 24 sp, heading semantics), message (`bodyMedium`, `textMain` 60%), then `content`; `title = null` when the header carries it |
| `TrayActionBar`, `TrayAction` | `C/components/tray/TrayAction.kt` | a tray's buttons | `TrayAction(title, role = Primary / Secondary / Destructive, enabled, isLoading, isSuccess)`; at most two. Side by side in equal halves when the widest label fits its half, else stacked full width with the primary on top. Each is a `FlipcashButton` (`Filled`, `Subtle`, `Destructive`) whose label cross-fades when its title changes. `TrayStack` places it; use it alone only in a custom card |
| `TrayCloseButton` | `C/components/tray/TrayCloseButton.kt` | the ✕ in a tray's header | 36 dp `backgroundRow` circle, a drawn 12 dp ✕ at 2.5 stroke, a 48 dp touch target (iOS 44) |
| `TrayIcon` | `C/components/tray/TrayIcon.kt` | the 64 dp mark above a tray's title | `Central(icon)` draws the icon's 1.5 px `light` glyph when it has one; `Image(painter, tinted)`; `TrayIcon.Destructive` (exclamation circle), `TrayIcon.Success` (circle check). Tinted `textSecondary`, `textError` on `TrayStyle.Error` |
| `TrayOptionRow` | `C/components/tray/TrayOptionRow.kt` | one choice in a tray's list | 56 dp, 16 dp corners, `backgroundRow`, `fillSelected` and a check when selected; a segment-tick haptic on press; `enabled = false` while the tray's request runs. Stack with `TrayMetrics.RowGap`. The `content` overload draws a custom body (a title over a subtitle and a trailing mark) on the same fill, padded `TrayMetrics.RowContentInset` (Android only) top and bottom, for a choice that acts at once |
| `TrayFlow`, `rememberTrayFlow` | `C/components/tray/TrayFlow.kt` | a tray's step path | `push`, `back`, `close(dismiss)`, `current`, `canGoBack`, `direction`. `rememberTrayFlow` keeps the step across recreation and process death, so a step must be an enum or `Parcelable` (or pass a `stepSaver`) |
| `TrayMetrics`, `TrayMotion`, `TrayStyle` | `C/components/tray/` | a tray value | every tray spacing, size and radius (matched to the shared tokens by `TrayTokenConformanceTest`); the resize, content and label springs; `Standard`, `Success`, `Error` |
| `InWindowTraySheet`, `TraySheetDefaults` | `ui/navigation/src/androidMain/.../scenes/` | a tray shown from a screen rather than a route | the in-window sheet with no surface, the card edge to edge on the screen's bottom edge up to `MaxWidth` (640 dp), lifted by the keyboard as an offset, and drawn only once the sheet has a position. A tap on the scrim, or beside the card on a wide screen, dismisses. Pass `onClose = { state.dismiss() }`: every close (✕, scrim, back, drag, TalkBack's dismiss) slides the sheet down and `onDismissRequest` runs once when it settles. Nothing beneath takes touches, focus or TalkBack while it is up. `showScrim = false` draws no scrim and leaves the screen beside the card live to touches and TalkBack |
| `TraySheet` | `ui/navigation/.../Types.kt` | a route that is a tray | mark the `Sheet` key `TraySheet` too; the scene draws it as `InWindowTraySheet` does (wrap-content only) |
| `Modifier.floatingGlass` | `C/components/glass/FloatingGlass.kt` | a control floating over content that scrolls behind it | frosted Haze glass. Used today by the navigation bar's toast; the search fields in region selection and featured groups; the Give as Cash button in currency send; Send Again on notification status; the change-cover label in profile edit; the quick-reaction strip; and the media viewer's buttons. These are the current style, not misuse. The redesign replaces glass with tonal surfaces (redesign plan §0 and §4), the rest as their PRs reach them; the navigation bar and its search button moved to `floatingSurface` in 07 |
| `FloatingGlassBacking` | `C/components/glass/FloatingGlass.kt` | a pinned button over a scrolling list, opaque when enabled and translucent when disabled (Favorite Groups' Save) | a capsule of `floatingGlass` behind the button, so its pressed corners aren't clipped. A button that is translucent while enabled takes `Modifier.floatingGlass` itself |
| `Modifier.floatingSurface` | `C/components/glass/FloatingSurface.kt` | chrome floating over the bottom of the screen (the navigation bar, its search button, the search pill and select mode's actions) | opaque `backgroundSecondary` clipped to a shape (a capsule by default) with a 1 dp `rowSeparator` rim, no blur: the redesign's tonal replacement for `floatingGlass`. The rim keeps the edge on a light screen |
| `TopScrollEdge`, `BottomScrollEdge` | `C/components/TopScrollEdge.kt`, `C/components/BottomScrollEdge.kt` | content scrolling under a top bar or the navigation bar | blur through Haze |
| `BlurredContent` | `C/components/BlurredContent.kt` | blurring content behind something lifted over it | |
| `PullToReveal` | `C/components/PullToReveal.kt` | a slot shown only by a pull-down | |
| `FlippableCard` | `C/components/Flippable.kt` | a card with a front and back | |

### Feedback

| Component | File | Use when | Notes |
|---|---|---|---|
| `FloatingToast`, `FloatingToastHost` | `A/components/toast/` | a confirmation that needs no answer | rises out of the navigation bar; one at a time |
| `CodeCircularProgressIndicator` | `C/theme/CodeCircularProgressIndicator.kt` | a spinner | kept over M3 `LoadingIndicator`, which is experimental |
| `CapsuleProgressBar` | `C/components/CapsuleProgressBar.kt` | a slim progress bar | |
| `Badge` | `C/components/Badge.kt` | an unread count | reads "99+" past 99 |
| `NotificationDot`, `WithNotificationDot` | `C/components/NotificationDot.kt` | marking an icon as needing attention | |
| `BetaIndicator` | `C/components/BetaIndicator.kt` | a beta label | |
| `Pill` | `C/components/Pill.kt` | a short label in a capsule | defaults to `pillGround` / `onPillGround` (black 50% and white in dark, the `#787880` 16% fill and black in light); over a photo or the bill pass `mediaOverlay` |
| `EmptyState` | `C/components/EmptyState.kt` | a list with nothing to list | centered title and caption |
| `ConnectionStatus` | `C/components/ConnectionStatusComponent.kt` | showing connection state | |
| `ContentRestrictedView` | `A/components/restrictions/RestrictionBlockingView.kt` | a screen blocked by a `RestrictionType` | |

### Icons

| Component | File | Use when | Notes |
|---|---|---|---|
| `FlipcashIcon`, `FlipcashIconDefaults` | `C/components/FlipcashIcon.kt` | any glyph from the Central set | `FlipcashIcon(icon, contentDescription = null, modifier, size = 24.dp, tint = LocalContentColor)` (M3 content colour). Decorative unless given a `contentDescription`; an icon-only control keeps its own label. Sizes are the tokens' 16, 18, 20, 22, 24 and 28 (`FlipcashIconDefaults.Sizes`); a glyph inline with small text keeps its iOS size (the encryption marker draws 12) |
| `CentralIcon` | `ui/resources/src/commonMain/.../util/resources/icons/CentralIcon.kt` | naming a Central glyph | one entry per iOS `Icon` case, same name (`CentralIcon.shareOs`); `rawValue` is the iOS asset path, `res` the `ic_central_<snake_case>` vector (`Res.drawable` in common code, `R.drawable` in Android modules). Generated with the vectors by `scripts/central-icons/convert.sh` from the iOS SVGs; edit the script, not the files. Only the glyphs that point along the reading direction are `autoMirrored`: the `MIRRORED` set in `CentralIcons.java` (horizontal arrows and chevrons, share arrows, `send`, `paperPlaneTopRight`). `light` is the 1.5 px glyph (`ic_central_light_<snake_case>`) for the tray set only (`LIGHT` in `CentralIcons.java`: bell slashes, circle check, circle info, exclamation circle, lock), drawn at 64 dp by `TrayIcon`. Glyphs in system chrome are Material Symbols Rounded XML; add no new `Icons.*` |

### Text and amounts

| Component | File | Use when | Notes |
|---|---|---|---|
| `AmountArea`, `AmountText`, `AmountTextAnimated` | `C/components/text/` | showing an amount | money: format through the callers' existing paths, never in the component. `AmountArea(captionAlpha = { … })` dims the caption at draw time (amount entry under a travelling swipe) |
| `AnimatedNumberText` | `C/components/text/AnimatedNumberText.kt` | a number whose digits roll on change | |
| `ExpandableText` | `C/components/text/ExpandableText.kt` | long text with a "more" | |
| Markup | `A/components/text/markup/` | text with links and styled spans | |

### Chat and people

| Component | File | Use when | Notes |
|---|---|---|---|
| `ChatInput`, `ChatInputDefaults` | `A/components/chat/ChatInput.kt`, `C/components/chat/ChatInputDefaults.kt` | the composer | in the chat, a tonal surface: it passes `ChatInputDefaults.TonalContainer`, `rim = null` and `ChatStyle.body` as its `textStyle`. The defaults (`ContainerColor` fill, `RimBrush` rim) stay for the share picker and the invite sheet, and `glassMaterial()` for the glass surfaces over the transcript (pin bar, join requests, mention list) |
| `TypingIndicator`, `TypingDots` | `C/components/chat/TypingIndicator.kt` | someone is typing | |
| `DateBubble`, `UnreadSeparator` | `C/components/chat/DateBubble.kt`, `A/components/chat/UnreadSeparator.kt` | breaks in a transcript | |
| `MessageNodeDefaults` | `C/components/chat/MessageNodeDefaults.kt` | bubble shapes | |
| `UserAvatar`, `HostableAvatar`, `AnonymousAvatar` | `A/components/chat/` | a person's avatar | |
| `SenderNameDisplay`, `MemberNameDisplay`, `SocialUserDisplay` | `A/components/user/social/SocialUserTitle.kt` | a name with its social badge | |

### ui/core: modifiers and motion helpers

| Piece | File | Use when |
|---|---|---|
| `Modifier.noRippleClickable`, `unboundedClickable`, `longClickable` | `ui/core/.../Modifier.kt` | a tap with no ripple, an unbounded ripple, a long press |
| `Modifier.expandedTouchTarget` | `ui/core/.../ExpandedTouchTarget.kt` | a hit area larger than what is drawn |
| `Modifier.fadingEdge`, `verticalScrollStateGradient` | `ui/core/.../Modifier.kt` | fading content at a scroll edge |
| `rememberAnimationScale`, `scaled` | `ui/core/src/androidMain/.../AnimationScale.kt` | reading the animator duration scale (0 = reduce motion) |
| `Modifier.addIf` | `ui/core/.../Modifier.kt` | a modifier applied on a condition |
| `Modifier.pressable` | `ui/core/.../Modifier.kt` | a custom tap target that is not a `FlipcashButton`: the theme's bounded ripple clipped to a shape, a role, and half opacity while disabled (iOS `.pressable` without the scale) |
| `Modifier.bottomEdgePadding`, `bottomEdgePaddingUnderTextLink`, `WindowInsets.bottomEdge` | `ui/core/.../BottomEdgePadding.kt` | the view that meets the bottom of a screen whose last thing is an action, in place of `navigationBarsPadding()` plus a bottom padding | pads by `WindowInsets.bottomEdge` (`tappableElement` ∪ `ime`, bottom only) and then 20 dp (`ButtonMetrics.BottomEdgeInset`), or 32 dp under a text link (`BottomEdgeInsetUnderTextLink`). Gesture navigation: 32 dp from the glass (`BottomEdgeInsetGesture`, Android only: the handle sits about 10 dp from the edge; iOS stays at 20). 3-button: 20 dp above the bar. Keyboard: 20 dp above it, lifted once; drop any `imePadding()` under it and any navigation-bar padding above it (an ancestor's `navigationBarsPadding()` consumes the gesture handle's inset and adds it back). Not for sheets (trays inset themselves in 10), the tab bar, the chat composer, scrolling lists or a screen that ends in text (the intro's legal line, notification status's footer). Stacked actions sit `ButtonMetrics.Gap` apart |

### ui/theme: tokens

| Piece | File | Notes |
|---|---|---|
| `CodeTheme.colors` (`ColorScheme`) | `ui/theme/.../Theme.kt`, values in `Color.kt` | the iOS role names. The Flipcash schemes, `FlipcashDarkColors` and `FlipcashLightColors`, are in `apps/flipcash/shared/theme/.../FlipcashDesignSystem.kt`; the app follows the system's appearance (PR 16), and a debug build can pin one in Labs (Appearance) |
| `CodeTheme.typography` (`CodeTypography`) | `ui/theme/.../Type.kt` | content text: iOS `AppFonts` roles at the same sizes (display, screen title, `textXL`…`textSmall`, `textMessage`, `textBody`, `textHeading`, caption, `accessKey`, keyboard, plus Android's link roles) in the bundled variable Roboto at 400, 500 or 600; the display roles set `tnum` |
| `MaterialTheme.typography` (M3) | `ui/theme/.../Type.kt` (`material3Typography`), set by the bridge in `Theme.kt` | chrome only: M3 components (app bars, sheets, menus, snackbars, M3 buttons, dialogs) take the M3 type scale in the same Roboto |
| `CodeTheme.dimens` (`grid.x1`…, `inset`) | `ui/theme/.../Dimens.kt` | spacing |
| `SwipeMetrics`, `DurationBounce` | `ui/theme/.../SwipeMetrics.kt` | the swipe's fixed dp, opacities, commit thresholds, springs (iOS duration and bounce, mapped to `dampingRatio = 1 − bounce`, `stiffness = (2π/duration)²`) and timings; held to the tokens by `SwipeTokenConformanceTest` |
| `ButtonMetrics` | `ui/theme/.../Dimens.kt` | the buttons' fixed dp: `Height` 56, `CompactHeight` 40, `TextLinkHeight` 48, `PillHeight` 32 and `PillInset` 14 (Android only, not shared tokens), `Gap` 12, `HorizontalInset` 20, `BottomEdgeInset` 20 (= `HorizontalInset`, iOS's `Metrics.buttonPadding`), `BottomEdgeInsetGesture` 32 (Android only, not a shared token), `BottomEdgeInsetUnderTextLink` 32 (iOS's `Metrics.buttonPaddingUnderTextLink`), `MinimumScaleFactor` 0.8; held to the tokens' `metrics.button` and `metrics.bottomEdge` by `ButtonTokenConformanceTest` |
| `CodeTheme.shapes` and `tiny`, `extraSmall`, `extraLarge`, `xxl` | `ui/theme/.../Shape.kt` | corner radii |
| `ProvideColorScheme` | `ui/theme/.../Theme.kt` | swapping the scheme for a subtree, M3 included; `ProvideColorScheme(FlipcashDarkColors)` keeps a surface dark in both appearances; a module that can't see `FlipcashDarkColors` passes `LocalDarkColorScheme.current` |
| `StayDarkSystemBars`, `SystemBarIcons`, `LocalSystemBarIcons` | `ui/theme/.../SystemBarIcons.kt` | the status and navigation bars' icons per screen (PR 16): `StayDarkSystemBars()` beside a full-screen `ProvideColorScheme(FlipcashDarkColors)`, `SystemBarIcons(light…)` for a screen whose backdrop under a bar is not the app's (null leaves a bar to what is beneath). The newest request wins; the app's root applies them. `SystemBarIconsTest` |
| `Modifier.dropShadow` | `ui/theme/.../DropShadow.kt` | a shadow |
| `ComponentColors` (`onAccent`, `chipSelectedFill`, `composerTint`, `glassLift`, `glassRim`, `pillOutline`, `pillGround`, `shimmerBase`, `mediaOverlay`, the `mockSwitch*` and `switch*` values, …) | `ui/theme/.../ComponentColors.kt` | colours one component draws that no slot carries, each keyed by `isDark` and named as iOS's private `Color(light:dark:)` extension (PR 15a). A value two components share belongs in a slot instead |

### ui/theme: the Bleed page colour

A page coloured from an image (a cover), as iOS's `Theme/Bleed`. The engine is in
`ui/theme/src/commonMain/.../theme/bleed/`. The public group profile is the one page that uses it
(PR 14); its pieces are listed under "Outside the ui modules".

| Piece | File | Notes |
|---|---|---|
| `ProvideBleedPalette(key, image, settings, cache, readNow) { }` | `bleed/ProvideBleedPalette.kt` | wraps a page: extracts `image`'s bottom-edge colour off the main thread, caches it under `key` (a blob id, changed whenever the pixels do) and provides the palette. Until the colour resolves, the last colour it resolved (or the placeholder), then a 0.25 s ease-out fade that keeps its length with animations off; a switch to an already-cached key and an appearance change apply at once, as on iOS. `readNow = true` reads an uncached image on the main thread so its colour paints on the first frame (`BleedColorCache.seed`): only for a tiny image such as a decoded BlurHash (32×32), never a loaded photo |
| `BleedPalette.current` | `bleed/BleedPalette.kt` | inside the provider, the page's colours: `background`, `primaryText`, `secondaryStyle`, `tertiaryStyle`, `bodyStyle`, `controlSecondaryStyle` (text on a `controlTint` card or pill), `hairline`, `controlTint`, `controlLabel`, plus flat `secondaryText`/`bodyText`. Outside one, the scheme's own page (`placeholder`). `LocalBleedPalette` is null outside a provider; read `BleedPalette.current` instead |
| `BleedTextStyle`, `Modifier.bleedBlend(style)` | `bleed/BleedTextStyle.kt` | a text colour and whether it is vibrant: draw with its `blendMode` (`BlendMode.Plus`, iOS's plus-lighter). `bleedBlend` puts what it modifies in a layer composited with that blend when the style is vibrant, and does nothing otherwise; apply it to the text (or the outline pill) alone, never to a box with a fill. Vibrant runs only on the dark page, and only drawn straight onto it: inside an offscreen layer use the palette's flat colours |
| `BleedSettings` | `bleed/BleedSettings.kt` | the palette's inputs for the dark and light page; `Default` is the shared tokens' `bleed.settings` (held by `BleedTokenConformanceTest`) |
| `BleedColorCache` | `bleed/BleedColorCache.kt` | colours by blob id for the process, and memoized palettes; `Shared` is the default |
| `EasedStops.fade(color, start, end, count)` | `bleed/EasedStops.kt` | smootherstep stops for `Brush.verticalGradient`, the melt from a cover into its page (iOS `BleedFade` uses 14) |
| `BleedFade(color)` | `bleed/BleedFade.kt` | the melt itself, iOS's `BleedFade`: a box filled clear at the top to `color` at the bottom over 14 eased stops. Size it with the modifier and lay it over the bottom of the cover |

## Outside the ui modules

Pieces the agents will meet that live elsewhere:

- `apps/flipcash/core-ui/.../NavigationBar.kt` and `apps/flipcash/app/.../internal/ui/AppNavigationBar.kt`: the floating tab bar, 58 dp, on `floatingSurface`, with Central glyphs (28 dp, filled when selected; `NavBarButton.icon`) and `labelMedium` labels; unselected items draw at 50%. The round search button beside it and `SearchMorph`'s pill share the surface and a Central `magnifyingGlass`.
- `apps/flipcash/features/chat-list/.../ChatSelectionBar.kt`: select mode's bars. `ChatSelectionTopBar` swaps the title bar for Close and the count; `ChatSelectionBottomBar` puts read, mute and archive on a `floatingSurface` capsule with the tab bar's inset and 58 dp, where the hidden tab bar was.
- `ui/navigation/.../scenes/InWindowBottomSheet.kt`, `ModalBottomSheetSceneStrategy.kt`, `TraySheet.kt`: the in-window sheet seam that trays sit on.
- `apps/flipcash/features/lab/.../internal/TrayShowcase.kt`: a debug-only tray of every kind, opened from Labs, to feel the resize and steps on a device.
- `libs/messaging/.../BottomBarManager.kt`, `TopBarManager.kt`: the dialog and banner seams.
- `apps/flipcash/shared/chat-ui/.../ChatAnimations.kt`: the chat springs, each cross-referenced to its iOS spring.
- `apps/flipcash/shared/chat-ui/.../ChatListRow.kt` and `ChatRowContent.kt`: the conversation row (iOS RecipientRow v2). `ChatListRowMetrics` (avatar 52, gap 12, insets 20/14, subtitle gap 3) is the column every conversation row and the Archived row share. `ChatRowTrailing` is the time (14sp Regular, `unreadIndicator` while unread) and an `UnreadDot` (9 dp), never a count: the Chats tab's badge carries it. `SubtitleText` is 14sp Regular at 0.16 tracking, two lines, cross-fading on change through `ChatAnimations.rowSubtitleFade` (200 ms easeInOut). `formatLastActivity` is the time today, Yesterday, a short weekday within the week, then a short month and day with no year.
- `apps/flipcash/shared/chat-ui/.../ChatStyle.kt`: the transcript's values, iOS chat v2's `ChatStyle`: bubble radius, padding and `body` type (17/400/22), sender fills and ink, row gaps and inset, the group gutter and avatar, the money card, reaction pills and mentions. Its colours read `CodeTheme.colors.chat` (`ChatColors`, dark defaults in `ui/theme` Color.kt, light in `lightChatColors`; `wash`, `recess`, `stripSurface`, `attachTint`, `alertTint`, `alertRing` and `glassTint` are the bases of the chat's translucent and opaque surfaces). Every transcript surface reads its values here rather than a literal; `ChatStyleTokenConformanceTest` holds it to the tokens' `chat` block. For a colour that is an alpha in dark, `ChatStyle.ink`, `wash` and `recess` take the dark and the light alpha, `hairline(dark)` is `rowSeparator` in light, and `boostCount` is the paid count (`reactionBoost`, at 50% in dark). `ChatQuotePanel(lightName =)` takes the quoted name's colour darkened for a light ground (`ChatQuote.lightNameColor()`, androidMain) and draws the name and rule in it in light only.
- `apps/flipcash/shared/theme/.../FlipcashPreview.kt`: `FlipcashThemeWrapper` for previews.
- `apps/flipcash/shared/theme/.../AppearanceColors.kt`: colours a feature needs that no role carries exactly, each keeping the dark literal it replaced and taking a role in light (PR 15). `textMuted(darkAlpha)` (quiet text or a glyph: `textMain` at the alpha in dark, White50's by default, `textSecondary` in light), `hairline(darkAlpha)` (white at the alpha in dark, `rowSeparator` in light), `frostedCardTint` (the pinned version card) and `sliderThumb` (white in both). Use a role when one matches the dark value exactly (`White05`→`backgroundRow`, `White08`→`fillSubtle`, `White10`→`fillControl`, `White20`→`fillSelected`, a 10% border→`rowSeparator`); these are for the rest. `AppearanceColorsTest` holds both appearances.
- `apps/flipcash/core-ui/.../SelectionMark.kt`: a pickable row's mark (iOS `RadioButton`): a `textMain` ring, or a filled disc with a check, white with a near-black check in dark (`ic_checked`) and black with a white check in light (`ic_checked_light`). Use it rather than `Image(ic_checked / ic_unchecked)`, whose white disc and ring vanish on a light page. It is a picture only: the row owns the selection semantics. The account picker, the seed check and Featured Groups use it; messenger's pickers (share, group invite, group send) still draw the drawables.
- `apps/flipcash/features/messenger/.../screens/profile/PublicGroupProfile.kt`, `PublicGroupCards.kt`, `PublicGroupCopy.kt`, `PublicGroupLook.kt`: the public group profile on the Bleed page (iOS `PublicGroupProfileView`, PR 14). `PublicGroupProfile` takes a `PublicGroupProfileContent` and slots (`menu`, `accessory`, `actions`, `footer`, `pinned`); the cover runs under a transparent `AppBarWithTitle` that fills with the page colour (150 ms) once the cover has scrolled under it, and `SystemBarIcons` keeps the status icons light over the photo and the page colour's own past it and on the navigation bar. `PublicGroupLook` holds every number (cover 320, melt 214, avatar 72 with a 3 ring, boxes radius 24 / padding 16 / gap 12, side margin 20, pinned inset 32). `PublicGroupBleedSource` picks the colour's image: cover pixels, cover BlurHash, avatar pixels, avatar BlurHash. `PublicGroupRequirements` is one wide tile or two side by side with a Your Balance line; `PublicGroupPulseCard` is the facepile (5, then +N), "N chatting this week", the meta line and Hosted by. `PublicGroupCopy` words them; `PublicGroupRequirementTile.tiles` collapses join and chat into one "to join and chat" tile when the rules are equal. `PublicGroupOutlineButton` (Share, Edit) and `PublicGroupClosingButton` (Leave Chat on `controlTint`) are in `GroupProfileScreen.kt`. So is `ChattersTray`, everyone in the sample from the facepile: the Chatting grid in an `InWindowTraySheet` that scrolls past 440 dp; a pick hides the tray first and opens the person only once it has gone. `ProvidePageColorScheme` gives a popup opened from the bar the app's scheme while the bar's controls are held dark-scheme over the cover. `PublicGroupProfileTest` holds the taps, the status icons over and past the cover, the menu's scheme, and that order; `PublicGroupProfileScreenshotTest` renders the page dark, light, at font scale 2, scrolled, and with the tray.

## Planned by the redesign stack

Not in the code yet. Each PR moves its rows into the catalog above.

| PR | Component | Where | Replaces |
|---|---|---|---|
| 02 | Every iOS colour role as a `CodeTheme.colors` slot, in `FlipcashDarkColors` and `FlipcashLightColors`; the M3 `MaterialTheme` bridge | `FlipcashDesignSystem.kt`, `ui/theme` | the M2 `debugColors()` root; `action` is renamed `billPill` |
