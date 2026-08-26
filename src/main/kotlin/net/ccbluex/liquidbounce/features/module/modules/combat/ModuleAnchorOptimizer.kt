/*
 * This file is part of LiquidBounce (https://github.com/CCBlueX/LiquidBounce)
 *
 * Copyright (c) 2015 - 2026 CCBlueX
 *
 * LiquidBounce is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * LiquidBounce is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE. See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with LiquidBounce. If not, see <https://www.gnu.org/licenses/>.
 */
package net.ccbluex.liquidbounce.features.module.modules.combat

import net.ccbluex.liquidbounce.config.types.group.ToggleableValueGroup
import net.ccbluex.liquidbounce.event.events.RotationUpdateEvent
import net.ccbluex.liquidbounce.event.events.WorldRenderEvent
import net.ccbluex.liquidbounce.event.handler
import net.ccbluex.liquidbounce.features.module.ClientModule
import net.ccbluex.liquidbounce.features.module.ModuleCategories
import net.ccbluex.liquidbounce.features.module.modules.combat.AnchorRotationsValueGroup.AnchorRotationTiming.GRIM_SNAP
import net.ccbluex.liquidbounce.features.module.modules.combat.AnchorRotationsValueGroup.AnchorRotationTiming.NORMAL
import net.ccbluex.liquidbounce.features.module.modules.combat.AnchorRotationsValueGroup.AnchorRotationTiming.ON_TICK
import net.ccbluex.liquidbounce.features.module.modules.combat.AnchorRotationsValueGroup.AnchorRotationTiming.SNAP
import net.ccbluex.liquidbounce.features.module.modules.combat.killaura.ModuleKillAura
import net.ccbluex.liquidbounce.render.drawBox
import net.ccbluex.liquidbounce.render.engine.type.Color4b
import net.ccbluex.liquidbounce.render.renderEnvironmentForWorld
import net.ccbluex.liquidbounce.render.withPositionRelativeToCamera
import net.ccbluex.liquidbounce.utils.aiming.RotationManager
import net.ccbluex.liquidbounce.utils.aiming.data.Rotation
import net.ccbluex.liquidbounce.utils.combat.autoanchor.AnchorAimSearch
import net.ccbluex.liquidbounce.utils.combat.autoanchor.RotationConvergenceTracker
import net.ccbluex.liquidbounce.utils.client.SilentHotbar
import net.ccbluex.liquidbounce.utils.client.chat
import net.ccbluex.liquidbounce.utils.combat.shouldBeAttacked
import net.ccbluex.liquidbounce.utils.entity.getDamageFromExplosion
import net.ccbluex.liquidbounce.utils.inventory.Slots
import net.ccbluex.liquidbounce.utils.kotlin.Priority
import net.ccbluex.liquidbounce.utils.world.respawnAnchorWorks
import net.minecraft.client.multiplayer.ClientLevel
import net.minecraft.core.BlockPos
import net.minecraft.network.protocol.game.ServerboundMovePlayerPacket
import net.minecraft.world.InteractionHand
import net.minecraft.world.InteractionResult
import net.minecraft.world.entity.Entity
import net.minecraft.world.entity.LivingEntity
import net.minecraft.world.item.BlockItem
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.Items
import net.minecraft.world.level.ClipContext
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.level.block.RespawnAnchorBlock
import net.minecraft.world.level.block.state.BlockState
import net.minecraft.world.phys.AABB
import net.minecraft.world.phys.BlockHitResult
import net.minecraft.world.phys.HitResult
import net.minecraft.world.phys.Vec3
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.min

/**
 * AnchorOptimizer module
 *
 * Fully automatic respawn-anchor detonation: finds an already-placed anchor in reach, charges it
 * with glowstone if it is empty, and detonates it on the next tick.
 *
 * By default ([ignoreDamage]) it does not care what the explosion achieves — no minimum damage, no
 * target needed at all — only that it does not blow US up ([antiSuicide], [maxSelfDamage]). Turn
 * that off to make it a damage-driven combat module that only fires on a real target.
 *
 * **Why "optimizer":** vanilla `RespawnAnchorBlock.explode` always explodes with power `5.0F`,
 * regardless of the charge level — so a second, third or fourth glowstone adds exactly zero damage.
 * The module therefore charges at most ONCE (and not at all when the anchor already carries a
 * charge), which is both the cheapest and the fastest possible cycle.
 *
 * **How the detonation click actually works.** `RespawnAnchorBlock.useItemOn` returns
 * `TRY_WITH_EMPTY_HAND` for any item that is not respawn fuel. That result does NOT mean the hand
 * must be empty — it is the block telling the caller "my item branch did nothing, run my item-less
 * interaction", and `ServerPlayerGameMode.useItemOn` then calls `useWithoutItem` (which explodes)
 * whatever is being held. Its only condition is `hand == MAIN_HAND`, which is why every interaction
 * here goes through the main hand. Two vanilla branches defeat it, and both are gated against:
 * respawn fuel in the OFFHAND on a still-chargeable anchor returns `PASS` instead
 * ([blockedByOffhandFuel]), and sneaking with a non-empty hand skips the block interaction
 * altogether ([canRun]).
 *
 * **Speed.** The whole cycle costs one interaction per tick, which is the vanilla ceiling:
 * - anchor already charged → 1 tick (detonate)
 * - anchor at charge 0 → 2 ticks (charge, detonate)
 *
 * Everything runs on [RotationUpdateEvent], at the head of the client tick: the aim is submitted
 * before `RotationManager.update()` steps it, and the interaction leaves before that tick's movement
 * packet. So the server validates the interaction against the rotation from the previous flying —
 * which is exactly the one [readyHit] gated on, rather than one it never saw.
 *
 * **Anti-flag discipline** (Grim, non-experimental):
 * - *Raytrace* — every interaction re-casts an OUTLINE ray from the eye along
 *   [RotationManager.serverRotation] (what the server actually holds, not what we requested) and
 *   only fires when it lands on the anchor block itself. Wall-clipping or a half-converged aim
 *   simply skips the tick (RotationPlace / PositionPlace).
 * - *No bad packets* — the vanilla `useItemOn` path (so the interaction sequence id is generated
 *   by vanilla's prediction), the swing sent only when vanilla would send it
 *   (`SwingSource.CLIENT`), hotbar changes announced through the vanilla tracker
 *   (`ensureHasSentCarriedItem`, never a duplicate SetCarriedItem), and never an interaction while
 *   a screen is open, while eating or from a vehicle.
 * - *One action per tick* — [actionDelay] is floored at 1 tick because no vanilla client can emit
 *   two use-item packets inside a single tick (MultiPlace / MultiInteractA).
 * - *Packet sub-order* — SetCarriedItem → UseItemOn → Animation, exactly like vanilla. The swap is
 *   only performed AFTER the raytrace gate has passed, so a rejected tick never leaves a stray
 *   held-item change on the wire; and since at most one thing happens per tick, a window reads
 *   `[swap]`, `[swap, use]` or `[use]` and never `[use, swap]` (PacketOrderE).
 * - *One swap per tick* — vanilla resolves the hotbar selection once per tick in `handleKeybinds`
 *   (see [swapTo]).
 * - *DuplicateRotPlace* — gated through the shared [RotationConvergenceTracker].
 * - *FarPlace* — the clicked box is clamped to `blockInteractionRange`.
 * - *MultiActionsF / MultiActionsE* — a block click and an entity attack in one tick window flag
 *   whichever comes second, so the module fully yields to KillAura while it holds a target; and
 *   nothing is ever sent while an item is in use (the swing would flag, and no vanilla client
 *   clicks blocks mid-use anyway).
 * - *SilentHotbar* — while another module enforces a silent slot the carried-item announcement
 *   would not carry ours, so the module stands down entirely.
 *
 * The detonation swap is normally free: the slot restored after charging IS the slot the anchor is
 * detonated with, so a full cycle costs one SetCarriedItem per direction and nothing extra — and
 * zero swaps at all when the anchor is already charged and the main hand holds no glowstone.
 *
 * **Freshness.** With [freshOnly] on (the default) the module only engages an anchor it watched
 * APPEAR, within [maxAge]. The ledger is a per-tick rebuild of the scan volume: a position can only
 * be stamped fresh when it sat inside the PREVIOUS tick's volume *without* an anchor on it, so
 * walking up to an anchor that was already standing there never looks like a placement, and a
 * re-placement on a spot whose anchor just blew up does. The scan keeps running on paused ticks
 * (a mid-pause placement ages from its real tick, not from the end of the pause) and the ledger
 * is dropped wholesale on a world change (same coordinates, different dimension). Freshness gates
 * only the ACQUISITION — once a glowstone has been spent ([committedAnchor]) the cycle always
 * finishes; the commitment survives pauses and ends only when the anchor block is gone.
 */
@Suppress("TooManyFunctions", "MagicNumber", "ReturnCount")
object ModuleAnchorOptimizer : ClientModule("AnchorOptimizer", ModuleCategories.COMBAT) {

    /** Vanilla `RespawnAnchorBlock.explode`: power 5, charge-independent. */
    private const val ANCHOR_POWER = 5f

    /** Vanilla `RespawnAnchorBlock.canBeCharged` stops here. */
    private const val MAX_ANCHOR_CHARGES = 4

    /** Same settle threshold AutoAnchor2 uses for the DuplicateRotPlace gate. */
    private const val ROTATION_SETTLE_THRESHOLD = 1.7f

    /** First-seen stamp for an anchor that entered the scan volume already built. */
    private const val ALREADY_THERE = Long.MIN_VALUE

    /** Score for an anchor accepted with no target to measure it against (see [ignoreDamage]). */
    private const val NO_TARGET_SCORE = 0f

    // ── Reach / targeting ────────────────────────────────────────────────────

    private val range by float("Range", 4.5f, 1.0f..6.0f)
    private val targetRange by float("TargetRange", 10.0f, 3.0f..16.0f)

    // ── Damage model ─────────────────────────────────────────────────────────

    /**
     * Drops the output requirement entirely: [minDamage] stops being checked AND a fresh anchor is
     * detonated even with no valid target anywhere near it.
     *
     * This never relaxes the SELF-damage side — [antiSuicide] and [maxSelfDamage] still hold, so the
     * module can refuse to blow itself up but will happily detonate an anchor that hits nobody.
     */
    private val ignoreDamage by boolean("IgnoreDamage", true)

    private val minDamage by float("MinDamage", 6.0f, 0.0f..36.0f)
    private val maxSelfDamage by float("MaxSelfDamage", 8.0f, 0.0f..36.0f)
    private val antiSuicide by boolean("AntiSuicide", true)

    /** Charge an empty anchor with glowstone. Off: only anchors that already carry a charge. */
    private val recharge by boolean("Recharge", true)

    // ── Freshness ────────────────────────────────────────────────────────────

    /**
     * Only act on an anchor that was seen APPEARING, never on one that was already standing there.
     * Off turns the module into a plain "detonate whatever is in reach".
     */
    private val freshOnly by boolean("FreshOnly", true)

    /** How long an anchor counts as freshly placed after it appeared. */
    private val maxAge by int("MaxAge", 2000, 250..10000, "ms")

    /**
     * Ticks between the charge and the detonation. The floor of 1 is deliberate — two use-item
     * packets inside one tick is a bad packet no vanilla client can produce.
     */
    private val actionDelay by intRange("ActionDelay", 1..1, 1..10, " ticks")

    private val rotations = tree(AnchorRotationsValueGroup)

    // ── Pauses ───────────────────────────────────────────────────────────────

    private object Pause : ToggleableValueGroup(this, "Pause", true) {
        val onMine by boolean("OnMine", true)

        /** Pause below this total health (health + absorption); 0 disables the check. */
        val health by float("Health", 0.0f, 0.0f..36.0f)
    }

    // ── Render ───────────────────────────────────────────────────────────────

    /**
     * Chat-prints the gate that stopped the sequence, throttled to once a second.
     *
     * There are about ten places this module can bail out of silently, and from the outside they all
     * look identical: nothing happens. Without this, "it does not swap" cannot be told apart from
     * "it never found an anchor" or "it never got past the raytrace".
     */
    private val debug by boolean("Debug", false)

    private var lastDebugMs = 0L

    private fun debug(message: String) {
        if (!debug) {
            return
        }
        val now = System.currentTimeMillis()
        if (now - lastDebugMs < 1000L) {
            return
        }
        lastDebugMs = now
        chat("§8[AnchorOptimizer] §7$message", this)
    }

    private val highlight by boolean("Highlight", true)
    private val fillColor by color("FillColor", Color4b(255, 70, 0, 90))
    private val outlineColor by color("OutlineColor", Color4b(255, 170, 60, 160))

    init {
        tree(Pause)
    }

    // ── State ────────────────────────────────────────────────────────────────

    private var activeAnchor: BlockPos? = null
    private var aimAnchor: BlockPos? = null
    private var aimPoint: Vec3? = null
    private var nextActionTick = Int.MIN_VALUE

    /** Slot held before the charge swap; doubles as the preferred detonation slot. */
    private var slotBeforeCharge = -1

    /** Owed hotbar restore, flushed on a later tick (see [flushRestoreIfOwed]). */
    private var pendingSwapBack: Int? = null

    /** Tick of the last emitted SetCarriedItem — vanilla resolves the hotbar once per tick. */
    private var lastSwapTick = Int.MIN_VALUE

    /**
     * Our own tick clock, because `player.tickCount` is NOT one.
     *
     * That field is the age of the player ENTITY, and the entity is rebuilt on respawn, on a
     * dimension change and on reconnect — at which point it restarts near zero while any tick number
     * we stored is still in the thousands. Everything scheduled against it then sits in a future
     * that has already passed: the module reports "waiting 1199 ticks" and never acts again.
     *
     * This counter only ever moves forward for as long as the module is enabled, so a schedule made
     * against it stays meaningful across all three.
     */
    private var clock = 0

    private val rotationTracker = RotationConvergenceTracker()

    /**
     * When each anchor position was first observed to HOLD an anchor, keyed by [BlockPos.asLong].
     * A timestamp of [ALREADY_THERE] marks a position that entered the scan volume already built —
     * we cannot know when it was placed, so it never counts as fresh.
     *
     * Rebuilt against the scan volume every tick: entries outside it are dropped, which both bounds
     * the map and keeps the "was it here last tick?" test exact. A position can only be stamped
     * fresh when it sat inside the PREVIOUS volume without an anchor on it, so walking up to an old
     * anchor can never look like a placement.
     */
    private val anchorFirstSeen = HashMap<Long, Long>()
    private var previousScanCenter: BlockPos? = null
    private var previousScanRadius = 0
    private var previousScanWorld: ClientLevel? = null

    /**
     * Anchor we already spent a glowstone on. Freshness gates ACQUIRING a target, never finishing
     * one — otherwise a short [maxAge] could leave a charged anchor sitting there undetonated.
     */
    private var committedAnchor: BlockPos? = null

    override fun onEnabled() {
        rotationTracker.reset()
        resetSequence()
        committedAnchor = null
        clock = 0
        nextActionTick = Int.MIN_VALUE
        lastSwapTick = Int.MIN_VALUE
        // Everything standing around at enable time is "already there", never freshly placed: with
        // no previous scan volume recorded, the first scan stamps all of it [ALREADY_THERE].
        anchorFirstSeen.clear()
        previousScanCenter = null
        previousScanRadius = 0
        previousScanWorld = null
        super.onEnabled()
    }

    override fun onDisabled() {
        // Never leave the server holding the glowstone slot we swapped in. This is a one-off on
        // toggle with no interaction of ours behind it, so the per-tick swap cap does not apply.
        if (mc.player != null) {
            val owed = pendingSwapBack ?: slotBeforeCharge.takeIf { it in 0..8 }
            if (owed != null && player.inventory.selectedSlot != owed) {
                player.inventory.selectedSlot = owed
                interaction.ensureHasSentCarriedItem()
            }
        }
        pendingSwapBack = null
        slotBeforeCharge = -1
        anchorFirstSeen.clear()
        previousScanCenter = null
        previousScanWorld = null
        resetSequence()
        committedAnchor = null
        super.onDisabled()
    }

    // ── Tick: aim submission (runs before RotationManager.update) ────────────

    @Suppress("unused")
    private val rotationUpdateHandler = handler<RotationUpdateEvent> { _ ->
        clock++

        // Must sample at tick HEAD, before this tick's rotation is applied and sent.
        rotationTracker.update()

        // A committed anchor whose block is gone (detonated by us or anyone else, or broken) is
        // finished business — without this the commitment could dangle forever and exempt a
        // future, unrelated anchor on the same spot from the freshness gate.
        committedAnchor?.let { pos ->
            if (world.getBlockState(pos).block !== Blocks.RESPAWN_ANCHOR) {
                committedAnchor = null
            }
        }

        val runnable = canRun()
        // The scan runs on paused ticks too: the freshness ledger keeps stamping first-seen
        // times while we cannot act, so an anchor placed mid-pause ages from its real placement
        // tick instead of from the end of the pause.
        val anchor = findBestAnchor(score = runnable)
        if (anchor == null) {
            debug(if (runnable) "no usable anchor (${anchorsInRange()} in range)" else "paused: canRun() false")
            releaseSequence()
            flushRestoreIfOwed()
            return@handler
        }

        // GrimSnap needs a runway to walk the aim in over; a freshly spotted anchor has none,
        // so the first interaction on it is armed SnapTime into the future.
        if (anchor != activeAnchor && rotations.rotationTiming == GRIM_SNAP) {
            nextActionTick = maxOf(nextActionTick, clock + rotations.snapTicks)
        }
        activeAnchor = anchor

        val point = resolveAimPoint(anchor)
        if (shouldSubmitAim()) {
            RotationManager.setRotationTarget(
                Rotation.lookingAt(point = point, from = player.eyePosition),
                valueGroup = rotations,
                priority = Priority.IMPORTANT_FOR_PLAYER_LIFE,
                provider = this@ModuleAnchorOptimizer
            )
        }

        if (clock < nextActionTick) {
            debug("waiting ${nextActionTick - clock}t before the next action")
            flushRestoreIfOwed()
            return@handler
        }

        runAction(anchor)
    }

    /** Ticks until the schedule allows the next interaction; 0 once it is due. Read by GrimSnap. */
    internal fun ticksUntilAction(): Int =
        (nextActionTick - clock).coerceAtLeast(0)

    /**
     * Whether the silent aim is fed to [RotationManager] this tick.
     *
     * `Normal` always holds it. `Snap` engages only once the interaction is due (costing a tick,
     * because the aim still has to reach the wire before the raytrace gate opens). `GrimSnap`
     * engages [AnchorRotationsValueGroup.snapTicks] ahead so its stepping lands on the action tick.
     * `OnTick` never engages — it spoofs the rotation around the interaction instead.
     */
    private fun shouldSubmitAim(): Boolean = when (rotations.rotationTiming) {
        NORMAL -> true
        SNAP -> ticksUntilAction() <= 1
        GRIM_SNAP -> ticksUntilAction() <= rotations.snapTicks
        ON_TICK -> false
    }

    /**
     * `OnTick` only: sends a rotation packet carrying the anchor aim, so the interaction that
     * follows is validated against it. [RotationManager] tracks outgoing move packets, so
     * `serverRotation` — and therefore the raytrace gate — picks this up immediately.
     *
     * @return true when a packet actually went out and [restoreRotationOnWire] is owed.
     */
    private fun spoofAimOnWire(anchor: BlockPos): Boolean {
        val aim = Rotation.lookingAt(point = resolveAimPoint(anchor), from = player.eyePosition).normalize()
        network.send(
            ServerboundMovePlayerPacket.PosRot(
                player.x, player.y, player.z,
                aim.yaw, aim.pitch,
                player.onGround(), player.horizontalCollision
            )
        )
        return true
    }

    /** Puts the player's real rotation back on the wire after an `OnTick` interaction. */
    private fun restoreRotationOnWire() {
        network.send(
            ServerboundMovePlayerPacket.PosRot(
                player.x, player.y, player.z,
                player.yRot, player.xRot,
                player.onGround(), player.horizontalCollision
            )
        )
    }

    /**
     * Everything this module sends leaves BEFORE the tick's movement packet, at the head of the
     * client tick.
     *
     * It used to go through [PostRotationExecutor] instead, which was wrong twice over. That
     * executor keeps a SINGLE global priority slot, and `NormalRotationMode` and the block placers
     * write to the same one — whoever writes last in a tick wins, and the loser's action is dropped
     * without a trace. An anchor sequence sharing a tick with any of them simply did not happen,
     * which is what "it does not always swap" was.
     *
     * The second reason is subtler and matters even alone. The gate in [readyHit] tests
     * `RotationManager.serverRotation`, which is the rotation the server had at the END of the
     * PREVIOUS tick. Acting post-move puts this tick's flying — carrying the newly submitted aim —
     * on the wire first, so the server would validate the interaction against a rotation we never
     * checked. Sending ahead of the movement packet makes the two the same rotation by construction.
     *
     * Window shape is unaffected: at most one thing happens per tick, at the head of it, so a window
     * reads `[swap]`, `[swap, use]` or `[use]` and never `[use, swap]` (Grim PacketOrderE).
     */
    private fun flushRestoreIfOwed() {
        // Never yank the hotbar mid item-use: a slot change cancels the player's own eat/drink.
        // The restore just stays owed until the use ends.
        if (player.isUsingItem) return
        pendingSwapBack?.let(::swapTo)
    }

    private fun runAction(anchor: BlockPos) {
        if (!canRun() || activeAnchor != anchor) {
            return
        }

        val state = world.getBlockState(anchor)
        if (state.block !== Blocks.RESPAWN_ANCHOR || blockedByOffhandFuel(state)) {
            releaseSequence()
            return
        }
        // Grim FarPlace: the clicked block must stay inside block-interaction range.
        if (!player.isWithinBlockInteractionRange(anchor, 1.0)) {
            return
        }

        // Grim DuplicateRotPlace: never interact when the last look packet's yaw delta repeats the
        // delta the previous interaction went out with. Checked BEFORE the OnTick spoof — the old
        // order could leave a spoofed flying on the wire with no interaction and no restore behind
        // it (the gate samples tick-head deltas, so it never depends on the spoof).
        if (!rotationTracker.isDuplicateRotPlaceSafe(ROTATION_SETTLE_THRESHOLD)) {
            debug("waiting for the rotation to settle (DuplicateRotPlace gate)")
            return
        }

        // OnTick: put the aim on the wire right now, so the gate below sees it. This is the extra
        // flying vanilla never sends — the mode's documented cost.
        val spoofed = rotations.rotationTiming == ON_TICK && spoofAimOnWire(anchor)

        // Grim RotationPlace / PositionPlace: the ray of the rotation the SERVER holds has to land
        // on the anchor. A half-converged aim or a wall in the way just skips this tick.
        val hitResult = readyHit(anchor) ?: run {
            debug("raytrace: server rotation does not hit the anchor yet")
            if (spoofed) restoreRotationOnWire()
            return
        }

        val charge = state.getValue(RespawnAnchorBlock.CHARGE)
        if (charge <= 0) {
            chargeAnchor(hitResult)
        } else {
            detonateAnchor(hitResult)
        }

        if (spoofed) {
            restoreRotationOnWire()
        }
    }

    /**
     * Charge step. Exactly one glowstone is ever spent: the explosion power does not scale with the
     * charge, so charging past 1 only burns items and ticks.
     */
    private fun chargeAnchor(hitResult: BlockHitResult) {
        if (!recharge) {
            releaseSequence()
            return
        }

        val glowstoneSlot = Slots.Hotbar.findSlot(Items.GLOWSTONE)?.hotbarIndex ?: run {
            debug("no glowstone in the hotbar")
            releaseSequence()
            return
        }

        if (slotBeforeCharge == -1) {
            // An owed restore from an aborted cycle IS the player's real slot — the current
            // selection would be whatever that cycle left in hand (usually the glowstone slot).
            slotBeforeCharge = pendingSwapBack ?: player.inventory.selectedSlot
        }
        if (!swapTo(glowstoneSlot) || player.mainHandItem.item !== Items.GLOWSTONE) {
            debug("swap to glowstone slot $glowstoneSlot blocked (one swap per tick)")
            return
        }

        if (interactWithAnchor(hitResult)) {
            // Glowstone spent — this anchor is now ours to finish regardless of its age.
            committedAnchor = hitResult.blockPos
        }
    }

    /** Detonation step: click the charged anchor with anything that is not respawn fuel. */
    private fun detonateAnchor(hitResult: BlockHitResult) {
        val slot = findDetonationSlot() ?: run {
            debug("no non-fuel detonation slot in the hotbar")
            releaseSequence()
            return
        }

        // Guard against a stale inventory read: glowstone in hand would recharge, not detonate.
        if (!swapTo(slot) || isRespawnFuel(player.mainHandItem)) {
            debug("swap to detonation slot $slot blocked")
            return
        }

        if (interactWithAnchor(hitResult)) {
            // Usually the detonation swap IS the restore. It is not when the pre-charge slot held
            // glowstone or a block item, so owe the restore for a later tick's head-of-tick flush.
            val owed = slotBeforeCharge
            if (owed in 0..8 && owed != slot) {
                pendingSwapBack = owed
            }
            slotBeforeCharge = -1
            // The detonation click ends the commitment (the block-gone validation would catch it
            // next tick anyway; this just keeps the state exact).
            committedAnchor = null
            resetSequence()
        }
    }

    /**
     * Vanilla interaction path: `useItemOn` (which announces the carried item and wraps the packet
     * in `startPrediction`, so the sequence id is always vanilla-correct) and a swing only where
     * vanilla itself swings — an unconditional animation packet would be a bad packet.
     */
    private fun interactWithAnchor(hitResult: BlockHitResult): Boolean {
        // `useItemOn` puts the packet on the wire inside `startPrediction` whatever the outcome, so
        // the tick budget is spent even when the interaction turns out to be a no-op. Pacing on the
        // ATTEMPT rather than on the success is what keeps a rejected interaction from becoming a
        // once-per-tick packet loop.
        nextActionTick = clock + actionDelay.random().coerceAtLeast(1)

        val result = interaction.useItemOn(player, InteractionHand.MAIN_HAND, hitResult)
        if (!result.consumesAction()) {
            return false
        }

        if (result is InteractionResult.Success && result.swingSource == InteractionResult.SwingSource.CLIENT) {
            player.swing(InteractionHand.MAIN_HAND)
        }

        rotationTracker.markInteraction()
        return true
    }

    // ── Anchor search ────────────────────────────────────────────────────────

    /**
     * Best anchor in reach, scored by the damage it deals to the best target. The scan itself is
     * only block-state lookups; the expensive vanilla exposure raycast runs solely for positions
     * that actually hold an anchor.
     */
    /**
     * Raw count of anchor blocks in reach, ignoring every gate.
     *
     * Separating "there is no anchor at all" from "there is one but something rejected it" is the
     * first fork in any diagnosis here, and the scan itself cannot report it — it returns a single
     * winner and says nothing about what it threw away.
     */
    private fun anchorsInRange(): Int {
        val eyePos = player.eyePosition
        val maxDist = min(range.toDouble(), player.blockInteractionRange() - 0.05)
        val r = ceil(maxDist).toInt()
        val center = BlockPos.containing(eyePos)

        var count = 0
        for (x in -r..r) {
            for (y in -r..r) {
                for (z in -r..r) {
                    val pos = center.offset(x, y, z)
                    if (world.getBlockState(pos).block !== Blocks.RESPAWN_ANCHOR) continue
                    if (AABB(pos).distanceToSqr(eyePos) > maxDist * maxDist) continue
                    count++
                }
            }
        }
        return count
    }

    private fun findBestAnchor(score: Boolean): BlockPos? {
        resetLedgerIfWorldChanged()

        val eyePos = player.eyePosition
        val maxDist = min(range.toDouble(), player.blockInteractionRange() - 0.05)
        val maxDistSq = maxDist * maxDist
        val r = ceil(maxDist).toInt()
        val center = BlockPos.containing(eyePos)
        val now = System.currentTimeMillis()

        val canCharge = recharge && Slots.Hotbar.findSlot(Items.GLOWSTONE) != null

        // Rebuilt from scratch so a position that stops being an anchor drops out: a NEW anchor
        // later placed on the same spot has to count as fresh again.
        val seenThisTick = HashMap<Long, Long>()

        var best: BlockPos? = null
        var bestDamage = Float.NEGATIVE_INFINITY

        // betweenClosed reuses one MutableBlockPos — every escaping use needs immutable().
        for (pos in BlockPos.betweenClosed(center.offset(-r, -r, -r), center.offset(r, r, r))) {
            val state = world.getBlockState(pos)
            if (state.block !== Blocks.RESPAWN_ANCHOR) continue

            val firstSeen = firstSeenStamp(pos, now)
            seenThisTick[pos.asLong()] = firstSeen

            if (!score) continue
            val damage = scoreAnchor(
                pos = pos,
                state = state,
                eyePos = eyePos,
                maxDistSq = maxDistSq,
                canCharge = canCharge,
                firstSeen = firstSeen,
                now = now
            ) ?: continue
            if (damage > bestDamage) {
                bestDamage = damage
                best = pos.immutable()
            }
        }

        anchorFirstSeen.clear()
        anchorFirstSeen.putAll(seenThisTick)
        previousScanCenter = center
        previousScanRadius = r

        return best
    }

    /**
     * A dimension change reuses coordinates: a stamp or scan volume carried across worlds would
     * let an anchor that was always standing in the OTHER world pass as freshly placed.
     */
    private fun resetLedgerIfWorldChanged() {
        if (previousScanWorld !== world) {
            anchorFirstSeen.clear()
            previousScanCenter = null
            previousScanWorld = world
        }
    }

    /**
     * When the anchor at [pos] appeared: a stamp carried over from an earlier tick, [now] for a
     * genuine placement, or [ALREADY_THERE] when we simply have not been watching that spot.
     */
    private fun firstSeenStamp(pos: BlockPos, now: Long): Long {
        anchorFirstSeen[pos.asLong()]?.let { return it }
        return if (wasInPreviousScan(pos)) now else ALREADY_THERE
    }

    /**
     * Whether [pos] sat inside the previous tick's scan volume. Only then does its absence from the
     * ledger prove the anchor was placed just now, rather than us having walked up to an old one.
     */
    private fun wasInPreviousScan(pos: BlockPos): Boolean {
        val center = previousScanCenter ?: return false
        return abs(pos.x - center.x) <= previousScanRadius &&
            abs(pos.y - center.y) <= previousScanRadius &&
            abs(pos.z - center.z) <= previousScanRadius
    }

    /** Null when the anchor at [pos] fails a gate. */
    @Suppress("LongParameterList")
    private fun scoreAnchor(
        pos: BlockPos,
        state: BlockState,
        eyePos: Vec3,
        maxDistSq: Double,
        canCharge: Boolean,
        firstSeen: Long,
        now: Long
    ): Float? {
        if (AABB(pos).distanceToSqr(eyePos) > maxDistSq) return null
        if (blockedByOffhandFuel(state)) return null

        val stale = firstSeen == ALREADY_THERE || now - firstSeen > maxAge
        if (freshOnly && stale && pos != committedAnchor) return null

        // An empty anchor is only worth it when we can actually charge it.
        if (state.getValue(RespawnAnchorBlock.CHARGE) <= 0 && !canCharge) return null

        // An anchor no ray from the eye can land on cannot be clicked; letting it win the ranking
        // would park the aim on it while the raytrace gate skips forever, ignoring usable anchors.
        if (AnchorAimSearch.findClearAimPointOrNull(pos, 1.0f) == null) return null

        return evaluateAnchor(pos)
    }

    /**
     * Vanilla's offhand branch in `RespawnAnchorBlock.useItemOn`:
     *
     * ```
     * if (hand == MAIN_HAND && isRespawnFuel(player.getItemInHand(OFF_HAND)) && canBeCharged(state))
     *     return InteractionResult.PASS;
     * ```
     *
     * With respawn fuel in the OFFHAND and an anchor that can still take a charge, a main-hand click
     * returns PASS instead of TRY_WITH_EMPTY_HAND — so `useWithoutItem` never runs and the anchor
     * simply cannot be detonated (vanilla reserves the click for the offhand charge). It only becomes
     * detonatable at charge 4, and walking it there costs three extra glowstone for zero extra
     * damage, so such anchors are left alone entirely.
     */
    private fun blockedByOffhandFuel(state: BlockState): Boolean =
        isRespawnFuel(player.offhandItem) &&
            state.getValue(RespawnAnchorBlock.CHARGE) < MAX_ANCHOR_CHARGES

    /**
     * Score for the anchor at [pos] — the damage it would deal to the best eligible target — or null
     * when it is rejected.
     *
     * With [ignoreDamage] on, a missing target is not a rejection: the anchor still scores (as 0,
     * since there is nothing to rank by) and gets detonated. The self-damage gates always apply,
     * including on that path — [ignoreDamage] relaxes what the explosion has to ACHIEVE, never what
     * it is allowed to do to us.
     */
    private fun evaluateAnchor(pos: BlockPos): Float? {
        val explosionPos = Vec3.atCenterOf(pos)
        // Vanilla removes the anchor block before exploding, so it must not occlude its own rays.
        val exclude = listOf(pos)

        val selfDamage = player.getDamageFromExplosion(
            pos = explosionPos, power = ANCHOR_POWER, exclude = exclude
        )
        if (antiSuicide && selfDamage >= totalHealth(player)) return null

        var best: Float? = null
        for (entity in world.entitiesForRendering()) {
            val damage = evaluateTarget(entity, explosionPos, exclude, selfDamage) ?: continue
            if (best == null || damage > best) {
                best = damage
            }
        }
        if (best != null) return best

        if (!ignoreDamage) return null
        return NO_TARGET_SCORE.takeIf { selfDamage <= maxSelfDamage }
    }

    /** Damage [entity] would take, or null when it is no target of ours or the trade is rejected. */
    private fun evaluateTarget(
        entity: Entity,
        explosionPos: Vec3,
        exclude: List<BlockPos>,
        selfDamage: Float
    ): Float? {
        if (entity === player || entity !is LivingEntity) return null
        if (!entity.shouldBeAttacked()) return null
        if (player.distanceTo(entity) > targetRange) return null

        val damage = entity.getDamageFromExplosion(
            pos = explosionPos, power = ANCHOR_POWER, exclude = exclude
        )

        // A lethal hit is always worth taking (AntiSuicide above already had its say).
        if (damage >= totalHealth(entity)) return damage

        if (selfDamage > maxSelfDamage) return null
        // [ignoreDamage] drops the output requirement, but the score stays the real damage so
        // several anchors in reach still rank against each other properly.
        return damage.takeIf { ignoreDamage || damage >= minDamage }
    }

    private fun totalHealth(entity: LivingEntity): Float = entity.health + entity.absorptionAmount

    // ── Aim / raytrace ───────────────────────────────────────────────────────

    /**
     * Cached aim point on the anchor, re-picked whenever it stops raycasting cleanly (a block
     * placed since we picked it can occlude the chosen corner).
     *
     * Sampled at partial tick 1.0 — the exact, non-interpolated eye position, which is the one the
     * movement packet carries and therefore the one the server raytraces from.
     */
    private fun resolveAimPoint(anchor: BlockPos): Vec3 {
        val cached = aimPoint

        if (cached != null && aimAnchor == anchor &&
            AnchorAimSearch.canHitAnchor(player.eyePosition, cached, anchor)
        ) {
            return cached
        }

        return AnchorAimSearch.findClearAimPoint(anchor, 1.0f).also {
            aimAnchor = anchor
            aimPoint = it
        }
    }

    /**
     * The raytrace gate. Casts from the eye along the rotation the SERVER currently holds — not the
     * one we requested — so it answers the exact question Grim asks when it validates the
     * interaction. Both ends are the real tick-final values, not render-interpolated ones.
     */
    private fun readyHit(anchor: BlockPos): BlockHitResult? {
        val eyePos = player.eyePosition
        val end = eyePos.add(RotationManager.serverRotation.directionVector.scale(player.blockInteractionRange()))

        val raycast = world.clip(
            ClipContext(eyePos, end, ClipContext.Block.OUTLINE, ClipContext.Fluid.NONE, player)
        )
        if (raycast.type != HitResult.Type.BLOCK) return null
        if (raycast.blockPos != anchor) return null
        return raycast
    }

    // ── Hotbar ───────────────────────────────────────────────────────────────

    /**
     * Slot to detonate with. Preference order:
     * 1. the slot held before the charge — the restore then IS the detonation swap, costing nothing
     * 2. any non-fuel, non-block slot — a block item could be placed onto the anchor if the server
     *    disagrees with our predicted charge (vanilla falls through to `useOn` when the charge is 0)
     * 3. any non-fuel slot
     */
    private fun findDetonationSlot(): Int? {
        val preferred = slotBeforeCharge
        if (preferred in 0..8 && isDetonationSafe(player.inventory.getItem(preferred))) {
            return preferred
        }

        val current = player.inventory.selectedSlot
        if (isDetonationSafe(player.inventory.getItem(current))) {
            return current
        }

        for (i in 0..<9) {
            if (isDetonationSafe(player.inventory.getItem(i))) return i
        }
        for (i in 0..<9) {
            if (!isRespawnFuel(player.inventory.getItem(i))) return i
        }
        return null
    }

    private fun isDetonationSafe(stack: ItemStack): Boolean =
        !isRespawnFuel(stack) && stack.item !is BlockItem

    /** Vanilla `RespawnAnchorBlock.isRespawnFuel`. */
    private fun isRespawnFuel(stack: ItemStack): Boolean = stack.`is`(Items.GLOWSTONE)

    /**
     * Real hotbar swap announced through the vanilla tracker, which only emits a SetCarriedItem when
     * it differs from what the server was last told (Grim BadPacketsA).
     *
     * Capped at one swap per tick: vanilla resolves the hotbar selection once per tick in
     * `handleKeybinds`, so two SetCarriedItem packets inside one tick is a pattern no vanilla client
     * produces. Any owed restore is dropped here — a swap that happens anyway supersedes it.
     *
     * @return true when the hotbar ends up on [slot].
     */
    private fun swapTo(slot: Int): Boolean {
        if (slot !in 0..8) return false
        if (player.inventory.selectedSlot == slot) {
            pendingSwapBack = null
            return true
        }
        if (clock == lastSwapTick) return false

        lastSwapTick = clock
        player.inventory.selectedSlot = slot
        interaction.ensureHasSentCarriedItem()
        pendingSwapBack = null
        return true
    }

    // ── Gates ────────────────────────────────────────────────────────────────

    private fun canRun(): Boolean {
        if (mc.player == null || mc.level == null) return false
        // No vanilla client interacts with a screen open.
        if (mc.screen != null) return false
        // No vanilla client clicks a block mid item-use either, and Grim MultiActionsE flags the
        // swing outright while an item is in use (an offhand use bypasses even its slot
        // comparison). A hard gate, not a Pause option — packet-pattern rule, not a preference.
        if (player.isUsingItem) return false
        // `ServerPlayerGameMode.useItemOn` skips the block interaction entirely while sneaking with
        // a non-empty hand and falls through to `stack.useOn` — neither the charge nor the
        // detonation would land, so acting here would only put dead packets on the wire.
        if (player.isSecondaryUseActive() &&
            !(player.mainHandItem.isEmpty && player.offhandItem.isEmpty)
        ) {
            return false
        }
        // Grim MultiActionsG: actions from a vehicle.
        if (player.vehicle != null) return false
        // Grim MultiActionsF: a block click and an entity attack inside one tick window flag
        // whichever arrives second. KillAura acts on the same tick head, so yield fully while it
        // holds a live target (the same rule the crystal module follows).
        if (ModuleKillAura.running && ModuleKillAura.targetTracker.target != null) return false
        // Another module is enforcing a silent hotbar slot: MixinMultiPlayerGameMode makes every
        // carried-item announcement report THAT slot, so our real-slot swap would never reach the
        // wire and the server would resolve the click with an item we never chose. Stand down.
        if (SilentHotbar.isSlotModified()) return false
        // Where the anchor works it sets spawn instead of exploding — nothing to optimize.
        if (world.respawnAnchorWorks) return false

        if (!Pause.enabled) return true
        if (Pause.onMine && interaction.isDestroying) return false
        return Pause.health <= 0.0f || totalHealth(player) >= Pause.health
    }

    // ── Sequence bookkeeping ─────────────────────────────────────────────────

    /**
     * Drops the acquisition state. [committedAnchor] deliberately survives: the commitment to
     * finish a charged anchor must outlive transient pauses (a screen, a sneak, KillAura engaging)
     * or a short [maxAge] strands charged anchors. It ends only with the detonation click, with
     * the anchor block disappearing, or on toggle.
     */
    private fun resetSequence() {
        activeAnchor = null
        aimAnchor = null
        aimPoint = null
    }

    /**
     * Drops the sequence and owes the pre-charge slot back. The restore is deferred to the start of
     * the next tick so it can never share a tick-window with the interaction that preceded it.
     */
    private fun releaseSequence() {
        resetSequence()
        val owed = slotBeforeCharge
        if (owed in 0..8 && player.inventory.selectedSlot != owed) {
            pendingSwapBack = owed
        }
        slotBeforeCharge = -1
    }

    // ── Render ───────────────────────────────────────────────────────────────

    @Suppress("unused")
    private val renderHandler = handler<WorldRenderEvent> { event ->
        if (!highlight) return@handler
        val pos = activeAnchor ?: return@handler

        val fill = fillColor.takeIf { it.a > 0 }
        val outline = outlineColor.takeIf { it.a > 0 }
        if (fill == null && outline == null) return@handler

        renderEnvironmentForWorld(event.matrixStack) {
            withPositionRelativeToCamera(Vec3.atLowerCornerOf(pos)) {
                drawBox(AABB(0.0, 0.0, 0.0, 1.0, 1.0, 1.0), fill, outline)
            }
        }
    }

}
