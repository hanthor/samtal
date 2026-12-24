# Accessibility

Send targets WCAG 2.2 AA on its own screens: TalkBack labels and actions for every control, 48dp touch targets,
layouts that hold at 200% font size, and AA contrast in the light and dark themes.

## What the fixtures check

`app/src/androidTest/java/dev/send/matrix/AccessibilityUiTest.kt` (Compose v2 test rule) renders, with fake data:

- home (conversation list), conversation (bubbles, reaction pill, reply quote), the composer with a draft and the
  reply strip, and Settings at **200% font scale**. Key labels must be displayed, inside the screen and laid out
  without clipping or ellipsis (`TextLayoutResult.hasVisualOverflow`); icon buttons (Search, Account, Back, Video
  call, Voice call, More options, Attach file, Emoji, Gallery, Send, Cancel reply) must have ≥48×48dp touch
  bounds; every clickable node must carry text or a content description. Screenshots:
  `a11y-font200-home`, `a11y-font200-conversation`, `a11y-font200-composer`, `a11y-font200-settings`.
- the gesture-only actions as TalkBack custom actions: **Archive** on a conversation row (swipe) and **Reply** on a
  bubble (swipe), both invoked through `SemanticsActions.CustomActions`.
- the dark theme: `dark-home`, `dark-conversation`, `dark-details`, `dark-settings`.

Screenshots land in the `Send-UI-Screenshots` CI artifact as `send-<name>-device.png`.

## TalkBack conventions

- Icon-only controls use `IconButton`/`FilledIconButton` with a `contentDescription`; icons inside a labelled row or
  button use `contentDescription = null`.
- Rows (conversations, settings, people) are one clickable node that merges its texts and state icons, so TalkBack
  reads e.g. "Maya, Pinned, Now, See you at 7!, 2 unread". Selection mode exposes `selected`.
- Long-press menus have an `onLongClickLabel` ("Select message", "Select"); swipe gestures have custom actions
  ("Archive"/"Unarchive" on rows, "Reply" on bubbles); hold-to-record has "Record hands-free", which starts a
  recording already locked so the recorder panel and Send finish it.
- The reaction pill under a bubble reads "Reactions, ❤️".

## Touch targets

Everything interactive is at least 48dp. Deliberate exceptions: none on Send's own screens. Message bubbles shorter
than 48dp (one-line text) rely on Compose's automatic touch-target expansion; growing them would break the
Messages bubble rhythm.

## Contrast (WCAG 2.x ratios)

Measured with the WCAG relative-luminance formula against the colour actually drawn (alpha blended on its
background). Body text needs 4.5:1, large text and icons/component boundaries 3:1. Tokens refer to
`PlumLightColors`/`PlumDarkColors` in `Theme.kt`;
`ThemeContrastTest` fails the unit tests when a pair it covers drops below AA in either palette.

| Pair | Tokens | Light | Dark | Needs |
|---|---|---|---|---|
| Body text | `onSurface` on `surface` | 16.42 | 14.40 | 4.5 |
| Secondary text (snippets, times, summaries) | `onSurfaceVariant` on `surface` | 8.95 | 10.91 | 4.5 |
| Secondary text on headers | `onSurfaceVariant` on `surfaceContainer` | 8.08 | 9.68 | 4.5 |
| Header title | `onSurface` on `surfaceContainer` | 14.80 | 12.77 | 4.5 |
| Primary icons/accents | `primary` on `surface` | 8.32 | 10.93 | 3 |
| Own bubble text and links (links are bubble text, underlined) | `onPrimaryContainer` on `primaryContainer` | 7.24 | 7.24 | 4.5 |
| Incoming bubble text and links | `onSurface` on `surfaceContainer` | 14.80 | 12.77 | 4.5 |
| Reply quote snippet, own (85% on 8% tint) | `onPrimaryContainer` | 4.64 | 4.85 | 4.5 |
| Reply quote snippet, incoming (85% on 8% tint) | `onSurface` | 8.61 | 8.00 | 4.5 |
| File size in bubble (75%) | `onSurface` on `surfaceContainer` | 6.97 | 7.73 | 4.5 |
| Reply/edit strip title | `primary` on `surfaceContainer` | 7.50 | 9.69 | 4.5 |
| Unread badge | `onPrimary` on `primary` | 8.72 | 7.75 | 4.5 |
| Error text | `error` on `surface` | 6.16 | 10.93 | 4.5 |
| Recording button glyph | `onError` on `error` | 6.46 | 7.72 | 3 |
| Composer icons | `onSurfaceVariant` on `surfaceContainer` | 8.08 | 9.68 | 3 |
| Chosen composer panel tab | `onSecondary` on `secondary` | 6.45 | 7.67 | 4.5 |
| Voice button glyph | `onTertiaryContainer` on `tertiaryContainer` | 7.18 | 7.18 | 3 |
| Search match | bubble text on yellow (`FDE68A` / `6B5300`) | 13.71 | 5.69 | 4.5 |
| Chat themes (7, each light and dark) | every pair above | ≥ AA, checked by `ThemeContrastTest` | same | as above |
| Reaction pill | `onSurface` on `surfaceContainerLow` | 15.59 | 13.36 | 4.5 |
| Outline (field/boundary) | `outline` on `surface` | 4.29 | 5.88 | 3 |
| Disabled text (38%) | `onSurface` on `surface` | 2.35 | 3.04 | exempt |
| Avatar initial (white on fill, all 8 fills) | white on `AvatarColors` | 4.65–5.42 | same | 4.5 |

Changed in phase 8 (ratios of the palette of that time):

| Pair | Before | After |
|---|---|---|
| Avatar initial, white on fill | 1.55–3.69 (`#4285F4 #5BB974 #FCC934 #EE675C #AF5CF7 #4ECDE6 #FA903E #FF63B8`) | 4.65–5.42 (`#1967D2 #188038 #B06000 #D93025 #9334E6 #007B83 #B55400 #D01884`) |
| Reply quote snippet, own bubble, dark | 4.48 (80%) | 4.83 (85%) |
| Error text | 6.23 / 10.88 (M3 baseline `#B3261E` / `#F2B8B5`) | 6.16 / 10.94 (tonal-blue `#BA1A1A` / `#FFB4AB`) |

Tokens Messages doesn't show (secondary, tertiary, outline, error, background, inverse, surface dim/bright) used to
fall back to M3's purple baseline; they come from the same tonal scheme as the rest (plum since the app became Samtal) in both themes.

Fixed white-on-scrim colours remain on purpose where the backdrop is always dark: the media viewer, video badges
over thumbnails and the call screen's answer/decline buttons (white on `#1E8E3E` 4.21, on `#D93025` 4.77; icons, 3:1).

## Only verifiable on a device with TalkBack

Reading order and focus traversal, how TalkBack announces custom actions and the hold-to-record flow and Switch Access.
