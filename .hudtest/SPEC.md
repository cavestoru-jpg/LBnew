# HudTest — pixel spec

Everything below was measured off `reference.png` (1905×1072) with a pixel scanner, not eyeballed.
Treat every number as **native screen pixels** on a ~1920×1080 frame. The module renders in
native-pixel space (one local unit = one physical pixel), the way `ModuleHud2`'s Dimasik/Ring cards
do — take the gui scale out of the pose, then use these numbers verbatim.

Zoomed 4× crops of each panel sit next to this file (`ref_a_topbar.png` … `ref_i_coords.png`).
Open them. The reference is a JPEG-ish mock, so ±2 px of noise on edges is expected; the numbers
here are already reconciled into a consistent system — prefer the system over re-measuring.

## Palette

| token | value | where |
|---|---|---|
| `CARD` | `#0F0F0F` (15,15,15), alpha ≈ 245 | every panel body |
| `ACCENT` | `#B4A8F7` (180,168,247) | toggle fill, panel header icons |
| `ACCENT_ICON` | `#D8D0FA` | the small lavender glyphs (logo, rocket, bars, person, heart…) |
| `WHITE` | `#FFFFFF` | titles, primary values |
| `VALUE_DIM` | `#B4B4B4` | trailing values: keybind key, cooldown seconds, potion time |
| `UNIT_DIM` | `#5A5A5A` | unit suffixes: `fps`, `ms`, `hp`, the `x`/`y`/`z` labels, potion amplifier |
| `TRACK` | `#1D1D1D` | bar tracks |
| `BAR_FILL` | `#E4DFFA` (target: `#D5D0E8`, music: `#EEEAFF`) | bar fills |
| `DIVIDER` | white @ 15 % (reads as `#262626` on the card) | 1 px vertical rules in the status bar |
| `HAIRLINE` | white @ 6 % | the horizontal rule under a panel header |

Cards have a soft drop shadow and read as glass — use `WatermarkGlass` for a real background blur
behind the body. There is **no** visible 1 px border on the cards.

Font: Inter (already bundled, `WatermarkFont.BRAND` = SemiBold, `.TEXT` = Medium).
Sizes: **13 px SemiBold** for titles/labels/values, **10 px Medium** for unit suffixes,
**14 px SemiBold** for the target name and hp number.

## Shared list-panel system (Potions, Keybinds, Cooldowns, Settings)

```
width            188
corner radius    12
padding-x        15
header height    36          header icon 12×12 at x=15, centred; title at x=33
                             right-hand affordance ("…" or "×") right-aligned to width-15, UNIT_DIM
hairline         y=36, from x=13 to width-13, 1 px, white @6 %
rows start       y=40
row pitch        26          row icon 12×12 at x=15 centred in the row; label at x=33
                             trailing value right-aligned to width-15
bottom padding   8
height           = 48 + 26 * rowCount
```

Measured confirmations: row text tops in Potions 400/426/451/477 (pitch 26); Settings
236/262/288/313/339; Keybinds 274/300/326; Cooldowns 719/745. Settings toggle right edge lands
exactly on `width-15`.

**Toggle** (Settings rows): 21×12, radius 6, knob Ø10 inset 1, knob white, track `ACCENT` when on /
`#2A2A2A` when off. Animate the knob and the fill.

## Panels

### 1. Status bar — top centre
Box `x 803..1100` (w **298**, h **41**), y **25**, horizontally centred on the screen (cx 952 ≈ 952.5).
Radius ~14. Laid out left→right, all vertically centred:

```
pad 17 | logo 12×12 | gap 29 | icon 10×10 gap 6 "165"(13 SemiBold WHITE)+"fps"(10 Medium UNIT_DIM)
       | gap 13 | 1×14 DIVIDER | gap 13 | icon "56"+"ms"
       | gap 12 | DIVIDER | gap 14 | icon "t.me/jbdsgn" (13 SemiBold WHITE, no unit)
       | pad 17
```
Verified: logo 820..831, icon 861..870, text 877..909, divider **922**, icon 936..944, text 952..980,
divider **993**, icon 1007..1014, text 1021..1083, card right 1100.

Real data: droplet logo, FPS, ping, and a third slot (client name / server / username — make it a
configurable text). Width follows the content.

### 2. Now playing — top right
Card `x 1663..1880` (w **218**, h **47**), y **28**, right margin **24**.
- Thumbnail **44×44** flush at the left inside the card (x 1668, i.e. +5 … or bleeding to the card's
  rounded left edge — match the crop `ref_b_music.png`), own radius ~10.
- Title `Lost & Found` 13 px SemiBold WHITE at x **1729** (+66), cap rows 42..50.
- Transport glyphs ⏮ ⏸/▶ ⏭ right-aligned, ~10×10 each, ~16 px apart, ending ≈ x 1865.
- Progress bar: x **1729..1864** (135 wide), y **60**, height **2**, radius 1, track `TRACK`,
  fill `#EEEAFF`, fill fraction = position/duration.

**This panel must actually work** — see “Media bridge” below. Hide the panel when there is no session.

### 3. Settings popover — left
Card `x 471, y 183, w 188, h 178` (5 toggle rows). Header icon = gear, title `Settings`,
right affordance = `×` (closes it). Rows: `Header`, `Icon`, `Name`, `Level`, `Duration` with toggles.
This is the settings popover for whichever panel's `…` was clicked — implement it that way: clicking
`…` on a panel opens this card next to it and its rows toggle that panel's real display settings.

### 4. Potions — left
Card `x 302, y 352, w 188, h 152` (4 rows). Header: heart icon, `Potions`, `…`.
Rows: real effect sprite 12×12 → effect name (13 SemiBold WHITE) → amplifier as a roman/arabic
numeral in `UNIT_DIM` right after the name with a 4 px gap → remaining `m:ss` right-aligned in
`VALUE_DIM`. Verified: icon 317..326, name 334.., value ends 475 (= width-15).

### 5. Keybinds — right
Card `x 1287, y 228, w 188, h 126` (3 rows). Header: keyboard icon, `Keybinds`, `…`.
Rows: module icon 12×12, module name, key name right-aligned in `VALUE_DIM` (`J`, `B`, `UP`).
Verified: icon 1302..1311, name 1319.., key ends 1459.

### 6. Target hud — centre
Card **x 858, y 490, w 188, h 52**, radius 10, centred horizontally on the screen.
- Head **46×46** at (+3, +3), radius ~9, drawn from the target's real skin (face + hat layer).
- Name at x **+64** (922), 14 px SemiBold WHITE, cap rows 508..517.
- `12` 14 px SemiBold WHITE + `hp` 10 px Medium `UNIT_DIM`, right-aligned to **width-15**.
- Health bar: x **+64 … +172** (108 wide), y **+35**, height **2**, radius 1,
  track `#1D1D1D`, fill `#D5D0E8`. Verified fill 70/109 ≈ 0.64 for 12/20 hp — so it is
  `health / maxHealth`, animated.
- **Gear strip**: a *separate* card below — **x 896, y 547, w 112, h 34**, radius 12, centred on the
  same axis. Six 16×16 item cells, pitch **16**, no gap, padding 8 each side, vertically centred
  (armour ×4 + main hand + off hand). Empty slots stay empty (keep the cell).

Use the sharp icon resampler already in the codebase (`ItemImageAtlas` + Hud2's `SuperSampledIcons`
approach) so 16 px item icons stay crisp — do not let Java2D bilinear near them.

### 7. Cooldowns — right lower
Card `x 1500, y 667, w 188, h 100` (2 rows). Header: clock icon, `Cooldowns`, `…`.
Rows: item icon 12×12, item name, `24s` right-aligned `VALUE_DIM`.
Real data: `ItemCooldowns` / `player.cooldowns` for golden apple, ender pearl, chorus fruit, totem
re-pop timer, etc.

### 8. Notifications — bottom centre
Stacked toasts, **centre-anchored** (cx 952), width follows the text, height **41**, radius 12,
vertical pitch **49** (8 px gap). Verified: notif1 x 859..1045 y 782, notif2 x 852..1051 y 831.
Layout: `[icon well 34 px, icon 10×10 centred] + 20 + text + 14`.
Text is two runs: a coloured lead word (`ACCENT` for “applied”, `VALUE_DIM` for “ended”) then the
rest in WHITE SemiBold 13 px. Fed by `NotificationEvent`; slide in from below + fade out.
There is **no** divider between the icon well and the text (measured — it is flat `#0F0F0F`).

### 9. Coords — bottom left
Card `x 23, y 1005, w 164, h 40`, radius 12, left margin 23, bottom margin ≈ 28.
Compass icon 10×10 at x **+18**; then the readout right-aligned to `width-13`:
`x` (10 px `UNIT_DIM`) `3.460` (13 SemiBold WHITE) gap 4 `y` `94` gap 4 `z` `-532`.
Verified runs: 41..50 icon, 80..115, 120..138, 143..173.

## Media bridge — verified, do not redesign it

I proved this end to end on this machine. Reuse the working artefacts:

- `Smtc.cs` (next to this file) compiles with the .NET Framework compiler against the union WinMD:

```
C:\Windows\Microsoft.NET\Framework64\v4.0.30319\csc.exe -nologo -target:exe -out:Smtc.exe
  -reference:"C:\Program Files (x86)\Windows Kits\10\UnionMetadata\10.0.26100.0\Windows.winmd"
  -reference:"C:\Program Files (x86)\Reference Assemblies\Microsoft\Framework\.NETFramework\v4.7.2\Facades\System.Runtime.dll"
  -reference:"C:\Windows\Microsoft.NET\assembly\GAC_MSIL\System.Runtime.WindowsRuntime\v4.0_4.0.0.0__b77a5c561934e089\System.Runtime.WindowsRuntime.dll"
  Smtc.cs
```

- `Smtc.exe poll` prints one `\u001f`-separated UTF-8 line:
  `ok · title · artist · Playing|Paused|Stopped · positionMs · durationMs · thumbnailBase64(PNG)`
  or the single word `none`. Confirmed output: `ok · "СЕМЕЙНЫЙ" КОНТЕНТ VK · Майзенберг · Paused ·
  80330 · 701684` + a 336×188 PNG.
- `Smtc.exe next|prev|toggle` drives the session. Confirmed: `toggle` really flipped Paused→Playing.

Do **not** try the pure-PowerShell route for the thumbnail — PS 5.1 hands back a bare
`System.__ComObject` for the WinRT stream and it cannot be marshalled. Metadata alone *does* work in
PowerShell, the thumbnail does not; that is why the C# bridge exists.

Integration rules:
- Compile once, lazily, into the client's cache/config dir; skip compiling if the exe already exists
  and is newer than the source. Cache the union-WinMD path by globbing
  `C:\Program Files (x86)\Windows Kits\10\UnionMetadata\*\Windows.winmd` and the facade dir, since
  the version numbers differ per machine.
- Poll on a **background thread**, once per second, never on the render thread. Interpolate the
  playback position between polls from the frame clock so the bar moves smoothly.
- The thumbnail base64 is large (~220 KB). Only decode + upload to a `DynamicTexture` when the title
  changes, not every poll.
- Everything degrades gracefully: no Windows / no SDK / compile failure / no session → the panel
  simply does not draw, and the failure is logged once. Never let it throw on the render thread and
  never block the game loop.
- Transport buttons are clickable while a screen is open (same interaction mode as panel dragging),
  and should also be bindable.
