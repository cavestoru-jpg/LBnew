# AGENTS.md — LiquidBounce (lb+b) build & deploy notes

Notes for AI agents working in this repo. Keep this file updated when the
build/deploy workflow changes.

## Project

- Fabric mod fork of **LiquidBounce** (Minecraft `26.1.2`, Fabric, Kotlin).
- Sources: `src/main/kotlin` (most code) and `src/main/java`.
- Client shaders (GLSL) live under
  `src/main/resources/resources/liquidbounce/shaders/**` (note the doubled
  `resources/resources` segment — that is correct, not a typo).
- Shaders are registered in code, not loaded by path convention:
  - `render/ClientShaders.kt` — registers `.fsh`/`.vsh` sources.
  - `render/ClientUniformDefine.kt` — UBO layouts (std140).
  - `render/ClientRenderPipelines.kt` — pipelines (samplers, blend, UBO).

## Build

Use the Gradle wrapper (`.\gradlew.bat`, Windows PowerShell). Shell does NOT
support `&&`; chain with `;` or `if ($?) { ... }`.

- **Fast compile check (no resources, no jar):**
  `.\gradlew.bat compileKotlin --console=plain`
- **Produce the deployable jar:**
  `.\gradlew.bat build -x detekt -x test --console=plain`
  - Output: `build\libs\LBnew-0.38.1.jar` (~52 MB fat jar;
    `archives_base_name=LBnew` in `gradle.properties`).
  - There is **no** `remapJar` task; the `jar` task produces the final jar.

### IMPORTANT caveats

- `compileKotlin` alone does **NOT** process resources (shaders) and does
  **NOT** build a runnable jar. Editing a `.fsh` and only running
  `compileKotlin` will appear to "do nothing" in game.
- Plain `.\gradlew.bat build` currently **fails on `detekt`** due to a
  pre-existing unrelated lint issue (`ModuleKillAura.kt` `attackTarget`
  method length 63 > 60). This does not affect the jar; the `:jar` task runs
  before detekt. Always pass `-x detekt -x test` to get a clean jar build.

## Deploy

The client is run by dropping the jar into a **Prism Launcher** instance's
mods folder (NOT via `runClient`):

```
C:/Users/caves/AppData/Roaming/PrismLauncher/instances/LB/minecraft/mods
```

Copy after building (the jar was previously named `liquidbounce-0.38.1.jar` —
if that old file is still in `mods`, DELETE it, otherwise Fabric sees a
duplicate mod id and crashes):

```powershell
Copy-Item "build\libs\LBnew-0.38.1.jar" `
  "C:/Users/caves/AppData/Roaming/PrismLauncher/instances/LB/minecraft/mods/LBnew-0.38.1.jar" -Force
```

Then relaunch the Minecraft instance in Prism. If nothing changed in game,
first suspect: the mods-folder jar is stale — verify its `LastWriteTime` is
newer than your build.

## Git

- Remotes: `origin` = GitHub (`cavestoru-jpg/LBnew`), `gitlab` = GitLab
  (`cavestoru-jpg/lb`). Push to `origin main` when the user asks to push;
  push to `gitlab` only when explicitly requested.
- Commit style (match history): conventional, scoped — `feat(ModuleName): ...`,
  `fix(ModuleName): ...`, `docs(AGENTS): ...`, `chore: ...`. One commit per
  logical change (e.g. module port, hardening pass, docs) — do not bundle
  unrelated modules into one commit.
- The user expects finished work to end committed and pushed — but ask
  before every `git commit`/`git push` (rule of this workspace), even if
  they approved it for a previous task.

## Splitting large modules for parallel agent work

Modules growing past ~1000 lines should be split into a per-module package
so multiple agents can edit different concerns in parallel without file
conflicts. Reference pattern — `modules/combat/autocrystal/`:

- One hub file (`ModuleAutoCrystal.kt`): the `object` declaration, ALL
  settings/value groups, public hooks, ALL state fields (single source of
  truth), event handlers, small shared helpers, KDoc documenting which file
  owns what.
- Sibling files per concern (`AutoCrystalPlace.kt`, `AutoCrystalBreak.kt`,
  `AutoCrystalDig.kt`, `AutoCrystalDamage.kt`, `AutoCrystalSwap.kt`): logic
  as `internal fun ModuleAutoCrystal.<name>(...)` extension functions
  (Kotlin objects can't span files). Widen `private` → `internal` on
  settings/state the extensions touch; keep `private set` unless an
  extension must write the field.
- Update the `ModuleManager` import and every cross-module import after the
  move (grep the old fully-qualified name).
- Such splits must be PURE moves (plus visibility/import adjustments) —
  no logic edits, no renames; verify with `compileKotlin`.

## Verifying jar contents (sanity check)

Confirm your shader/class edits actually made it into the jar:

```powershell
$jar="build\libs\LBnew-0.38.1.jar"
Add-Type -AssemblyName System.IO.Compression.FileSystem
$z=[System.IO.Compression.ZipFile]::OpenRead($jar)
$z.Entries | Where-Object { $_.FullName -like "*hawenesp*" } | ForEach-Object { $_.FullName }
$z.Dispose()
```

## Porting modules from other clients (echo, syntax, hawen, ...)

- Source trees seen so far: `C:\Users\caves\Music\echo` (Java/Fabric, Stonecutter),
  `C:\Users\caves\Music\hawen-output` (decompiled Java); "syntax" client snippets
  are provided inline by the user (Yarn mappings). Newest: `C:\Users\caves\Music\OpenMio-main`
  (obfuscated Java, `field_XXXX`; setting defaults are encrypted in `libs/mio-loader.jar`
  and unrecoverable — choose your own).
- `ModuleAutoCrystal.kt` is a port of OpenMio's `AutoCrystalModule` (visuals kept from the
  previous wyvern-based implementation). It was hardened against Grim by a dedicated audit —
  do NOT regress these invariants: settled-rotation gates before every action (rotation
  reaches the wire one move packet after `setRotationTarget`), `silentSwap` only via
  `interaction.ensureHasSentCarriedItem()` (never raw `SetCarriedItem` — BadPacketsA),
  attack reach clamped to 2.95 from the entity box (Reach), dig packets isolated at the
  END of the tick handler (PacketOrderI), insta-break blocks get START only, never STOP
  (AirLiquidBreak), swap-back deferred to next tick head (PacketOrderE), >=300 ms between
  a dig STOP and the next START (FastBreak measures FINISH->START, both modes).
- `ModuleAutoCrystal` also has an `ExperimentalChecks` mode (for Grim servers with
  `experimental-checks: true`; Grim reference clone: `C:\Users\caves\Music\lb+b\Grim`).
  Its invariants, do NOT regress: `actedThisTick` one-action-per-tick mutex
  (PacketOrderJ/MultiActionsF/MultiPlace/MultiInteractA), HitFactor force-off + no raw
  id-attack fallback (BadPacketsW), DuplicateRotPlace tracked per outgoing look packet
  (raw yaw delta, NO wrapDegrees — Grim uses `yaw - lastYaw`), dig STOP deferred when the
  tick is busy or the aim was claimed by another action (MultiActionsF/RotationBreak),
  full yield to KillAura while it has a live target (cross-module attacks share the Grim
  tick-window), FarBreak box-distance clamp on undermine.
- `ModuleSpeedMine.kt` is a port of HellHit's `SpeedMine.kt` (`C:\Users\caves\Downloads\SpeedMine.kt`),
  Grim-audited the same way. Invariants, do NOT regress: ABORT_DESTROY_BLOCK always
  `Direction.DOWN` with an `abortSent` per-action flag (vanilla never sends the real
  face — PositionBreakB; no duplicate ABORT — WrongBreak); START-only for insta-break
  blocks (AirLiquidBreak); swing before every START (NoSwingBreak); FINISH→START ≥ 300 ms
  and the `estFastBreakBalance` budget mirroring Grim's finish branch (FastBreak — this
  is what makes factor > 1 sustainable); DAMAGE mode is a per-block micro-boost capped to
  never save a whole tick; replace places via RotationManager (RotationPlace/PacketOrderI);
  NCP_AIR and doubleMine are documented NOT-for-Grim (FastBreak/AirLiquidBreak/MultiBreak
  are inherent to their design). Cross-module arbitration with AutoCrystal: single active
  dig pos (`activeDigPos` vs `diggingPos` — WrongBreak), shared FINISH→START timestamps
  (FastBreak), timestamp-based (<40 ms) window mutex in experimental mode (handler order
  between modules is undefined — never use per-tick flags for this), AC swap-back flush
  respects `bilateralLock`.
- A port is NOT done when it merely compiles. Checklist:
  1. Read the ORIGINAL source fully; port semantics, not shape. Event mapping:
     echo `EventStartAttack.Pre` (pre-handleKeybinds click) -> raw GLFW press
     handlers (`MouseButtonEvent`/`KeyEvent` vs `mc.options.keyAttack.key`);
     `EventOnAttackEntity` -> `AttackEntityEvent` (fires only for resolved
     in-range attacks - NOT a substitute for startAttack hooks!);
     `EventHandleInput.Post` -> `InputHandleEvent`; `EventTick` -> `GameTickEvent`
     (tick HEAD). Consuming a pending vanilla click: decrement the access-widened
     `KeyMapping.clickCount`.
  2. Use sanctioned LB mechanisms: `BlinkManager` for packet queueing (NEVER
     `packet.handle()` from the netty thread), `RotationManager.setRotationTarget`
     with `MovementCorrection.SILENT` (NEVER assign `RotationManager.currentRotation`),
     `MovementInputEvent` + `DirectionalInput.NONE` to stop the player,
     `sendPacketSilently`, `Slots.*` for inventory, `interaction.useItemOn` /
     `MinecraftAccessor.callStartUseItem()/callStartAttack()` for vanilla actions.
  3. **Grim-safety is a hard requirement** (github.com/GrimAnticheat/Grim):
     verify the WORKING logic doesn't flag - no impossible rotations (aim modulo
     360 / snap deltas; Grim `DuplicateRotPlace` needs settled-rotation gates, see
     `RotationConvergenceTracker`), no input/movement packet mismatches (if the
     server must see "stopped", genuinely stop via MovementInputEvent so position
     deltas and `ServerboundPlayerInputPacket` stay truthful), no interact/swing
     packets while a container is server-side open, no badpackets (wrong sequence
     ids, duplicated use packets, packets from stale connections). Document the
     reasoning in code comments.
  4. Verify each agent-produced port yourself: diff review + spot-check disputed
     lines against the original + `compileKotlin` (and `compileJava` when mixin
     accessors change).
- InventoryMove Bypass/Legit (syntax GuiMove port) lives in
  `movement/inventorymove/InventoryMoveGuiBypass.kt`; movement in GUI MUST go
  through `shouldHandleInputs` (MixinKeyboardInput) - never press KeyMappings
  manually (that broke the module once).

## Shader ESP (ported from `C:\Users\caves\Music\hawen-output`)ESP module: `features/module/modules/render/esp/ModuleESP.kt`; modes in
`.../esp/modes/`. Modes registered in `ModuleESP.modes` choices list.

Screen-space shader ESP pipeline (all box-silhouette based — silhouettes are
filled `drawBox` boxes rendered into an offscreen RT via
`renderEnvironmentForWorld(renderTarget = ...)`, NOT real entity models):

- `EspShaderMode` ("Shader") — Kawase blur pyramid → bloom glow + optional
  chams. Chams samples the **sharp** silhouette (`texture1` in
  `composite.fsh`), bloom samples the **blurred** pyramid (`texture0`).
- `EspShaderOutlineMode` ("Outline") — single-pass radial dilation outline
  (`shaders/hawenesp/outline.fsh`, pipeline `HawenOutline`, UBO
  `HAWEN_OUTLINE`). Grows the silhouette, discards interior → outline band;
  optional interior `Fill` (chams).
- `KawaseBlurPyramid` in `.../render/hawenesp/`.

Hawen reference implementation (Java, decompiled) lives in
`C:\Users\caves\Music\hawen-output\src\java\dev\sk3d\client\utils\render\shader\`
(`impl/entity/EntityShader.java`, `impl/outline/EntityOutlineShader.java`,
`glsl/*.java` embedded GLSL). Note: hawen renders real entity models into the
FBO; this port uses bounding boxes instead.

## Native ClickGUI ("Leet" design)

Native (OpenGL, no JCEF browser) ClickGUI. Everything lives in ONE file:
`features/module/modules/render/clickgui/LeetClickGuiScreen.kt` (~1600 lines).
Opened by `ModuleClickGui.kt` when its `Renderer` value is `Native` (default);
`Browser` opens the legacy JCEF web UI.

### Layout

- Fixed centered window (`WINDOW_W 640 x WINDOW_H 340` gui units) on a dark
  page: near-black overlay + edge vignette behind a neutral rounded backdrop.
- Top-left: `LB` logo slot (RAIL x HEADER_H, not a category). Right of it:
  header row = category name + right-aligned description, then search field.
- Below the logo: ONE continuous vertical category strip (`RAIL 30` wide,
  `RAIL_CELL 30` per icon). Active category = lavender-filled Solar icon +
  barely visible cell highlight (`Theme.stripActive`). Icons are white 64px
  PNGs in `src/main/resources/resources/liquidbounce/textures/clickgui/`
  (`combat.png`, `movement.png`, ..., `search.png`), tinted via vertex color,
  loaded lazily by the `Icons` object.
- Modules: two FIXED columns (even index -> left, odd -> right; a module
  never changes column when expanding). Scrollable viewport with scissor.
- All spacing uses `SET_GAP = 6` (between settings, above/below the settings
  block, group-box padding). Card padding `CARD_PAD = 10`, radius `5`.

### Module cards

- 4 fill states (dark -> light): disabled / disabled+expanded / enabled /
  enabled+expanded, each with a hover variant; expanded cards also get a
  `rowBorder` outline. NO checkbox — enabled = lighter card.
- Collapsed card: whole card is a hitbox — LMB toggle, RMB expand, MMB bind
  capture (badge shows `...`, next key binds, ESC unbinds). Expanded card:
  same on the head row only; right icon (1/3 bars) collapses.
- Bind badge (key name) sits before the expand icon.

### Settings widgets (`layoutSetting` walker)

- Measure/draw two-pass: every widget takes `ctx: GuiGraphicsExtractor?`;
  `null` = measure only (must return identical heights!). Hits (`Hit` class,
  rebuilt every frame) are only added when `ctx != null`.
- Boolean -> checkbox row. RangedValue -> slider; the value text + track pair
  is one block vertically centered around the row middle (text upper half,
  track lower half — nothing leaks past row bounds).
- Choice/Mode groups -> collapsed dropdown field, expands on **RMB** (LMB
  picks in the list, closes). MultiChoice -> same dropdown showing `k/n`;
  picking toggles and KEEPS the list open.
- Nested groups (Toggleable/Mode/plain ValueGroup) -> subtle rounded group
  box spanning `x-4 .. x+w+4`; children on a narrower column (`x+4`, `w-8`)
  so margins never collapse. The gating toggle row gets its own `groupHead`
  rect of the same width.
- Color -> row (hex + alpha % + swatch; click toggles) + full picker: square
  SV area (corners must stay square), rounded hue + alpha bars
  (`drawSweepRoundedRect`). Picker hue/S/V kept in `pickerState`
  (IdentityHashMap) so hue survives gray colors.
- TEXT values may hold `String`, `Regex`, or string/regex lists — NEVER cast
  to `Value<String>` blindly (Regex caused a crash once). String/Regex ->
  buffered text field (commit on Enter/click-away, invalid regex rejected);
  lists -> read-only `N items` badge.
- Setting descriptions are NOT rendered (they don't exist in practice).
- Do NOT filter modules by `hidden` — that flag only hides from the on-screen
  ArrayList (HUD/HudTheme/Hud2 must appear in the GUI).

### Input & animation invariants

- Sliders/pickers use press-capture + FRAME-DRIVEN drag: every frame
  `extractRenderState` polls `glfwGetMouseButton`; while LMB is held the
  captured `activeSlider`/`pointerDrag` is applied from the current mouse
  position and released the moment the button is up. New presses while a drag
  is captured are ignored (no capture stealing between sliders).
- All animations share ONE easing (`easeInOutCubic`) and ONE duration
  (200 ms): GUI open, GUI close (ESC starts it; `tick()` really closes after
  `CLOSE_MS`), module expand/collapse (per-module progress map, height
  scissored while animating).
- Ctrl+wheel zoom (`uiScale` 0.5–1.6) stays PIXEL-CRISP because the zoom is a
  translate+scale whose translation is snapped to the device pixel grid at
  rest (`curTx/curTy` rounded by `dpr`); `WatermarkFont` glyph quads then land
  exactly on device pixels. Text density = `guiScale * uiScale` (atlases are
  rasterized at the zoomed size). Mouse mapping via `toVirtualX/Y` uses the
  same per-frame `curScale/curTx/curTy`.
- UI state (selected category, expanded set, expand progress, open dropdowns/
  pickers, scroll, search, zoom) persists across GUI reopenings in the
  `private companion object`.

### Gotchas

- Fonts: `WatermarkFont.BRAND`/`TEXT` (bundled Inter) only bake ASCII +
  Cyrillic — fancy glyphs (─ ≡ ▾ ·) render as `?`. Use ASCII in UI strings.
- The file is UTF-8 WITHOUT BOM. Do not edit it with PowerShell
  `Get-Content`/`Set-Content` (PS 5.1 mangles encoding + adds BOM); use
  proper editor tooling only.
- `ClientModule.bindValue` is statically `Value<InputBind>` (not `BindValue`)
  because of its builder chain — type `pendingBind` accordingly.
