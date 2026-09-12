# AGENTS.md — LiquidBounce (lb+b) build & deploy notes

Notes for AI agents working in this repo. Keep this file updated when the
build/deploy workflow changes.

## Start here (new chat)

- Build: `.\gradlew.bat build -x detekt -x test` (detekt fails on a
  pre-existing issue — ALWAYS skip it). Fast check:
  `.\gradlew.bat compileKotlin --console=plain`.
- Deploy: copy `build\libs\LBnew-0.38.1.jar` into the Prism mods folder
  (path in Deploy) and tell the user to relaunch. Runtime logs:
  `C:/Users/caves/AppData/Roaming/PrismLauncher/instances/LB/minecraft/logs/latest.log`.
- Git: conventional scoped commits; ask before committing, then push to
  `origin main` AUTOMATICALLY — no second confirmation (see the Git section).
- Custom ("ours") modules: see the map below. Ports come from source trees
  in `C:\Users\caves\Music\` (paths in the Porting section).
- Grim-safety is a HARD requirement for anything that sends packets. Grim
  clone: `C:\Users\caves\Music\lb+b\New folder\Grim`. Per-module invariants: Porting
  section; audit workflow: "Adding a new module" section.
- Language: the user chats in Russian; code, comments, docs and commit
  messages stay in English.
- Honesty: every claim cited `file:line`, "done" = compiled + invariants
  re-checked, mandatory final-report format — see "Truthfulness & reporting
  protocol" below. Subagent reports are claims to re-verify — see "Agent
  usage protocol". Both apply to every model and every subagent.

## Truthfulness & reporting protocol (all models, all agents)

A wrong claim costs the user a live playtest. These rules override speed;
when they conflict with being fast or agreeable, be slow and correct.

### Claims
1. **Cite or don't claim.** Any statement about this codebase, Minecraft,
   Grim or NCP must be backed by something you read THIS session — cite
   `file:line`. Can't cite it → label it "not verified".
2. **Symbols are looked up, never recalled.** Before using any method /
   field / event / setting name, grep for it and copy the signature you
   found. If grep finds nothing, the symbol does not exist — say so
   instead of inventing a plausible one.
3. **Three truth states, never silently upgraded:** VERIFIED (ran /
   compiled / read it this session), INFERRED (deduced — name the
   premises), GUESS (labeled as such). "Should", "probably", "likely"
   are GUESS markers — and a GUESS about a mechanic is not a basis for
   writing code.
4. **Mechanic before code.** Anything that depends on game or anticheat
   behavior starts by reading the actual source (Grim clone:
   `C:\Users\caves\Music\lb+b\New folder\Grim`; MC via the mappings in this repo).
   Implementing a guessed mechanic is the most expensive failure mode
   in this repo.
5. **A checkable claim must be checked.** If one grep / read / compile
   settles it, run it before asserting it. "I don't know, checking" is
   always acceptable; a confident guess is not.
6. **Wrong premises get reported, not built on.** If evidence contradicts
   the task's assumption, stop and say so before writing code.

### Definition of done
7. "Done" = code written AND `.\gradlew.bat compileKotlin --console=plain`
   passed AND the invariants of every module you touched (Porting
   section) re-checked. Anything less is reported as its actual state:
   "written, NOT compiled".
8. **Never report an outcome you did not observe.** A failed command is
   quoted verbatim BEFORE any commentary and never softened into
   "partially works". In-game behavior is verifiable only by the user's
   playtest — never claim "works in game" or "won't flag"; claim what
   you verified and what the cited sources support.

### Final report — mandatory format, nothing after it
- **Changed:** each file + one line of what/why.
- **Verified:** the exact commands run and their real results.
  Nothing run → write "Nothing verified."
- **Not done / not verified:** every requirement of the task not fully
  covered, and every claim you could not check. An empty section here is
  itself a strong claim — make sure it is true.
- **Assumptions & risks:** what you assumed without proof; what can
  break in game.

Style: plain factual sentences. No celebration, no "should work", no
selling your own diff. A report that hides a failure or inflates
completeness is a worse defect than the failure itself.

## Agent usage protocol (orchestrating subagents)

An agent is a worker, not a witness: it runs the same models with the
same failure modes, minus your conversation context. Its report is a
CLAIM to be verified, not a result.

### Prompting
1. **Context is injected, never assumed.** An agent has not read this
   conversation and may not have read this file. Every prompt names the
   exact files to read, the AGENTS.md sections/invariants that bind the
   task (quote them or name the section), and the definition of done.
   A vague prompt returns plausible garbage.
2. **One concern per agent.** Small, verifiable deliverables: one module,
   one check family, one file. Architecture decisions stay in the main
   session — agents execute, they don't decide.
3. **Impose the Truthfulness protocol in the prompt**: require `file:line`
   citations, raw evidence (quoted source, command output) instead of
   conclusions, and the Changed / Verified / Not done report format.
4. **Read-only by default.** Research and audit agents get the read-only
   (Explore) type. Writing agents only for an actual edit task with the
   file list spelled out; parallel writers only on disjoint files (see
   "Splitting large modules") or in worktree isolation. Independent
   agents launch in parallel; dependent work runs sequentially.

### Trusting results
5. **No agent claim is VERIFIED until re-checked in the main session.**
   Code: run `compileKotlin` yourself — never accept "it compiles".
   Ports: diff review + spot-check disputed lines against the original
   (Porting checklist, item 4). Audit findings: open the cited source at
   the cited line for at least the load-bearing claims.
6. **"Found nothing" is the least trustworthy report.** Absence claims
   (no such check, no other callers, nothing else flags) get a direct
   grep or a second, differently-phrased agent before being believed.
7. **Verification of your own work goes to a fresh agent with zero
   context** — the screenshot-forensics rule generalizes: the verifier
   must not have seen your implementation or your hypothesis, and is
   asked to REFUTE the claim, not to confirm it.

### Known-good patterns in this repo
- Grim audit: swarm of read-only agents, one per check family, each
  quoting the check source from the Grim clone ("Adding a new module").
- Parallel edits: split the module first ("Splitting large modules"),
  one agent per file.
- UI from screenshots: forensic-spec agent whose prompt contains ONLY
  the image path ("Reproducing UI" section).

## Custom module map ("ours", not upstream)

- `combat/ModuleAutoTotem.kt` — **AutoTotem**, a port of javelin's
  `tech.javelin.features.module.impl.combat.AutoTotem` (source supplied inline by the user,
  Yarn mappings). It REPLACED the SystemDLC port that lived in this file until 2026-09-12; that
  module's Hand/main-hand path, TNT + trident triggers, sacrificial-talisman filter,
  PreferUnenchanted, SkipOnCooldown, NoSwapWhileEating, WithoutFireworks and the whole AntiGhost
  tree (Rescue / Park, on `OffhandSyncTracker` + `SilentHotbar`) are GONE — do not resurrect them
  from git history without asking; the user asked for the javelin logic specifically.
  Offhand-only, no rotations, no hotbar selection. Invariants, do NOT regress:
  - Every click goes through `ScheduleInventoryActionEvent` + `InventoryAction.Click.performSwap`
    (javelin's `swapManager.grimSwap(0, slot, 40, SWAP)`), so the Constraints tree, click delays and
    `HandSwapGate` all apply. Never emit a container click from this module directly.
  - `cooldownTicks` gates the SWAP BACK only, never the equip: 10 ticks after a crystal within
    dx/dz 7, dy 4 and not above us vanished, 6 after our own totem popped, 6 while falling.
  - The 300 ms `tasksDelay` covers BOTH branches here, unlike javelin, because
    `ScheduleInventoryActionEvent` fires once per InventoryManager CYCLE, not once per tick — an
    ungated branch is a click spammer.
  - `savedStack` survives until the item is really back in the offhand (a chain refused by the
    Constraints tree would otherwise lose it for good). Javelin clears on emit; we do not.
  - `savedGeneralStack` is compared by IDENTITY (`===`), matching javelin's `stack.equals(...)`:
    ItemStack does not override equals and a client-side swap moves the instance, so it means
    "any enchanted totem but the one we started with". A container resync breaks it by design.
  - Add / remove / entity-event packets are parked on the netty thread and replayed IN ORDER at the
    head of the tick; never read entities on the netty thread. The crystal-position ledger is
    rebuilt from the world each tick AND topped up from `ClientboundAddEntityPacket`, because a
    crystal placed and destroyed inside one packet drain never exists at a tick boundary and its
    removal would otherwise have no position to test.
  OVERLAP: `player/offhand/ModuleOffhand.kt` (alias "AutoTotem") manages offhand totems too —
  enable only one of the two.
- `combat/ModuleAutoWeb.kt` — catlean AutoWeb on the `CatleanPlaceModule` placer, webbing the
  target's own cells. 2026-09-06, aim arbitration with KillAura: the placer's rotation priority
  is `placeRotationPriority` (open, default `IMPORTANT_FOR_USAGE_2` = a TIE with KillAura, which is
  why those two yield to each other by flag); AutoWeb overrides it to
  `IMPORTANT_FOR_USAGE_3` so it simply outranks the aura for exactly the ticks it has a real
  placement (`placeOne` only requests then, `ticksUntilReset = 1`). Do NOT convert this to a
  KillAura-yields-flag: the aura must keep requesting at its own priority, so when our request
  lapses its plan is already top of the queue and the aim never passes through a reset tick.
  KillAura's `canAttackNow` reads `ModuleAutoWeb.placedThisTick` and skips the attack on a tick
  a web went down (block + entity interaction in one window = MultiActionsF/PacketOrderJ); the
  ordering is guaranteed because every `RotationUpdateEvent` handler runs inside RotationManager's
  FIRST_PRIORITY `GameTickEvent` handler, ahead of the aura's own tick handler.
- `combat/crystalaura/` — **CrystalAura**, THE crystal aura of this client and an ORIGINAL module
  (the doctrine it was built under has its own section below — read it before changing anything here)
  written from scratch (2026-09-06/07, user's request "с 0"). It shares no code and no design with
  the two modules it replaced (the catlean `combat/crystal/` AutoCrystal and the upstream
  `combat/crystalaura/`), both DELETED on 2026-09-07. Scope set by the user: maximum speed, the
  ONLY throttles are `Place.Delay` / `Break.Delay` (ms, default 0 = act every tick that passes the
  damage checks); the hard anticheat rule is "no packet-order violations".
  Layout: `calc/` = the vanilla-exact damage model (`ClipCore` replicates
  `BlockGetter.traverseBlocks`, `Exposure` replicates `ServerExplosion.getSeenPercent`,
  `VictimPipeline` replicates `Player.hurtServer`, `EnchantProtection` re-implements the
  server-only `EnchantmentHelper.getDamageProtection`), `world/WorldView` = per-tick snapshot,
  `scan/`+`base/` = branch-and-bound position search, `mine/` = AutoMine, `aim/` = a vanilla
  `LocalPlayer.pick` replica plus the module's own smoother, `exec/` = tick planner + executor,
  `state/` = the crystal ledger, `render/` = the "Detonation" overlay. The overlay's reusable half
  (soft geometry, tweens, glow, blast dome, text) moved to `combat/aura/render/` on 2026-09-08 so
  AutoAnchor could share it: those objects own full-screen render targets, and a per-module copy
  would allocate a second set for the same picture. `AuraBlastDome.release` takes an OWNER for that
  reason — without it one aura shutting down erases the other's live blast. 110 unit tests under
  `src/test/.../crystalaura/` check the raycast and the exposure grid against vanilla's OWN code as
  the oracle (`FakeBlockGetter` runs the real `BlockGetter.clip`).

  Invariants, do NOT regress:
  - PLAN on `RotationUpdateEvent` (tick head), EXECUTE on `InputHandleEvent` (vanilla's click
    position). PLAN owns the intent, EXECUTE owns the verdict.
  - Every action is re-verified immediately before the packet against `AuraRotation.outgoing` —
    the rotation THIS tick's movement packet will carry — and, failing that, against
    `AuraRotation.wire`. Both are exact and both are Grim raytrace candidates; a rotation
    requested in PLAN therefore serves the action of the SAME tick. This is what vanilla does
    (`MouseHandler.turnPlayer` runs after the tick loop) and what Grim evaluates (interactions
    are drained post-flying). Never widen a tolerance to make an action land: one post-flying
    miss arms `RotationPlace`'s `flagBuffer`, which then CANCELS placements for 10 interactions.
  - At most one attack and one use per tick, attack first. Digging is a THIRD mutually exclusive
    class — `PacketOrderI` flags any place/use/attack/interact in a tick carrying any dig packet,
    ABORT included — so a dig owns its whole tick.
  - The slot switch is filed in PLAN so `gameMode.tick()` emits the single `SetCarriedItem` at its
    own position, BEFORE the clicks. Moving it later forfeits Grim's same-tick rotation.
  - The module stands down for a tick when the PLAYER's own use/dig/attack packet already went out.
  - PLAN skips while a screen is open; state resets on a `ClientLevel` identity check at the head
    of PLAN (`WorldChangeEvent` is `running`-gated and never fires on disconnect/reconnect).
  - AutoMine drives vanilla's own progressive breaking (`doBreak` → `continueDestroyBlock`); never
    `doBreak(immediate = true)` (two dig packets in one call). Aborts go through
    `stopDestroyBlock()` (face `DOWN`, sequence 0 — `PositionBreakB`). Never retarget while the
    client is still destroying: vanilla's own retarget path sends the ABORT with the NEW face.
    `MiningClaim` arbitrates with every other digger.

  Known model limits (documented in the KDocs, not bugs to "fix"): a remote victim's Resistance
  amplifier is NEVER synced — hence `Place.AssumeResistance`. Absorption is unavailable for
  non-player mobs. `lastHurt` is the ledger's own estimate.

  Settings that exist because a SERVER lied, not because the model was wrong (learned the hard way
  2026-09-07 — read the Debug line before suspecting a formula):
  - `Place.AssumeArmor` (Off/Protection/Full) — servers that obfuscate equipment make
    `getArmorValue()` read 0 and the enchantment list read as a DECOY. Substitutes our own values
    (a replacement, not a floor: a fake Protection IV would survive a `max`).
  - `Place.ThroughBlocks` (default OFF) — acts on occluded blocks. Neither the vanilla server nor
    Grim traces the world between eye and target (`RotationPlace.didRayTraceHit` intercepts the
    TARGET box only). The one action in this module a vanilla client cannot produce.
  - `Break.IgnoreMissTime` (default ON) — vanilla's `missTime = 10` after a whiffed click froze
    detonation for half a second. It is a client-side input lockout; no server or Grim rule reads it.
  - `Break.IdPredict` (default OFF) — attacks a predicted entity id and can earn an
    `invalid_entity_attacked` kick; opt-in, limited to the tick right after the placement.
  The `Debug` toggle prints the victim's `arm` / `tgh` / `prot` / `res` as the model read them.
  That line is the FIRST thing to look at when damage predictions look wrong.
- `combat/autoanchor/` — **AutoAnchor**, THE anchor aura of this client and an ORIGINAL module,
  built to the CrystalAura doctrine below (read that section first). It shares no code and no design
  with the two modules it replaced (`ModuleAutoAnchor`, `ModuleAutoAnchor2` and their
  `AutoAnchorFinder` / `AutoAnchorInteractor` / `AnchorPlacementUtils` helpers), all DELETED on
  2026-09-08 once this one was proven in game; they were never used as references. It shipped as
  `TestAutoAnchor` and was renamed on the same day. `ModuleAnchorOptimizer` is a DIFFERENT feature
  (charge/pop anchors we placed, no damage model) and stays.
  Layout mirrors `combat/crystalaura/`: `calc/` = the damage model, `world/AnchorView` = per-tick
  snapshot, `scan/` = branch-and-bound search, `aim/` = pick replica plus smoother, `seq/` =
  `AnchorFlow` (pure, headless, unit-tested) plus `AnchorJob` (the client shell), `exec/` =
  executor, `state/` = the ledger, `render/` = the overlay. 106 tests under
  `src/test/.../autoanchor/`.

  Vanilla facts it is built on, all read from the 26.1.2 sources — do NOT re-derive:
  - Three interactions of the SAME class (place, charge, detonate are all `UseItemOn` on a block),
    and `PacketOrderI` allows ONE per tick. So a cycle is up to three ticks and can NEVER be
    batched. `AnchorFlow` enters at the first MISSING step, so a standing charged anchor is one
    tick, not three.
  - Power 5.0 (`doubleRadius` 10, peak raw 71) and the centre at `pos.getCenter()` — INSIDE the
    anchor's own block. That geometry, not a toggle, is why faceplacing works here and cannot for
    a crystal; the ranker reaches it by itself when the foot cell is unreachable.
  - `RespawnAnchorBlock.explode` calls `level.removeBlock` BEFORE `level.explode`, so the
    candidate cell is overridden to `Shapes.empty()` for the exposure rays — the mirror of the
    crystal's `Shapes.block()` base override. Getting it backwards collapses the exposure to 0 for
    every victim not directly above; this repo has made that mistake once already and
    `AnchorRankingTest` now guards it.
  - `bad_respawn_point` is in `#is_explosion` and in NO `bypasses_*` tag, so armour, shield,
    i-frames, Resistance and both Protections apply exactly as for a crystal — the victim pipeline
    is reused verbatim, with `isDirect = true` (the source carries no entity).
  - The charge IS predicted client-side; the detonation is NOT (`useWithoutItem` returns `CONSUME`
    and `ClientLevel.explode` is empty). The ledger is built around that asymmetry: a detonated
    cell stays hidden until an explode packet, a vanished anchor, or a timeout accounts for it.
  - Glowstone in the OFFHAND makes `useItemOn` return `PASS` and charges instead of detonating —
    the module says so in `Debug` and stands down rather than looping.

  Invariants, do NOT regress:
  - Arbitration is split by KIND. The tick is yielded for 200 ms after another module's block
    INTERACTION (wall clock — handler order between modules is undefined). The AIM is the aura chain
    below.
  - **The aura chain, set by the user 2026-09-11: KillAura < AutoAnchor < CrystalAura.** Ordered by
    how often a module CAN act, inverted — KillAura swings at anything in reach, an anchor at the
    victim's feet almost always clears its damage floor, a crystal needs a pedestal AND enough
    damage. The rarest opportunity therefore outranks the commonest. Enforced by ABSTENTION, the
    idiom KillAura already used for CrystalAura: the lower module files no rotation request at all
    while a higher one is aiming (`ModuleKillAura.anAuraIsWorking`, `AutoAnchor.standDownReason`).
    The priority numbers are only the second layer — AutoAnchor and KillAura both sit at
    `IMPORTANT_FOR_USAGE_2`, and `RequestHandler` orders by priority alone, so the tie is broken by
    the abstention and not by the numbers. `ModuleAnchorOptimizer` is outside the chain and above all
    of it (`IMPORTANT_FOR_PLAYER_LIFE`).
    The flag is `isActing`, meaning WORKING — a packet sent within the last ~5 ticks, or a cycle
    still in flight. NOT `isRotating`: that is stamped whenever CrystalAura merely HOLDS the aim,
    which it does whenever a breakable crystal is in range, so gating on it made the lower auras
    stand down for a module that was only switched on. Enabled is not active, and the user's rule is
    "while one WORKS the others wait".
  - **Never CLICK a block inside a live blast shadow** (`AnchorLedger.isBlastShadowed`). Grim's
    `AirLiquidPlace` reads the clicked block out of its own lag-compensated world, flags when it is
    air or a no-place liquid, and runs on EVERY `PLAYER_BLOCK_PLACEMENT` — a charge and a detonate
    click count exactly as much as a placement — with cancel VL 0, so the first violation resyncs.
    An anchor blast destroys ordinary blocks on the normal rules (`RespawnAnchorBlock.explode` passes
    `ExplosionInteraction.BLOCK`; its calculator overrides the resistance only for the anchor's own
    cell in water), and the client predicts NO part of the detonation — so for about one round trip
    it still draws a sphere of blocks the server has removed, supports included. The shadow is armed
    at OUR detonating click (not when the explosion comes back — that is already too late) and by any
    `ClientboundExplodePacket`, and lasts ping + 2 ticks. Reported in game 2026-09-11 as "AutoAnchor
    and AnchorOptimizer sometimes get flagged by AirLiquidPlace". `ModuleAnchorOptimizer` only ever
    clicks the anchor itself, and an anchor is obsidian-tier so no blast can break it — its own guard
    is therefore per-cell (`detonatedAnchors`), not a sphere.
  - Take the aim ONCE per cycle and hold it. `DuplicateRotPlace` arms only on a repeated yaw delta
    above 2 degrees, so clicking one cell three ticks running is the SAFE shape and re-aiming
    before every click is the dangerous one.
  - The cycle is never re-scored mid-flight; "this is taking too long" is `Cycle.MaxTicks`' job.
    There is deliberately no Interrupt setting — aborting after the charge burns a glowstone, and
    an abandoned cycle leaves a standing charged anchor, which is worth MORE than it cost.
  - The detonating hand prefers a TOTEM (on the `DEATH_PROTECTION` component, not the item id).
    `checkTotemDeathProtection` reads the MAIN hand first and `bad_respawn_point` does not bypass
    invulnerability, so the totem pops on our own blast. `ModuleAnchorOptimizer` does the same.
  - `AnyDimension` overrides the `respawnAnchorWorks` stand-down — the first thing to try when the
    module is silent on one server only.
  The overlay's two ground rings (`render/AnchorDanger`) are a DIAGNOSTIC, not decoration: at
  anchor range the self-damage gate binds far more often than the target one, so "it refuses
  everything" is usually "you are standing inside the red ring". Read them before touching the
  damage model.
- `combat/autocity/ModuleAutoCity.kt` — mio's "AutoMine"/Combatmine: picks
  WHICH block near the enemy to break (un-trap > burrow > surround > head >
  feet > ender chest) and feeds a packet-mining engine (SpeedMine default,
  PacketMine option). Never sends dig packets itself — all packet-level
  Grim rules stay in the engine.
- `world/automine/` — legit ore AutoMine (NOT AutoCity — different module,
  see the AutoCity KDoc for the distinction).
- `render/ModuleCrystalView.kt` — crystal model tweaks (size / yTranslate /
  spin / bounce; author ccetl), added with the crystal rework.
- `world/speedmine/ModuleSpeedMine.kt` — HellHit SpeedMine port. Cross-module dig arbitration
  goes through `MiningClaim` (it takes the claim before its first START, since 2026-09-07); it
  additionally defers its own packets while `ModuleCrystalAura.lastActionMs` says the aura acted
  inside this tick window (`PacketOrderI`).
- `combat/placement/` — the catlean block placer (`CatleanBlockPlacer`, `CatleanPlaceModule`,
  `PlaceModes`) plus `CrystalTickGuard`, relocated out of the deleted `combat/crystal/` on
  2026-09-07 because `ModuleAutoWeb` extends `CatleanPlaceModule`. Generic placement machinery,
  no crystal coupling.
- `misc/ModuleCrystalOptimizer.kt` — use-key crystal spammer (wyvern port),
  Raytrace/Rotate explode modes.
- `misc/ModuleUnhook.kt` + `command/commands/client/CommandUnhook.kt` — "Unhook"
  panic button, port of the SystemDLC PanicModule (studied 2026-08-26). One
  keypress (or `.unhook`) closes the current screen and disables EVERY running
  module (ModuleHud included -> arraylist/notifications gone). HONEST SCOPE:
  Fabric mixins are applied at class-load and CANNOT be unloaded at runtime, so
  unlike SystemDLC (which unloads a native JVMTI agent) this only makes hooks
  inert by disabling their modules. Sends NO packets -> no Grim surface. Invariants:
  the disable sweep runs inside `AutoConfig.withLoading` (config NOT persisted, so
  the setup returns next launch; per-module toggle notifications suppressed);
  `panic()` is the shared entry (module tickHandler self-disables -> push-button;
  command calls it directly); ClickGUI stays reopenable (`running==true` always).
  Related to the client destruct/wipe feature but softer (in-memory vanish, no
  disk wipe).
- `render/esp/` + `render/hawenesp/` — shader ESP (hawen port), see the
  Shader ESP section.
- `render/ModuleBurningHands.kt` + `render/burninghands/BurningHandsRenderer.kt` —
  Burning Hands fire glow/trail around first-person hands (exploit-client port,
  render-only). Capture: `MixinGameRendererBurningHands` submits a second, identical
  `renderHandsWithItems` copy (same PoseStack — push/pop guarded — same light) into a
  PRIVATE `SubmitNodeStorage`; after vanilla's own hand rasterization (`endBatch` in
  `renderLevel` — verified the ONLY such invoke in that method), a private
  `FeatureRenderDispatcher` + `endBatch` flushes it into an offscreen mask FBO via
  `RenderSystem.outputColorTextureOverride`, then glow→trail→composite passes.
  **The flush MUST set the model-view to the camera rotation matrix R** (=
  `CameraRenderState.viewRotationMatrix`, the `positionMatrix` parameter of
  `renderItemInHand`, stashed by the mixin at the submit). `renderItemInHand` bakes R⁻¹
  into the hand pose and compensates with `modelViewStack.mul(R)`, but pops that push
  right after the submit — long before anything rasterizes. Without R the captured hands
  keep an uncancelled R⁻¹ and sit locked to the WORLD, coinciding with the real hands
  only at yaw 180 / pitch 0 (where R is the identity). Do NOT try to read the model-view
  at the rasterization point instead: it is the identity there (measured in game), which
  is why the earlier stash-at-`endBatch` approach was a silent no-op.
  Shaders: `shaders/burninghands/`, pipelines `BurnGlow/BurnTrail/BurnComposite`,
  UBO `BURN_DATA`. Perf-critical invariants: the glow pass is the expensive one (6 rings
  x 12 dirs = 72 samples/px), so it early-outs on a 16-tap probe over its own maximum
  reach (`GlowParams.x * 1.12`) — widen the probe, not the reach, if the halo ever shows
  holes. Glow and trail render at `RenderScale` (default 0.5) of the window while
  `Screen.xy` in the UBO stays the FULL window size, so every shader offset remains in
  screen pixels and the effect keeps its on-screen size at any scale; the mask stays
  full-res for the sharp silhouette gate. `FireParams.w` carries the FireColor ALPHA
  (overall opacity, applied ONLY in the composite — the trail target accumulates across
  frames and would compound it); Strength is read from `GlowParams.y`.
- `render/clickgui/LeetClickGuiScreen.kt` — native ClickGUI, single ~2400-line
  file, see its section (encoding gotchas inside).
- `movement/inventorymove/InventoryMoveGuiBypass.kt` — syntax GuiMove port;
  movement in GUI only via `shouldHandleInputs` (MixinKeyboardInput).
- Echo-module ports in `combat/` — see commit "faithfully re-port the seven
  echo modules" for the list.
- `utils/aiming/features/processors/anglesmooth/impl/IntpolAngleSmooth.kt` — "Intpol",
  the guide-style easing-interpolation rotation (2026-08-26, built to the user's
  pattern/easing guide): 30 easings.net curves as a nested `Curve` enum (springy
  In-variants off by default via `multiEnumChoice`), a fresh curve+duration per
  swing (never the same curve twice in a row), step = span × ΔE with the span
  re-estimated from the live error (over-unity curves Back/Elastic/Bounce Out
  genuinely overshoot), speed coupled to distance band (close slow / mid fast /
  far slow), own horizontal speed, fall distance and attack recharge; error-stop
  hold below `ErrorStop`, guide's 60/24 delta clamp, keep-old-angle under
  `KeepSameAngle`, rare twitches + per-swing-re-rolled sine tremor, and a
  smoothly wandering aim point scaled to the target's angular size
  (`prefersFannedAimPoint = false` — the float replaces the fan). Carries the
  same first-guide fixes as Multipoint (same session): visuomotor delay line +
  interception lead (`Reaction`/`Lead`/`LeadWindow`) and a refractory-guarded
  turn-reaction freeze on ≥`TurnThreshold` aim-point jumps — both OFF on the
  converging path. HONEST SCOPE
  (in the KDoc): heuristic-anticheat mode, off the GCD grid, statistics not
  fitted to a recording — for Grim/Shard-class targets Multipoint/Clone
  remain the answer (the Shard smoother itself was removed 2026-09-02, see Sloth). Invariant: on `entity == null` every feature is off and the
  hand-back converges monotonically with a minimum step (release depends on it).
  Registered in `RotationsValueGroup` after Acceleration.
- `utils/aiming/features/processors/anglesmooth/impl/MultipointAngleSmooth.kt` —
  rotation mode driven by the MEASURED statistics of one real player's aim
  (11 470 recorded combat ticks at sensitivity 0.5, one mouse count = 0.15°), not
  by a physics model. Per tick: a pause/movement state machine with heavy-tailed
  dwell times (`P(L >= n) = n^-tail`) decides whether the hand moves at all, a
  gain curve on the remaining angle sets the step (0.22 of the remainder while
  wide, a ~1.3° plateau, 0.46 of it inside ~3° — the player commits instead of
  asymptoting), a log-normal spread widens it, and small steps are sometimes
  dropped so the measured DIP through 1-4 counts survives. Gain is further scaled
  by distance (tenfold: 0.30 inside three blocks down to 0.03 at 6-7) and by the
  attack cooldown (1.47× as the weapon returns), both measured.
  **The step is a process with velocity, not an independent per-tick draw** — this
  is the load-bearing part and the reason for the rewrite. Real aim autocorrelates
  at 0.585 / 0.263 / 0.121 (yaw, lags 1-3) and reverses direction on 21.8 % of
  ticks; a per-tick draw gives a flat ~0.29 and 10 %, and a discriminator separates
  it on that alone (a boosted tree gave direction reversals 49 % of its importance
  and the lag-1 terms another 23 %, while the already-matched step-size marginals
  contributed almost nothing). The measured decay is FASTER than any single-pole
  filter and at a constant ratio of 0.45, so the velocity is ARMA(1,1)
  (`Momentum` 0.45, `Carry` 0.65) fed by alternating over/under submovements
  (`StrokeRate`, `StrokeSwing`) — noise enters the intent, never the output, or it
  breaks the correlation it is supposed to carry. Every default is a measured
  number; the KDoc lists which statistic each reproduces.
  Registered in `RotationsValueGroup`, shows up in KillAura's AngleSmooth choices
  as "Multipoint". Invariants, do NOT regress: output is quantized to a whole
  number of `RotationUtil.gcd` and returned `isNormalized = true` (a real mouse
  cannot emit a fraction of a count, so `Rotation.normalize`'s sub-quantum dither
  would be the tell) — which is also why it sets `suppressesPostProcessors`,
  since Fail/ShortStop/Jitter would push the result back off the grid. On the
  reset path (`rotationTarget.entity == null`) the pause length is capped, the
  swing and the skip are OFF and only the component of the carried velocity that
  closes the residual is let out, plus a movement tick always spends at least one
  count — so the residual strictly decreases whatever the velocity state was when
  the fight ended; without that `RotationManager` never reaches zero and the
  silent rotation is never released.
  2026-08-26 additions (behavioural audit vs the same recording): visuomotor
  delay line + interception lead (`Reaction`/`Lead`/`LeadWindow` — the player
  lags the target by ~3 ticks and never leads; defaults INFERRED from
  the since-removed ShardAngleSmooth's measured delay+lead sweep, not re-simulated), `Deadzone`
  (stop short of the exact anchor instead of parking on it to within a count),
  turn-reaction freeze on ≥`TurnThreshold` aim-point jumps (with a refractory,
  never on first acquisition), and a smooth soft-cap on the intent tail
  (`SOFT_KNEE`/`SOFT_RANGE` — a hard clamp would spike the delta histogram at
  the cap). ALL FOUR are OFF on the converging path — keep it that way, they
  must never delay or stall the hand-back.
  Do NOT "improve" the tracking tightness: it looks loose because the player is
  loose. Measured, the player's crosshair is within 3° of box centre on 2.1 % of
  ticks, the view ray is inside the hitbox on 44.5 % of melee ticks, and the aim
  LAGS the target by 3 ticks (~150 ms visuomotor latency — cross-correlation
  minimum at k = −3, rising monotonically toward the target's future). Predictive
  lead is a tell in the opposite direction. The pre-rewrite version scored better
  on hitbox-hit only because its clamp could not overshoot, so it parked on the
  target — which is exactly the tell being removed, and it showed up
  independently in all three statistics.
- `anglesmooth/impl/SlothAngleSmooth.kt` — "Sloth", port of the Volon/InjectClient aura
  rotation (`SlothRotation.java` + the `AntiCheatEvasion`/`RotationStorage`/`GCDUtil` bits it
  runs through; source zip `C:\Users\caves\Downloads\InjectClientReady.zip`). REPLACED
  `ShardAngleSmooth` in `RotationsValueGroup` (2026-09-02, user's request; Shard file deleted).
  Mechanism: a damped spring per axis (`v += diff·k − v·d`, velocity-capped) → second
  exponential smoother → standing four-sine wobble added as an OFFSET, aim = box centre +
  2-tick velocity lead + small random in-box offset re-rolled at random; reaction hold of
  12–230 ms on a new target; W held / closing on the target halves stiffness and speed cap.
  LOAD-BEARING: the original runs at a fixed 240 Hz from the render hook
  (`MinecraftClientMixin.render`, `EventGameUpdate`), NOT per tick — every constant is per
  1/240 s, so the port runs `SUBSTEPS = 12` sub-steps inside each tick. Do not "simplify" it to
  one spring step per tick; the dynamics change completely. Grid: per sub-step TRUNCATING snap
  onto `RotationUtil.gcd` (the original's `% gcd`, then its fixed-0.15° `GCDUtil` rounding),
  `isNormalized = true`, `suppressesPostProcessors`, `derivesTargetFromEntity`. Deliberately
  NOT ported (documented in the KDoc): the post-hit pitch flick (dead code — `Aura.attack()`
  calls the WhiteRise/Sloth `onAttack` hooks swapped), the gliding speed ladder (unreachable
  branch), the ElytraTarget prediction. Invariant: with `entity == null` it is a linear
  `ReturnSpeed` return, grid-truncated with a guaranteed one-count step — keep the hand-back
  monotone. HONEST SCOPE: heuristic, nothing fitted to a recording, no visuomotor delay, leads
  the target — a heuristic-anticheat mode, not a Shard/Grim-AI answer.
- `deeplearn/clone/` + `misc/clonerecorder/ModuleCloneRecorder.kt` +
  `anglesmooth/impl/CloneAngleSmooth.kt` — recurrent per-player aim clone (schema/data v5).
  **v5 is intentionally incompatible with earlier recordings and models.** Recorder invariants:
  only target-present runs; every saved segment is within 40 ticks of a real, uncancelled vanilla
  attack against the same tracked entity; off-GCD rows are hard boundaries; sustained slow
  turn-aways are removed and split, while fast emergency turns are retained. Model invariants:
  target id changes zero angular velocity and set `TargetChanged`; current GCD and target box size
  are inputs; movement is one four-state joint hurdle plus a correlated bivariate mixture; attack
  is conditioned on and delayed with the same sampled movement; quantization and finite checks live
  inside `CloneModel.Session`. Every consumer owns a separate session — never move GRU state back
  onto shared `CloneModel`. Targetless runtime ticks reset immediately, matching training sequence
  boundaries. KillAura forces effective `RotationTiming.NORMAL` while Clone is selected, and the
  smoother must respect the caller's visible/raytraced target point. `improve` keeps both the old
  normalization and pinned split, assigns new sequences to training, stages output before publish,
  and must never save non-finite or partially calibrated weights. Eval must reproduce the one-tick
  pending action/click pair, seed both Kotlin and DJL RNGs, and keep discriminator windows
  non-overlapping.
- `anglesmooth/impl/CloneVrockAngleSmooth.kt` — "CloneVrock": a `CloneAngleSmooth` subclass whose
  only difference is its defaults (Temperature 0 = deterministic mean of the learned mixture,
  DriveClicks on). Same model files, same session, same one-tick action buffer, same GCD grid.
  It exists to trade the sampled Clone's detectability for hit rate the way the Rockstar
  "neuro" aim assist does (one deterministic delta per tick, no sampling). `CloneAngleSmooth`
  is `open` and takes its name/aliases/defaults as constructor parameters for this — add
  variants that way, never by copying the class, so every `is CloneAngleSmooth` gate in KillAura
  (forced NORMAL timing, model-driven clicks, fake-swing-on-miss) covers them automatically.
  `CommandClone.liveClone()` reads the *selected* clone variant for `.clone eval`; scoring while
  CloneVrock is active reports the deterministic policy, not the sampled one.

## CrystalAura: the doctrine it was built under

Written 2026-09-06/07 from scratch at the user's request. These are not style preferences — every
one of them was paid for by a bug this build actually had. Read them before changing the module.

**1. The standard is what a perfect player would do.** The user's framing: a perfect player can
place 30 crystals a second, but cannot send an incorrect packet. So there are no artificial
delays — the ONLY throttles are `Place.Delay` and `Break.Delay`, both default 0 — and no
self-imposed slowness that vanilla does not impose. Where the module deliberately does something
a real client cannot, that is a NAMED opt-in setting, off by default, with the deviation spelled
out in its KDoc (`ThroughBlocks`, `SameTick`, `IdPredict`; `IgnoreMissTime` is the one such
setting that defaults ON, because `missTime` is a client-side input lockout no server reads).
Do not add a hidden deviation. Do not add a delay to "be safe".

**2. Vanilla is the specification, and it is READ, not remembered.** Every mechanic carries a
`path:line` citation into the decompiled 26.1.2 sources, in the KDoc next to the code that
depends on it. Never derive a mechanic from memory, from another client's implementation, or
from what "everyone knows" about Minecraft. Several of this module's hardest bugs were
mis-remembered mechanics, and several of its best decisions came from finding that the real code
says the opposite of the folklore.

**3. Vanilla is also the test oracle.** `FakeBlockGetter` implements `BlockGetter` so the tests
compare `ClipCore` against the REAL `BlockGetter.clip`; the exposure cross-check calls the real
`ServerExplosion.getSeenPercent`. Prefer a test that runs vanilla's own code over a test that
asserts numbers a human typed. Where the oracle is another re-implementation rather than vanilla
(the damage stages in `AuraDebug`), say so — a shared misconception passes silently.

**4. Anticheat rules come from the checks' source, not from guesses.** Every rule in the KDocs
names the check and its lines. This is how the module learned that Grim evaluates a rotation
AFTER the flying packet (so aim and act can share a tick) and that it does NOT trace occlusion
(so `ThroughBlocks` is legal). Both facts contradicted the cautious assumption that was in the
code first, and both were worth a large speed-up.

**5. Measure before you fix.** 2026-09-07 cost a whole investigation to a "the damage calc is
broken" report: three plausible hypotheses in a row were wrong, and the answer came from one line
of `Debug` output showing `arm=0` — the SERVER was hiding the victim's equipment; the formula was
never at fault. The `Debug` line prints `arm` / `tgh` / `prot` / `res` for exactly this reason.
Read the model's INPUT before suspecting its arithmetic.

**6. Exactness over reach.** Never widen a tolerance to make an action land. Grim's `flagBuffer`
answers a single post-flying miss by CANCELLING the next ten interactions, so an action that does
not provably hit must send nothing and retry next tick. "Almost aimed" is worse than idle.

**7. Ticks are the scarce resource.** At most one attack and one use per tick, attack first, and
digging takes the whole tick (`PacketOrderI`). A plan that cannot execute costs exactly as much
as a wrong one, which is why the searches verify that a target can be AIMED at before committing
to it — a miner that locks onto an unreachable cell does not merely fail, it starves the aura.

**8. Process: separate the writing from the judging.** Code was written by agents on disjoint
files; correctness was checked by SEPARATE read-only audit agents, one concern each, told to cite
`path:line` and to report "NOT FOUND" rather than guess. Those audits found defects the authoring
pass was structurally unable to see. When an audit's conclusion contradicts the brief it was
given, the audit usually wins — but verify its citations, because line numbers drift.

## Project

- Fabric mod fork of **LiquidBounce** (Minecraft `26.1.2`, Fabric, Kotlin).
- Sources: `src/main/kotlin` (most code) and `src/main/java`.
- `src-theme/` — web (Svelte) HUD/ClickGUI theme sources.
- Navigation engine: `utils/navigation/pathing/` (`NavService`; the old
  `pathfinder` package is gone). It has its own suite under `src/test`.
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

- **Toolchain: JDK 25** (`gradle/libs.versions.toml` → `jdk = "25"`,
  toolchain pinned). If Gradle picks up a wrong PATH java, point
  `JAVA_HOME` at a JDK 25 explicitly. PATH java is 21; a JDK 25 lives at
  `C:\Users\caves\.jdks\jdk-25.0.4.1+1` (verified 2026-09-02):
  `$env:JAVA_HOME = "C:\Users\caves\.jdks\jdk-25.0.4.1+1"; .\gradlew.bat ...`
- **This checkout has no `.git` (2026-09-02):** `build` fails on
  `generateGitProperties` ("No Git repository found"). The user's decision is
  to skip it: always add `-x generateGitProperties`. Working command:
  `.\gradlew.bat build -x detekt -x test -x generateGitProperties --console=plain`
- **Node for the theme:** Node 24 (`C:\Program Files\nodejs`, installed
  2026-09-02) builds `src-theme` fine (vite 6.4.2 needs `^18 || ^20 || >=22`).
  A shell started before the install has a stale PATH — prepend it by hand:
  `$env:Path = "C:\Program Files\nodejs;" + $env:Path`. Only if node is truly
  unavailable, `-x bundleTheme` still yields a jar with the previously bundled
  theme zip from `src-theme/resources/resources/liquidbounce/themes/`.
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
- Plain `.\gradlew.bat build` currently **fails on `detekt`** on ~162
  pre-existing issues, the bulk of them in `utils/navigation/pathing/**` and
  `src/test`. This does not affect the jar; the `:jar` task runs before
  detekt. Always pass `-x detekt -x test` to get a clean jar build. Because
  the baseline is not clean, "detekt fails" tells you nothing about your own
  change — grep its output for the files you touched instead:
  `.\gradlew.bat detekt --console=plain 2>&1 | Select-String 'YourFile'`.
  Known-inherited in files you are likely to edit: `CloneAngleSmooth.process`
  length, `CloneEval`/`CommandClone` function counts.
- `-x test` skips a REAL suite (`src/test/**`: pathing, clone pipeline,
  aiming/math utils, ...). When you touch code that has a matching test
  class, run it targeted:
  `.\gradlew.bat test --tests "net.ccbluex.liquidbounce.<pkg>.*" --console=plain`.
  (Full-suite baseline health has not been verified — run targeted.)
- CometRenderer (`com.ferra13671:crm`) is commented out in
  `build.gradle.kts` (~line 122, artifact not available). Do not
  un-comment it as a side effect of an unrelated build fix.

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

**Check the game is closed before copying.** The JVM keeps the mod jar open, so
overwriting it corrupts every class not yet loaded. It surfaces later as
`RuntimeException: Failed to load class file for '<some LB class>'` caused by
`ZipException: ZipFile invalid LOC header (bad signature)`, and the named class
is just whatever loaded next — it points nowhere near the real cause (bitten
twice: 2026-07-31, 2026-08-01). Do NOT test this by process name — Gradle's own
daemon is a `java` process and gives a false positive right after a build. Ask
the file system whether the jar is held instead:

```powershell
$dst = "C:/Users/caves/AppData/Roaming/PrismLauncher/instances/LB/minecraft/mods/LBnew-0.38.1.jar"
$locked = $false
if (Test-Path $dst) {
  try { $fs = [System.IO.File]::Open($dst, 'Open', 'Write', 'None'); $fs.Close() } catch { $locked = $true }
}
```

## Git

- Remotes: `origin` = GitHub (`cavestoru-jpg/LBnew`), `gitlab` = GitLab
  (`cavestoru-jpg/lb`). **Push to `origin main` automatically** once a commit
  exists — do NOT ask (user's rule, 2026-07-31). Push to `gitlab` ONLY when
  explicitly requested.
- Commit style (match history): conventional, scoped — `feat(ModuleName): ...`,
  `fix(ModuleName): ...`, `docs(AGENTS): ...`, `chore: ...`. One commit per
  logical change (e.g. module port, hardening pass, docs) — do not bundle
  unrelated modules into one commit.
- The user expects finished work to end committed and pushed. Ask before every
  `git commit` (rule of this workspace), even if they approved it for a previous
  task — but once the commit is made, `git push origin main` follows without a
  second confirmation.

## Reproducing UI from reference screenshots (unbiased-agent forensics)

When the task is "make it look exactly like this screenshot", do NOT eyeball
the reference yourself while holding your own implementation in context —
you will see what you built, not what is there (confirmed failure mode:
the first two HellhitHud TargetHUD attempts, 2026-08-03, both "looked right"
and were both wrong).

Proven workflow instead:

1. Launch a FRESH agent (general-purpose) whose prompt contains ONLY the
   image path — zero context about the feature, prior attempts, or what the
   UI is for. Ask for a forensic spec "another person could rebuild from
   without seeing the image".
2. Have it upscale the image 4-6x (nearest-neighbor + smooth, via PIL in
   the scratchpad) and SAMPLE exact pixel colors (`getpixel`) instead of
   estimating; require bounding boxes in px for every element, spacings,
   radii, and an explicit "ambiguities" list with alternate readings.
3. Implement from that spec's numbers (convert device px -> gui units by
   the screenshot's guiScale, usually /2), not from your memory of the
   picture. Where the spec lists an ambiguity, pick the conservative
   reading and tell the user what was left out.

What this catches that self-reading misses: translucency (a "brown" panel
was black-over-wood), bars disguised as underlines, engraved 2x2 grids read
as icon rows, frameless icons read as slots, and font sizes ~2x smaller
than assumed.

## Splitting large modules for parallel agent work

Modules growing past ~1000 lines should be split into a per-module package
so multiple agents can edit different concerns in parallel without file
conflicts. Two live patterns:

**Class-based split** — see `modules/combat/crystalaura/`: hub object plus
collaborating classes in subpackages (`calc/`, `scan/`, `aim/`, `exec/`, `mine/`,
`state/`, `render/`). This is the pattern to copy; prefer it whenever the
concerns carry real state of their own, which is almost always.

**Extension-function split** (both modules that used to demonstrate it were
deleted on 2026-09-07; the recipe still applies when all state must stay on
one object):

- One hub file: the `object` declaration, ALL
  settings/value groups, public hooks, ALL state fields (single source of
  truth), event handlers, small shared helpers, KDoc documenting which file
  owns what.
- Sibling files per concern (`<Module>Place.kt`, `<Module>Break.kt`, ...): logic
  as `internal fun <ModuleObject>.<name>(...)` extension functions
  (Kotlin objects can't span files). Widen `private` → `internal` on
  settings/state the extensions touch; keep `private set` unless an
  extension must write the field.
- Update the `ModuleManager` import and every cross-module import after the
  move (grep the old fully-qualified name).
- Such splits must be PURE moves (plus visibility/import adjustments) —
  no logic edits, no renames; verify with `compileKotlin`.

## Adding a new module

- Location: `features/module/modules/<category>/`; register in
  `ModuleManager.kt`. Past ~1000 lines, split per the section above.
- Use the existing idioms: Value DSL (`boolean`/`float`/`int`/`enumChoice`/
  `tree(...)`) and `handler<Event> { }` like neighboring modules. KDoc
  header: source of the module (ported from X / original) + Grim-relevant
  design decisions naming the checks they address.
- Packets only through sanctioned APIs (Porting checklist, item 2).
- If the module sends packets, it is NOT done until it passes a Grim audit:
  map its full packet surface, read the relevant check sources in the Grim
  clone (swarm of read-only agents works well — one per check family),
  fix, re-verify with `compileKotlin`. Then record the resulting invariants
  in the Porting section.

## Cross-cutting gotchas

- `Rotation.normalize()` does NOT snap to the exact sensitivity-GCD grid
  anymore (that got detected): deltas are grid-rounded and then dithered with
  ±5–40% sub-quantum triangular noise; zero deltas stay zero (no spurious rot
  packets). The reset hand-off still lands exactly on the real rotation via
  `isNormalized = true` (`realRotationContinuousWith`) — keep that bypass
  intact when touching the reset path.
- `PacketEvent` can fire on the NETTY thread (both directions): never touch
  the world or send game packets there — enqueue to a
  `ConcurrentLinkedQueue` and drain on the tick handler (pattern:
  `crystalaura/net/PacketIntake`, drained at the head of the aura's PLAN step).
- `GameTickEvent` fires at HEAD of `Minecraft.tick()`;
  `RotationManager.update()` runs on it with `FIRST_PRIORITY`, so a rotation
  requested in tick N reaches the wire in tick N+1's move packet. Anything
  that needs the aim on the wire BEFORE acting must gate on
  `RotationManager.serverRotation` (settled gates), not on when the target
  was set.
- Slot changes: only `inventory.selectedSlot = x` +
  `interaction.ensureHasSentCarriedItem()` (the vanilla tracker dedups; a
  raw `ServerboundSetCarriedItemPacket` desyncs `carriedIndex` → Grim
  BadPacketsA duplicates). `MixinMultiPlayerGameMode` redirects the
  tracker's slot source to `SilentHotbar.serversideSlot` while another
  module holds a SilentHotbar state — check it before assuming your slot
  goes out.
- Outgoing `PacketEvent` fires synchronously on the sending thread, so a
  plain boolean guard around the module's own sends is a valid self-filter
  (pattern: SpeedMine `internalSwap`).
- One Grim tick-window closes on flying/`CLIENT_TICK_END`: multiple module
  actions inside one tick-handler pass share one window — this is what the
  per-tick mutexes and <40 ms timestamp gates between CrystalAura and SpeedMine
  protect (`ModuleCrystalAura.lastActionMs`). Relative handler order BETWEEN modules is undefined — use
  timestamps, not per-tick flags, for cross-module window checks.
- Sources are UTF-8 without BOM. Never round-trip ANY source file through
  PowerShell `Get-Content`/`Set-Content` (PS 5.1 re-encodes to ANSI and/or
  adds a BOM) — the ClickGUI warning generalizes to the whole tree. Use
  the Read/Edit/Write file tools.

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
- **DELETED (2026-09-07):** the OpenMio-based `combat/autocrystal/`, the catlean-based
  `combat/crystal/` (AutoCrystal + AutoBasePlace) and the upstream `combat/crystalaura/` are all
  GONE, replaced by the original `combat/crystalaura/` module in the map above. Their Grim notes
  named the right checks, but nothing in this repo implements them any more — do not resurrect
  the invariants from git history; the current module's KDocs are authoritative.
- `ModuleSpeedMine.kt` is a port of HellHit's `SpeedMine.kt` (`C:\Users\caves\Downloads\SpeedMine.kt`),
  Grim-audited the same way. Invariants, do NOT regress: ABORT_DESTROY_BLOCK always
  `Direction.DOWN` with an `abortSent` per-action flag (vanilla never sends the real
  face — PositionBreakB; no duplicate ABORT — WrongBreak); START-only for insta-break
  blocks (AirLiquidBreak); swing before every START (NoSwingBreak); FINISH→START ≥ 300 ms
  and the `estFastBreakBalance` budget mirroring Grim's finish branch (FastBreak — this
  is what makes factor > 1 sustainable); DAMAGE mode is a per-block micro-boost capped to
  never save a whole tick; replace places via RotationManager (RotationPlace/PacketOrderI);
  NCP_AIR and doubleMine are documented NOT-for-Grim (FastBreak/AirLiquidBreak/MultiBreak
  are inherent to their design). Cross-module arbitration (rewritten 2026-09-07 when AutoCrystal
  was deleted): it takes the `MiningClaim` before its first START, so a single active dig pos is
  enforced against EVERY digger in the client (WrongBreak), and it defers its own packets while
  `ModuleCrystalAura.lastActionMs` puts the aura inside this tick window — a wall clock, because
  handler order between modules is undefined and a per-tick flag cannot see it (PacketOrderI).
- `ModuleAnchorOptimizer.kt` (+ shared `utils/combat/autoanchor/` helpers) — fully automatic
  respawn-anchor charge/detonate cycle, Grim-audited 2026-08-26 against the clone (swarm audit,
  checks quoted from source). Invariants, do NOT regress: everything (swap, place, swing, restore)
  is emitted at the HEAD of the client tick (`RotationUpdateEvent`) — before vanilla's sneak/sprint
  ENTITY_ACTION and this tick's flying, so a Grim window never reads `[use, swap]` (PacketOrderE/F)
  and nothing lands between a flying and CLIENT_TICK_END (PacketOrderO/Post); swaps only via
  `ensureHasSentCarriedItem` (vanilla tracker dedup — BadPacketsA is SESSION-scoped on the
  announced slot, never re-announce the same one); at most one interaction and one swap per tick,
  paced on the ATTEMPT; the action fires only when a raytrace of `serverRotation` lands on the
  anchor (stricter than RotationPlace's full-cube candidate set) and the DuplicateRotPlace gate
  passes — `RotationConvergenceTracker` mirrors that check's YAW-delta logic (`deltaX > 2`
  repeated within 1e-4 across placements; the pre-2026-08-26 pitch-based version was a mis-port
  from echo); hard stands: never act while `isUsingItem` (MultiActionsE flags the swing, offhand
  use bypasses its slot comparison), full yield to KillAura with a live target (MultiActionsF:
  block + entity interact in one window), stand down while SilentHotbar is modified by another
  module (the carried-item announce would carry the enforced slot, not ours), no acting from
  vehicles (MultiActionsG). The OnTick rotation timing is documented NOT-for-Grim (TickTimer
  counts flyings per CLIENT_TICK_END on 1.21.2+ — non-experimental, setback on first violation;
  Timer books +100 ms balance per use; the 1.17 duplicate-position exemption is gone for 1.21+).
  2026-09-02: the damage model (MinDamage/MaxSelfDamage/AntiSuicide/TargetRange/IgnoreDamage)
  was REMOVED on the user's decision — it rejected nearly every anchor in reach. "Own anchor"
  (`OwnOnly`, replaces `FreshOnly`) is decided from the WORLD, not from the packet: an anchor is
  ours because the CLIENT said so: `MixinBlockItem` injects at the RETURN of
  `BlockItem.place(BlockPlaceContext)` and fires `ClientBlockPlaceEvent(pos, block, hand)` for the
  local player's own client-side placement, carrying `BlockPlaceContext.getClickedPos()` — the cell
  vanilla actually wrote, with the "replaced the clicked block" case already resolved. Nothing is
  derived from the packet any more. Verified in 26.1.2: `MultiPlayerGameMode.performUseItemOn` calls
  `ItemStack.useOn` client-side, `BlockItem.useOn` builds a `BlockPlaceContext` and calls `place`,
  and `Items.RESPAWN_ANCHOR` is a plain `BlockItem` (registered with `registerBlock`). The mixin
  filters `isClientSide` (so singleplayer's integrated server does not double-report) and
  `getPlayer() == mc.player`.
  Four dead ends, do not revisit any: (1) re-deriving the cell from the outgoing
  `ServerboundUseItemOnPacket`'s clicked face — two candidates, one wrong, plus a hand test that
  cannot see a stack the prediction already consumed; (2) claiming inside that packet handler from
  the client's prediction — needs the block to exist the instant the packet leaves, and did NOT work
  on at least one server; (3) vouching for an anchor that merely APPEARED with "a respawn anchor is
  in hand" — claims every anchor an OPPONENT places in reach; (4) the original scan-volume freshness
  heuristic. Keep two properties of the current shape: the event's cell goes into
  `pendingPlacements` (armed for `INTENT_WINDOW_TICKS`) rather than straight into `ownAnchors`,
  because the event fires on the PREDICTION and `pruneOwnAnchors` would drop it if the server
  reverts — waiting for the anchor to be standing there also survives a rejected-then-resent
  placement; and pending cells are checked DIRECTLY, never through the anchor scan, since routing
  them through it tied a placement to the scan cube and the previous tick's cube (a step sideways
  drops a cell near the edge of reach, a lowered `Range` drops it outright).
  `AnyDimension` overrules the server-supplied `RESPAWN_ANCHOR_WORKS` stand-down — first thing to
  try when the module is silent on one server only. `Debug` names every rejection/pause, and prints
  "we placed an anchor at …" and "own anchor confirmed at …" unthrottled — that pair splits "the
  client never placed" from "the block never survived", so keep it.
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

## Shader ESP (ported from `C:\Users\caves\Music\hawen-output`)

ESP module: `features/module/modules/render/esp/ModuleESP.kt`; modes in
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
`features/module/modules/render/clickgui/LeetClickGuiScreen.kt` (~2400 lines).
Opened by `ModuleClickGui.kt` when its `Renderer` value is `Native` (default);
`Browser` opens the legacy JCEF web UI. **Style guide: `LEET_STYLE.md` in the
same directory — read it before any native-GUI UI work** (colors, geometry,
widgets, animation system, input model, measure/draw contract, checklist).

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
  capture (badge shows `...`; next key OR MOUSE BUTTON binds, ESC cancels the
  capture, Delete/Backspace unbinds). Expanded card:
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
- All animations share ONE easing (`easeInOutCubic`); durations are 100–200 ms
  (micro-interactions 100–150, reveals 150–200). Animated: GUI open/close
  (ESC starts close; `tick()` really closes after `CLOSE_MS`), module
  expand/collapse (progress map, height scissored), card fill + name/desc
  color lerps (universal `watchColor` resolved-color watcher — covers
  hover/enable/expand variants), dropdown/color-picker/group-box reveals
  (height scissor, per-Value progress maps), checkbox toggle, category
  switch content intro + category icon lerp, search focus border,
  bind-capture badge, dropdown item hover, MultiChoice pick feedback,
  expand-icon morph (driven by the card's own eased progress).
  Hits below an animated scissor bottom are NOT clickable (`Hit.clipBottom`).
- Scroll is smoothed (`scrollTarget` + exponential settle ~150 ms) and snaps
  to the device-pixel grid at rest — the ONLY non-easeInOutCubic motion;
  the snap is mandatory so resting text stays pixel-crisp.
- Ctrl+wheel zoom (`uiScale` 0.5–1.6) stays PIXEL-CRISP because the zoom is a
  translate+scale whose translation is snapped to the device pixel grid at
  rest (`curTx/curTy` rounded by `dpr`); `WatermarkFont` glyph quads then land
  exactly on device pixels. Text density = `guiScale * uiScale` (atlases are
  rasterized at the zoomed size). Mouse mapping via `toVirtualX/Y` uses the
  same per-frame `curScale/curTx/curTy`.
- UI state (selected category, expanded set, expand progress, open dropdowns/
  pickers, scroll, search, zoom) persists across GUI reopenings in the
  `private companion object`.

### Virtual GUI category (native-only settings)

- An UNREGISTERED `ModuleCategory("gui")` sentinel is pinned to the bottom of
  the rail (gear icon, asset tag `settings`). Its content pane renders settings
  of the native GUI itself as a `List<GuiSettingEntry>` (a new setting = one
  list entry). Because the sentinel is never registered in `ModuleCategories`,
  the browser GUI (which learns categories from module serialization) never
  sees it — do NOT register it.
- Pane persistence lives in `LeetClickGuiSettings.kt` (same package), stored
  as `clickgui-native.json` in the config root via `fileGson`, lazy-loaded,
  saved on change. Native-only: no ConfigSystem values, nothing leaks to the
  browser GUI. First setting: per-category Solar icon style (bold, linear,
  outline, line-duotone, bold-duotone, broken).
- Styled icons resolve to `textures/clickgui/<tag>/<style>.png` with the flat
  `<tag>.png` (bold) as fallback; existence is probed once per styled name via
  `Icons.has` (separate cache — the texture cache negative-caches permanently).

### Gotchas

- Fonts: `WatermarkFont.BRAND`/`TEXT` (bundled Inter) only bake ASCII +
  Cyrillic — fancy glyphs (─ ≡ ▾ ·) render as `?`. Use ASCII in UI strings.
- The file is UTF-8 WITHOUT BOM. Do not edit it with PowerShell
  `Get-Content`/`Set-Content` (PS 5.1 mangles encoding + adds BOM); use
  proper editor tooling only.
- `ClientModule.bindValue` is statically `Value<InputBind>` (not `BindValue`)
  because of its builder chain — type `pendingBind` accordingly.
