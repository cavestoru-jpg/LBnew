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
import net.ccbluex.liquidbounce.config.types.list.Tagged
import net.ccbluex.liquidbounce.event.events.GameTickEvent
import net.ccbluex.liquidbounce.event.events.PacketEvent
import net.ccbluex.liquidbounce.event.events.TransferOrigin
import net.ccbluex.liquidbounce.event.events.WorldRenderEvent
import net.ccbluex.liquidbounce.event.handler
import net.ccbluex.liquidbounce.features.misc.FriendManager
import net.ccbluex.liquidbounce.features.module.ClientModule
import net.ccbluex.liquidbounce.features.module.ModuleCategories
import net.ccbluex.liquidbounce.features.module.modules.combat.killaura.ModuleKillAura
import net.ccbluex.liquidbounce.features.module.modules.misc.antibot.ModuleAntiBot
import net.ccbluex.liquidbounce.features.module.modules.world.speedmine.ModuleSpeedMine
import net.ccbluex.liquidbounce.render.drawBox
import net.ccbluex.liquidbounce.render.engine.type.Color4b
import net.ccbluex.liquidbounce.render.renderEnvironmentForWorld
import net.ccbluex.liquidbounce.render.withPositionRelativeToCamera
import net.ccbluex.liquidbounce.utils.aiming.RotationManager
import net.ccbluex.liquidbounce.utils.aiming.RotationsValueGroup
import net.ccbluex.liquidbounce.utils.aiming.data.Rotation
import net.ccbluex.liquidbounce.utils.block.SwingMode
import net.ccbluex.liquidbounce.utils.combat.attackEntity
import net.ccbluex.liquidbounce.utils.entity.armorItems
import net.ccbluex.liquidbounce.utils.entity.getDamageFromExplosion
import net.ccbluex.liquidbounce.utils.entity.lastRenderPos
import net.ccbluex.liquidbounce.utils.kotlin.Priority
import net.ccbluex.liquidbounce.utils.render.TargetRenderer
import net.ccbluex.liquidbounce.utils.raytracing.raytraceBlock
import net.minecraft.core.BlockPos
import net.minecraft.core.Direction
import net.minecraft.network.protocol.game.ClientboundAddEntityPacket
import net.minecraft.network.protocol.game.ClientboundLoginPacket
import net.minecraft.network.protocol.game.ServerboundAttackPacket
import net.minecraft.network.protocol.game.ServerboundMovePlayerPacket
import net.minecraft.network.protocol.game.ServerboundPlayerActionPacket
import net.minecraft.world.InteractionHand
import net.minecraft.world.entity.Entity
import net.minecraft.world.entity.EntityType
import net.minecraft.world.entity.boss.enderdragon.EndCrystal
import net.minecraft.world.entity.item.ItemEntity
import net.minecraft.world.entity.player.Player
import net.minecraft.world.item.Item
import net.minecraft.world.item.Items
import net.minecraft.world.level.ClipContext
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.phys.AABB
import net.minecraft.world.phys.BlockHitResult
import net.minecraft.world.phys.HitResult
import net.minecraft.world.phys.Vec3
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min

/**
 * AutoCrystal module
 *
 * Full automatic end-crystal combat: places crystals, detonates them, instantly re-breaks and
 * sequentially re-places on the crystal spawn packet, places obsidian bases (BasePlace) and
 * undermines target supports.
 *
 * Combat logic ported from the OpenMio client (AutoCrystalModule): the place validator rules
 * (base block / air above / 1.12 two-air / entity-intersection box), multipoint raytrace
 * visibility with wall-range fallback, the FacePlace / AntiSuicide / DamageRatio / Balance
 * damage model, the Sequential/Instant spawn-packet discipline and the silent hotbar swap.
 *
 * Kept from the previous implementation: the Highlight box rendering, [TargetRenderer], the
 * Undermine feature, the GrimActionRateMs packet rate limiter, the KillAura interplay and the
 * SpeedMine coupling hooks ([awaitingDrop], [bilateralLock]).
 *
 * Dropped from OpenMio on purpose: the async scan thread (the scan is cheap enough
 * synchronously), the ALTERNATIVE ClickSlot swap mode (Grim transaction risk), and the
 * weakness sword swap (not needed for crystal damage on modern servers).
 *
 * Grim hardening: every action waits for a settled rotation before going out (a rotation
 * requested this tick only reaches the wire with the next move packet, and Grim raytraces the
 * action with the previous one); digging is vanilla-faithful (START/STOP spaced by the real
 * break time, an ANIMATION on every dig tick, never a STOP for insta-break blocks, and the
 * next START paced >= 300 ms after the last STOP — Grim FastBreak measures FINISH→START);
 * slot sync goes through the vanilla tracker (`ensureHasSentCarriedItem`), so duplicate
 * held-item packets are impossible; attack reach is clamped to the entity bounding box
 * (Grim's 3.0); and dig packets are kept out of the attack/place tick-window (PacketOrderI).
 *
 * ExperimentalChecks mode (Grim servers running `experimental-checks: true`): adds gates for
 * the experimental checks that are off by default — HitFactor is force-disabled
 * (BadPacketsW / MultiInteractA), places with a repeated post-place yaw delta are skipped
 * using per-look-packet raw-delta tracking identical to Grim's (DuplicateRotPlace), undermine
 * targets are clamped to block interaction range (FarBreak), a hard one-action-per-tick mutex
 * replaces the wall-clock limiter's guarantee (PacketOrderJ / MultiActionsF / MultiPlace /
 * MultiInteractA), dig STOPs are deferred out of busy tick-windows and off competing or
 * unsettled aims (MultiActionsF / RotationBreak), the raw id-attack fallback is skipped
 * (BadPacketsW), and the module yields fully while KillAura has a live target
 * (MultiInteractA / PacketOrderJ / MultiActionsF — KillAura's attack lands in the same
 * tick-window the local mutex cannot see).
 *
 * Cross-module arbitration with [ModuleSpeedMine] (Grim WrongBreak / FastBreak /
 * PacketOrderI / MultiActionsF): only ONE dig pos is active across both modules at any
 * time, the FINISH→START >= 300 ms pacing is shared via each other's STOP timestamps, and
 * with ExperimentalChecks on, each module's dig packets and the other's attack/place are
 * kept out of the same tick-window by wall-clock timestamps (< 40 ms = same window — the
 * two modules' handler order is undefined, so flag-based detection cannot work).
 */
@Suppress("TooManyFunctions", "MagicNumber", "ComplexCondition")
object ModuleAutoCrystal : ClientModule("AutoCrystal", ModuleCategories.COMBAT) {

    // ── Toggles ──────────────────────────────────────────────────────────────

    private val autoPlace by boolean("Place", true)
    private val autoBreak by boolean("Break", true)

    // ── Ranges ───────────────────────────────────────────────────────────────

    // OpenMio splits Place/BreakRange and Place/BreakWallRange; we keep one pair for both
    // actions (the previous implementation also used a single Range).
    private val range by float("Range", 4.5f, 1.0f..6.0f)
    private val wallRange by float("WallRange", 3.0f, 0.0f..6.0f)
    private val targetRange by float("TargetRange", 10.0f, 3.0f..16.0f)

    // ── Timing ───────────────────────────────────────────────────────────────

    private val placeDelay by int("PlaceDelay", 0, 0..20, "ticks")
    private val breakDelay by int("BreakDelay", 0, 0..20, "ticks")

    // Minimum crystal age in ticks before we break it (OpenMio BreakAge).
    private val crystalAge by int("CrystalAge", 0, 0..20, "ticks")

    // ── Damage model (OpenMio Class_1029 / Class_0247 port) ──────────────────

    private val minDamage by float("MinDamage", 4.0f, 0.0f..36.0f)
    private val maxSelfDamage by float("MaxSelfDamage", 10.0f, 0.0f..36.0f)
    private val antiSuicide by boolean("AntiSuicide", true)

    // Reject placements whose target/self damage ratio is below this (0 = disabled).
    private val damageRatio by float("DamageRatio", 0.0f, 0.0f..5.0f)

    // Never break crystals that would hurt us at least as much as the target.
    private val balance by boolean("Balance", false)
    private val antiFriend by boolean("AntiFriend", true)
    private val ignoreNakeds by boolean("IgnoreNakeds", false)

    /**
     * Lowers the min-damage gate against weak targets (OpenMio FacePlace): target health at or
     * below [health], or the durability of their worst armor piece at or below [armor] percent.
     */
    private object FacePlace : ToggleableValueGroup(this, "FacePlace", true) {
        val health by float("Health", 10.0f, 0.0f..36.0f)
        val armor by int("Armor", 20, 0..100, "%")
    }

    // ── Placement ────────────────────────────────────────────────────────────

    private val multiPoint by enumChoice("MultiPoint", MultiPoint.X4)
    private val oneDotTwelve by boolean("1.12Place", false)

    // Accept placement positions that are neither visible nor within wall range (OpenMio).
    private val forcePlace by boolean("ForcePlace", false)

    // Place an obsidian base when no valid crystal base exists (OpenMio BasePlace).
    private val basePlace by boolean("BasePlace", true)
    private val undermine by boolean("Undermine", true)

    // ── Sequential / Instant (spawn-packet discipline) ───────────────────────

    private val sequential by enumChoice("Sequential", SequentialMode.STRICT)
    private val instant by enumChoice("Instant", InstantMode.STRICT)

    // Skip the instant re-break when SpeedMine just mined the crystal's base: the crystal pops
    // from the block update on its own (OpenMio's Await coupling to its SpeedMine).
    private val await by boolean("Await", true)

    /**
     * ID prediction (OpenMio "HitFactor"): after placing a crystal, attack the entity ids the
     * server is expected to assign to it, before the spawn packet even arrives.
     *
     * OFF by default and NOT usable on Grim: BadPacketsW certainly flags AND cancels attacks
     * on entity ids Grim has never spawned. Kept for non-Grim servers.
     */
    private object HitFactor : ToggleableValueGroup(this, "HitFactor", false) {
        val attacks by int("Attacks", 1, 1..2)
    }

    // ── Rotations / swap ─────────────────────────────────────────────────────

    private val rotatePlace by boolean("RotatePlace", true)
    private val rotateBreak by boolean("RotateBreak", true)
    private val swapBack by boolean("SwapBack", true)

    // ── Pauses (OpenMio method_639 port) ─────────────────────────────────────

    private object Pause : ToggleableValueGroup(this, "Pause", true) {
        val onEat by boolean("OnEat", true)
        val onMine by boolean("OnMine", true)

        // Pause below this total health (health + absorption); 0 disables the health check.
        val health by float("Health", 0.0f, 0.0f..36.0f)
    }

    // ── Kept from the previous implementation ────────────────────────────────

    private val highlight by boolean("Highlight", true)

    // When enabled, AutoCrystal will not place obsidian while KillAura has a target
    // within the configured range. This gives KillAura priority and avoids slot/rot conflicts.
    private val killAuraPriority by boolean("KillAuraPriority", true)
    private val killAuraPriorityRange by float("KillAuraPriorityRange", 3.0f, 1.0f..6.0f)

    // Grim safety: minimum gap between action packets to avoid action-rate checks. The 20 ms
    // floor is what guarantees at most one action per tick pass; 0 would allow same-tick
    // attack+place pairs (Grim PacketOrderJ/MultiActionsF).
    private val grimActionRate by int("GrimActionRateMs", 20, 20..100)

    // Extra gates for Grim servers running `experimental-checks: true` (DuplicateRotPlace,
    // MultiPlace, MultiInteractA, FarBreak, PacketOrderJ/E, MultiActionsF are experimental and
    // off by default; enable this on servers that turn them on). Adds: per-look-packet
    // DuplicateRotPlace tracking, dig-STOP deferral on busy/competing-aim ticks, no raw
    // id-attack fallback, and a full yield to KillAura while it has a live target.
    private val experimentalChecks by boolean("ExperimentalChecks", false)

    private val rotations = tree(RotationsValueGroup(this))

    private var currentTarget: Player? = null
    private val targetRenderer = tree(TargetRenderer(this) { currentTarget })

    init {
        tree(FacePlace)
        tree(Pause)
        tree(HitFactor)
    }

    /**
     * Public hooks consumed by [net.ccbluex.liquidbounce.features.module.modules.world.speedmine.ModuleSpeedMine]
     * for its GRIM rebreak / undermine-await coupling. [target] exposes the current combat target,
     * [awaitingDrop] tracks block positions SpeedMine just broke (so crystal logic can avoid them),
     * and [bilateralLock] mirrors the original client's hotbar arbitration flag.
     */
    val target: Player? get() = currentTarget

    @JvmField
    val awaitingDrop = ConcurrentHashMap<BlockPos, Long>()

    @JvmField
    val bilateralLock = AtomicBoolean(false)

    /** SpeedMine reads this for the cross-module experimental tick-window gate. */
    internal val experimentalChecksActive: Boolean get() = experimentalChecks

    /** Last action-packet timestamp, read by SpeedMine's experimental window gate. */
    internal val lastActionMs: Long get() = lastActionPacketTime

    // Tick on which [aimAt] last issued a rotation. Used so KillAura can yield its
    // rotation to AutoCrystal (which aims at a higher priority) while we are active.
    private var lastAimTick = Int.MIN_VALUE

    // The rotation target actually issued this tick (Grim RotationBreak, experimental): the
    // dig defers its START/STOP when another action already claimed the tick's single aim —
    // the next flying would carry a rotation stepping toward the OTHER target, and Grim's
    // post-flying raytrace of the dig would miss the block.
    private var lastAimVec: Vec3? = null

    /**
     * True while AutoCrystal is actively steering the player's rotation (it aimed this tick
     * or the previous one). KillAura checks this to suppress its own rotations so the two
     * don't fight — AutoCrystal already uses a higher [Priority] in [RotationManager].
     */
    val isRotating: Boolean
        get() = running && (mc.player?.tickCount ?: Int.MAX_VALUE) - lastAimTick <= 1

    private var targetCrystal: EndCrystal? = null
    private var breakTimer = 0
    private var placeTimer = 0

    private var lastPlacedPos: BlockPos? = null
    private var lastPlaceTime = 0L

    // Sequential discipline (OpenMio field_4136): base pos of the last crystal we broke. While
    // set, Sequential=None only re-places at this position. Expires after a short timeout.
    private var awaitPlacePos: BlockPos? = null
    private var awaitPlaceTime = 0L

    // STRICT instant (OpenMio field_4146): never instantly re-break the same spot twice in a row.
    private var lastInstantPos: BlockPos? = null

    // STRICT sequential (OpenMio field_4139): at most one sequential re-place per tick.
    private var sequentialPlacedThisTick = false

    // Grim: track last action packet time to enforce rate limits.
    private var lastActionPacketTime = 0L

    // Slot to swap back to at the start of the next tick. Grim PacketOrderE flags a
    // held-item-change that lands in a tick-window AFTER an attack/place, so the swap-back
    // is deferred out of the action tick.
    private var pendingSwapBackSlot: Int? = null

    // Grim DuplicateRotPlace (experimental): Grim compares the RAW yaw delta
    // (`yaw - lastYaw`, NO wrapDegrees) of the rotation update in the place's tick-window,
    // and only updates lastPlacedDeltaX when a rotation update actually happened. Tracked
    // per outgoing look packet in [packetHandler]; [lookSinceLastPlace] mirrors Grim's
    // `rotated` flag.
    private var lastLookYaw = 0f
    private var wireYawDelta = 0f
    private var lookSinceLastPlace = false
    private var lastPlaceYawDelta: Float? = null

    // Grim PacketOrderJ / MultiActionsF / MultiPlace / MultiInteractA (experimental): hard
    // one-action-per-tick mutex, so attack+place, place+place or attack+attack can never land
    // in one tick-window regardless of the wall-clock limiter.
    private var actedThisTick = false

    // Highest entity id seen so far, for HitFactor id prediction.
    private var highestEntityId = 0

    private data class PendingSpawn(val id: Int, val pos: Vec3)

    /**
     * End-crystal spawns received since the last tick. [PacketEvent] can fire on the netty
     * thread (MixinConnection hooks `genericsFtw` before the vanilla thread check), so the
     * packet handler must not touch the world or send game packets — the tick handler drains
     * this queue on the main thread instead. At that point the spawn packet has already been
     * processed, so the crystal entity exists client-side and attacking it is legitimate.
     */
    private val pendingSpawns = ConcurrentLinkedQueue<PendingSpawn>()

    private var renderPlacePos: BlockPos? = null
    private var renderCrystal: EndCrystal? = null
    private var renderUnderminePos: BlockPos? = null

    /**
     * Vanilla-faithful digging state (Grim FastBreak / AirLiquidBreak / NoSwingBreak /
     * MultiBreak): at most one dig at a time, STOP sent only once the vanilla break time has
     * elapsed, an ANIMATION on every dig tick, and never a STOP for blocks the server
     * insta-breaks on START. [stopFiredThisTick] keeps a STOP and the next START out of the
     * same tick-window (PacketOrderI spacing).
     */
    internal var diggingPos: BlockPos? = null
        private set
    private var digStartMs = 0L
    private var digRequiredMs = 0L
    private var lastMineStartMs = 0L
    internal var lastMineStopMs = 0L
        private set
    private var stopFiredThisTick = false

    private data class PlaceCandidate(
        val pos: BlockPos,
        val target: Player,
        val damage: Float,
        val wallOnly: Boolean,
    )

    private enum class SequentialMode(override val tag: String) : Tagged {
        NONE("None"),
        STRICT("Strict"),
        STRONG("Strong")
    }

    private enum class InstantMode(override val tag: String) : Tagged {
        NONE("None"),
        ALWAYS("Always"),
        STRICT("Strict")
    }

    /** Multipoint visibility raytraces against the placement block (OpenMio Class_1172). */
    private enum class MultiPoint(override val tag: String, val offsets: List<Vec3>) : Tagged {
        FAST("Fast", listOf(Vec3(0.5, 0.5, 0.5))),
        X2("X2", listOf(Vec3(0.5, 0.05, 0.5), Vec3(0.5, 1.0, 0.5))),
        X4(
            "X4",
            listOf(
                Vec3(0.05, 0.05, 0.05), Vec3(0.05, 0.05, 0.95),
                Vec3(0.95, 0.05, 0.05), Vec3(0.95, 0.05, 0.95)
            )
        ),
        X8(
            "X8",
            listOf(
                Vec3(0.05, 0.05, 0.05), Vec3(0.05, 0.05, 0.95),
                Vec3(0.05, 0.95, 0.05), Vec3(0.05, 0.95, 0.95),
                Vec3(0.95, 0.05, 0.05), Vec3(0.95, 0.05, 0.95),
                Vec3(0.95, 0.95, 0.05), Vec3(0.95, 0.95, 0.95)
            )
        )
    }

    // How long a pending sequential re-place stays binding (OpenMio uses 500 ms in its
    // rotation/await timers as well).
    private const val AWAIT_PLACE_TIMEOUT_MS = 500L

    // Vanilla/Grim entity reach is 3.0 to the bounding box; keep 2.95 for margin (Grim Reach).
    private const val MAX_ATTACK_REACH_SQ = 2.95 * 2.95

    override fun onDisabled() {
        currentTarget = null
        targetCrystal = null
        lastPlacedPos = null
        awaitPlacePos = null
        lastInstantPos = null
        sequentialPlacedThisTick = false
        renderPlacePos = null
        renderCrystal = null
        renderUnderminePos = null
        breakTimer = 0
        placeTimer = 0
        highestEntityId = 0
        pendingSpawns.clear()
        diggingPos = null
        stopFiredThisTick = false
        actedThisTick = false
        lastPlaceYawDelta = null
        lookSinceLastPlace = false
        lastAimVec = null
        // Flush an owed swap-back so the server never stays on the wrong hotbar slot.
        pendingSwapBackSlot?.let {
            if (mc.player != null) {
                silentSwap(it)
            }
            pendingSwapBackSlot = null
        }
        super.onDisabled()
    }

    @Suppress("unused")
    private val packetHandler = handler<PacketEvent> { event ->
        // Grim DuplicateRotPlace (experimental): track the yaw delta of every outgoing look
        // packet exactly like Grim does — the RAW delta without wrapDegrees, and only when a
        // rotation update actually went out (Grim's `rotated` flag).
        if (event.origin == TransferOrigin.OUTGOING) {
            val packet = event.packet
            if (packet is ServerboundMovePlayerPacket && packet.hasRot) {
                wireYawDelta = abs(packet.yRot - lastLookYaw)
                lastLookYaw = packet.yRot
                lookSinceLastPlace = true
            }
            return@handler
        }

        when (val packet = event.packet) {
            is ClientboundLoginPacket -> highestEntityId = max(highestEntityId, packet.playerId)
            is ClientboundAddEntityPacket -> {
                highestEntityId = max(highestEntityId, packet.id)
                if (packet.type == EntityType.END_CRYSTAL) {
                    // No world access here (possible netty thread, see [pendingSpawns]).
                    pendingSpawns.add(PendingSpawn(packet.id, Vec3(packet.x, packet.y, packet.z)))
                }
            }
        }
    }

    private val tickHandler = handler<GameTickEvent> {
        sequentialPlacedThisTick = false
        stopFiredThisTick = false
        actedThisTick = false
        lastAimVec = null // Grim RotationBreak (experimental): competing-aim tracking per tick

        // Grim PacketOrderE: the swap-back owed from the previous action tick goes out at the
        // very start of this tick — a held-item-change in a tick-window AFTER an attack/place
        // would be flagged, so it is never sent in the same window as the place itself.
        pendingSwapBackSlot?.let {
            // SpeedMine owns the hotbar during its swap window (Grim PacketOrderE + slot
            // correctness): keep the pending slot for the next tick instead of flushing it
            // into SpeedMine's swap.
            if (!bilateralLock.get()) {
                silentSwap(it)
                pendingSwapBackSlot = null
            }
        }

        try {
            tickActions()
        } finally {
            // Dig continuation runs LAST: a STOP sent here can never precede an attack/place
            // inside the same tick-window (Grim PacketOrderI flags action-after-dig only).
            continueDigging()
        }
    }

    @Suppress("CognitiveComplexMethod", "LongMethod", "NestedBlockDepth", "ReturnCount")
    private fun tickActions() {
        // Remove stale SpeedMine break markers so the map does not grow indefinitely.
        val now = System.currentTimeMillis()
        awaitingDrop.entries.removeIf { now - it.value > 1000 }
        if (awaitPlacePos != null && now - awaitPlaceTime > AWAIT_PLACE_TIMEOUT_MS) {
            awaitPlacePos = null
        }

        // Grim MultiInteractA / PacketOrderJ / MultiActionsF (experimental): KillAura's attack
        // lands in the same tick-window, but the local [actedThisTick] mutex cannot see it —
        // yield fully while KillAura has a live target.
        if (experimentalChecks && shouldYieldToKillAura()) return

        val nearest = findTarget()
        currentTarget = nearest

        if (nearest == null || isPaused()) {
            targetCrystal = null
            renderPlacePos = null
            renderCrystal = null
            renderUnderminePos = null
            pendingSpawns.clear()
            return
        }

        // Instant re-break + sequential re-place for crystals spawned since last tick.
        processPendingSpawns(nearest)

        val placeCandidate = if (autoPlace) findBestPlacePos() else null
        if (placeCandidate != null) {
            // The placement scan evaluates every player per position (OpenMio method_4) and may
            // switch the combat target to whoever takes the most damage.
            currentTarget = placeCandidate.target
        }
        val target = currentTarget ?: return

        var brokeThisTick = false

        // Break runs before place (OpenMio attack ordering): it also wins this tick's single
        // rotation target, because [aimAt] dedupes to one rotation per tick.
        if (autoBreak) {
            targetCrystal = findBestCrystal(target)
            renderCrystal = targetCrystal

            val crystal = targetCrystal
            if (crystal != null && breakTimer >= breakDelay) {
                if (attackCrystal(crystal)) {
                    breakTimer = 0
                    brokeThisTick = true
                }
            } else if (crystal != null) {
                breakTimer++
            }
        } else {
            targetCrystal = null
            renderCrystal = null
        }

        if (!autoPlace) {
            renderPlacePos = null
            renderUnderminePos = null
            return
        }

        renderPlacePos = placeCandidate?.pos

        if (undermine && placeCandidate == null && targetCrystal == null) {
            val minePos = findUnderminePos(target)
            renderUnderminePos = minePos
            if (minePos != null) {
                mineBlock(minePos)
            }
        } else {
            renderUnderminePos = null
        }

        // BasePlace: no valid base block anywhere — place an obsidian foundation first; the
        // crystal goes on top next tick once the base exists.
        if (placeCandidate == null && basePlace && targetCrystal == null && !shouldYieldToKillAura()) {
            val baseCandidate = findBasePlacePos()
            if (baseCandidate != null) {
                currentTarget = baseCandidate.target
                renderPlacePos = baseCandidate.pos
                val obsidianSlot = findHotbarSlot(Items.OBSIDIAN)
                if (obsidianSlot != -1 && placeTimer >= placeDelay) {
                    if (placeBlock(baseCandidate.pos, obsidianSlot)) {
                        placeTimer = 0
                    }
                } else if (obsidianSlot != -1) {
                    placeTimer++
                }
                return
            }
        }

        val candidate = placeCandidate ?: return
        if (targetCrystal != null && !brokeThisTick) {
            return
        }

        val pos = candidate.pos

        // Sequential discipline (OpenMio Await): while a re-place is pending, Sequential=None
        // only allows re-placing at the position of the crystal we just broke.
        if (awaitPlacePos != null && sequential == SequentialMode.NONE && pos != awaitPlacePos) {
            return
        }

        if (lastPlacedPos == pos && now - lastPlaceTime < 100) {
            return
        }

        if (bilateralLock.get()) {
            // SpeedMine currently owns the hotbar (its GRIM rebreak swap window).
            return
        }

        // Fire above the base must be destroyed before the crystal can be placed (OpenMio).
        // Fire insta-breaks: [mineBlock] sends a START only, never a STOP (Grim AirLiquidBreak).
        if (world.getBlockState(pos.above()).`is`(Blocks.FIRE)) {
            mineBlock(pos.above())
            return
        }

        if (placeTimer >= placeDelay) {
            if (placeCrystal(pos)) {
                lastPlacedPos = pos
                lastPlaceTime = now
                if (pos == awaitPlacePos) {
                    awaitPlacePos = null
                }
                placeTimer = 0
            }
        } else {
            placeTimer++
        }
    }

    @Suppress("unused")
    private val renderHandler = handler<WorldRenderEvent> { event ->
        if (!highlight) {
            return@handler
        }

        renderEnvironmentForWorld(event.matrixStack) {
            renderPlacePos?.let { pos ->
                withPositionRelativeToCamera(Vec3.atLowerCornerOf(pos)) {
                    drawBox(AABB(0.0, 0.0, 0.0, 1.0, 1.0, 1.0), Color4b(0, 255, 0, 96), null)
                }
            }

            renderCrystal?.takeIf { it.isAlive }?.let { crystal ->
                val tickDelta = event.partialTicks
                val renderPos = crystal.lastRenderPos().lerp(crystal.position(), tickDelta.toDouble())
                withPositionRelativeToCamera(renderPos) {
                    drawBox(AABB(-0.5, 0.0, -0.5, 0.5, 1.0, 1.0), Color4b(255, 0, 0, 96), null)
                }
            }

            renderUnderminePos?.let { pos ->
                withPositionRelativeToCamera(Vec3.atLowerCornerOf(pos)) {
                    drawBox(AABB(0.0, 0.0, 0.0, 1.0, 1.0, 1.0), Color4b(255, 165, 0, 96), null)
                }
            }
        }
    }

    // ── Target selection ─────────────────────────────────────────────────────

    private fun isValidTarget(p: Player): Boolean {
        if (p === player) return false
        if (p.isDeadOrDying || p.health <= 0) return false
        if (p.isSpectator || p.isCreative) return false
        if (FriendManager.isFriend(p)) return false
        if (ModuleAntiBot.isBot(p)) return false
        if (ignoreNakeds && p.armorItems.all { it.isEmpty }) return false
        return player.distanceTo(p) <= targetRange
    }

    /** Nearest valid player within [targetRange] (OpenMio method_78 filter). */
    private fun findTarget(): Player? {
        var closest: Player? = null
        var closestDist = Double.MAX_VALUE

        for (p in world.players()) {
            if (!isValidTarget(p)) continue

            val dist = player.distanceTo(p)
            if (dist < closestDist) {
                closestDist = dist.toDouble()
                closest = p
            }
        }

        return closest
    }

    // ── Sequential / Instant (spawn-packet discipline) ───────────────────────

    /**
     * Drains [pendingSpawns]: instantly re-breaks freshly spawned crystals ([instant]) and
     * sequentially re-places on the freed base ([sequential]). Port of OpenMio's
     * EntitySpawnS2CPacket handler.
     */
    private fun processPendingSpawns(target: Player) {
        if (instant == InstantMode.NONE && sequential == SequentialMode.NONE) {
            pendingSpawns.clear()
            return
        }

        val now = System.currentTimeMillis()

        while (true) {
            val spawn = pendingSpawns.poll() ?: return
            if (!autoBreak && !autoPlace) continue

            val basePos = BlockPos.containing(spawn.pos).below()

            // Await gate: SpeedMine just broke the base — the crystal pops from the block
            // update on its own, so attacking it would only waste the action-rate budget.
            if (await &&
                (awaitingDrop.containsKey(basePos) || awaitingDrop.containsKey(BlockPos.containing(spawn.pos)))
            ) {
                continue
            }

            val visible = hasLineOfSight(player.eyePosition, spawn.pos)
            if (player.eyePosition.distanceTo(spawn.pos) > (if (visible) range else wallRange)) continue

            // Grim Reach: attack distance is measured eye→bounding-box (Grim's crystal box is
            // pos±(1,0,1)→(1,2,1)); beyond ~3.0 to the box the attack is flagged and cancelled,
            // so wall range may never extend the attack reach past it.
            val spawnBox = AABB(
                spawn.pos.x - 1.0, spawn.pos.y, spawn.pos.z - 1.0,
                spawn.pos.x + 1.0, spawn.pos.y + 2.0, spawn.pos.z + 1.0
            )
            if (spawnBox.distanceToSqr(player.eyePosition) > MAX_ATTACK_REACH_SQ) continue

            val targetDamage = calculateDamage(spawn.pos, target)
            val selfDamage = calculateDamage(spawn.pos, player)
            if (rejectsByDamage(target, selfDamage, targetDamage, isPlace = false)) continue
            if (balance && targetDamage <= selfDamage && targetDamage < totalHealth(target)) continue

            // STRICT: never instantly re-break the same spot twice in a row; the regular tick
            // scan still handles that crystal.
            if (instant == InstantMode.STRICT && basePos == lastInstantPos) continue

            // Settled-rotation gate (Grim RotationBreak): the aim only reaches the wire with
            // the NEXT move packet, and Grim raytraces the attack with the previous rotation —
            // attacking before the rotation has settled guarantees a raytrace miss.
            if (instant != InstantMode.NONE && autoBreak && rotateBreak && !rotationSettledAt(spawn.pos)) {
                aimAt(spawn.pos)
                continue
            }

            // Grim MultiInteractA / PacketOrderJ (experimental): an action already went out in
            // this tick-window, so the instant re-break waits for the next tick.
            if (experimentalChecks && actedThisTick) continue

            // Grim PacketOrderI / MultiActionsF (experimental): SpeedMine's dig packets share
            // this tick-window — timestamp-based, because the two modules' handler order is
            // undefined (< 40 ms = same window; adjacent ticks are 50 ms apart).
            if (experimentalChecks && System.currentTimeMillis() - ModuleSpeedMine.lastBlockActionMs < 40L) {
                continue
            }

            var attacked = false
            if (instant != InstantMode.NONE && autoBreak && rateLimit()) {
                if (rotateBreak) {
                    // Refresh the rotation target so it cannot expire mid-work
                    // (RotationsValueGroup drops targets after 5 ticks).
                    aimAt(spawn.pos)
                }

                // The spawn packet was already processed during the previous packet pump, so
                // the crystal normally exists client-side and goes through the vanilla attack
                // path; otherwise fall back to a raw id attack (same approach as the
                // crystalaura SubmoduleIdPredict).
                val entity = world.getEntity(spawn.id)
                if (entity is EndCrystal && entity.isAlive) {
                    attackEntity(entity, SwingMode.HIDE_CLIENT)
                    renderCrystal = entity
                } else if (experimentalChecks) {
                    // Grim BadPacketsW (experimental): if the crystal was spawned and removed
                    // within the same server tick (another player detonated it), Grim already
                    // dropped the id from its entity map — a raw id attack would be flagged AND
                    // cancelled, so the fallback stays off.
                    continue
                } else {
                    network.send(ServerboundAttackPacket(spawn.id))
                    SwingMode.HIDE_CLIENT.swing(InteractionHand.MAIN_HAND)
                }

                lastInstantPos = basePos
                awaitPlacePos = basePos
                awaitPlaceTime = now
                attacked = true
                actedThisTick = true // one action per tick-window (Grim PacketOrderJ)
            }

            // Sequential: immediately re-place on the base of the crystal we just broke.
            // OpenMio additionally requires us to hold crystals or be healthy enough.
            if (attacked && sequential != SequentialMode.NONE && autoPlace &&
                !sequentialPlacedThisTick && !bilateralLock.get() && canSequentialPlace()
            ) {
                if (world.getBlockState(basePos.above()).`is`(Blocks.FIRE)) {
                    mineBlock(basePos.above())
                } else if (canPlaceCrystal(basePos) &&
                    !rejectsByDamage(
                        target, selfDamage, calculateDamage(crystalPos(basePos), target), isPlace = true
                    ) &&
                    placeCrystal(basePos)
                ) {
                    lastPlacedPos = basePos
                    lastPlaceTime = now
                    if (sequential == SequentialMode.STRICT) {
                        sequentialPlacedThisTick = true
                    }
                }
            }
        }
    }

    /** OpenMio's sequential gate: holding crystals, or healthy enough to trade (>= 8 hp). */
    private fun canSequentialPlace(): Boolean =
        getCrystalHand() != null || totalHealth(player) >= 8.0f

    // ── Break scan ───────────────────────────────────────────────────────────

    /**
     * Best crystal to detonate for [target] (OpenMio method_1130): age, range/wall-range by
     * line of sight, damage gates, Balance rule and AntiSuicide. Crystals sitting on our own
     * last placement act as a fallback so we always re-break what we placed.
     */
    private fun findBestCrystal(target: Player): EndCrystal? {
        var bestCrystal: EndCrystal? = null
        var bestDamage = Float.NEGATIVE_INFINITY
        var priorityCrystal: EndCrystal? = null

        val placedBox = lastPlacedPos?.let { AABB(it.above()).inflate(0.0, 1.0, 0.0) }

        for (entity in world.entitiesForRendering()) {
            if (entity !is EndCrystal || !entity.isAlive) continue
            if (entity.tickCount < crystalAge) continue

            val visible = hasLineOfSight(player.eyePosition, entity.boundingBox.center)
            val maxDist = if (visible) range else wallRange
            if (player.eyePosition.distanceTo(entity.position()) > maxDist) continue

            // Grim Reach: the attack is checked as eye→bounding-box distance (~3.0 + threshold)
            // and cancelled past it. Vanilla/Grim entity reach is 3.0 to the box; we keep 2.95
            // for margin. The damage scan may still score by [range], but only in-reach
            // crystals are attackable — out-of-reach ones are skipped before the damage eval.
            if (entity.boundingBox.distanceToSqr(player.eyePosition) > MAX_ATTACK_REACH_SQ) continue

            val targetDamage = calculateDamage(entity.position(), target)
            val selfDamage = calculateDamage(entity.position(), player)
            if (rejectsByDamage(target, selfDamage, targetDamage, isPlace = false)) continue
            if (balance && targetDamage <= selfDamage && targetDamage < totalHealth(target)) continue

            if (priorityCrystal == null && placedBox != null && entity.boundingBox.intersects(placedBox)) {
                priorityCrystal = entity
            }
            if (targetDamage > bestDamage) {
                bestDamage = targetDamage
                bestCrystal = entity
            }
        }

        return bestCrystal ?: priorityCrystal
    }

    // ── Place scan ───────────────────────────────────────────────────────────

    /**
     * Synchronous cube scan of ±[range] around the eye pos for crystal place positions
     * (OpenMio method_1128, without the async thread). Every position is validated
     * ([canPlaceCrystal]), raytraced ([isVisible] multipoint, wall-range fallback) and
     * damage-evaluated against every valid player; the best (position, target) pair wins,
     * preferring directly-visible positions over wall-range-only ones.
     */
    private fun findBestPlacePos(): PlaceCandidate? {
        val eyePos = player.eyePosition
        val center = BlockPos.containing(eyePos)
        val r = ceil(range).toInt()

        // Grim FarPlace: placements are gated by the distance to the clicked block's BOX (not
        // the candidate center); Grim's threshold sits on blockInteractionRange (4.5).
        val maxClickDist = min(range, player.blockInteractionRange().toFloat() - 0.05f)
        val maxClickDistSq = maxClickDist * maxClickDist

        var best: PlaceCandidate? = null

        for (x in -r..r) {
            for (y in -r..r) {
                for (z in -r..r) {
                    val pos = center.offset(x, y, z)
                    val eyeDist = eyePos.distanceTo(pos.center)
                    if (eyeDist > range) continue

                    if (AABB(pos).distanceToSqr(eyePos) > maxClickDistSq) continue

                    // Grim PositionPlace: the clicked UP face of the base must be geometrically
                    // visible from the eye (its top cannot be above the eye).
                    if (eyePos.y < pos.y + 1.0) continue

                    if (awaitingDrop.containsKey(pos)) continue
                    if (awaitingDrop.containsKey(pos.above())) continue

                    if (!canPlaceCrystal(pos)) continue

                    val visible = isVisible(pos)
                    if (!visible && eyeDist > wallRange && !forcePlace) continue

                    val crystalPos = crystalPos(pos)
                    if (friendWouldDie(crystalPos)) continue

                    // Per-target damage evaluation (OpenMio method_4): best player for this pos.
                    for (candidateTarget in world.players()) {
                        if (!isValidTarget(candidateTarget)) continue

                        val targetDamage = calculateDamage(crystalPos, candidateTarget)
                        val selfDamage = calculateDamage(crystalPos, player)
                        if (rejectsByDamage(candidateTarget, selfDamage, targetDamage, isPlace = true)) {
                            continue
                        }

                        val existing = best
                        if (existing == null || preferCandidate(targetDamage, visible, existing)) {
                            best = PlaceCandidate(pos, candidateTarget, targetDamage, wallOnly = !visible)
                        }
                    }
                }
            }
        }

        return best
    }

    /** Visible positions beat wall-range-only ones; within one tier, higher damage wins. */
    private fun preferCandidate(damage: Float, visible: Boolean, current: PlaceCandidate): Boolean {
        if (visible != !current.wallOnly) {
            return visible
        }
        return damage > current.damage
    }

    /**
     * BasePlace scan (OpenMio OBSIDIAN branch): a replaceable position with a solid neighbor
     * and room for the crystal on top, used when no real base exists.
     */
    private fun findBasePlacePos(): PlaceCandidate? {
        val eyePos = player.eyePosition
        val center = BlockPos.containing(eyePos)
        val r = ceil(range).toInt()

        // Grim FarPlace: same clicked-block-box gate as in [findBestPlacePos].
        val maxClickDist = min(range, player.blockInteractionRange().toFloat() - 0.05f)
        val maxClickDistSq = maxClickDist * maxClickDist

        var best: PlaceCandidate? = null

        for (x in -r..r) {
            for (y in -r..r) {
                for (z in -r..r) {
                    val pos = center.offset(x, y, z)
                    val eyeDist = eyePos.distanceTo(pos.center)
                    if (eyeDist > range) continue

                    if (AABB(pos).distanceToSqr(eyePos) > maxClickDistSq) continue

                    // Grim PositionPlace: the crystal placed on this base later clicks its UP
                    // face, which must be geometrically visible from the eye.
                    if (eyePos.y < pos.y + 1.0) continue

                    if (awaitingDrop.containsKey(pos)) continue
                    if (awaitingDrop.containsKey(pos.above())) continue

                    if (!canPlaceBaseBlock(pos)) continue

                    val visible = isVisible(pos)
                    if (!visible && eyeDist > wallRange && !forcePlace) continue

                    val crystalPos = crystalPos(pos)
                    if (friendWouldDie(crystalPos)) continue

                    for (candidateTarget in world.players()) {
                        if (!isValidTarget(candidateTarget)) continue

                        // Don't build bases floating high above the target (OpenMio method_4).
                        if (pos.y > candidateTarget.y + 2.8) continue

                        val targetDamage = calculateDamage(crystalPos, candidateTarget)
                        val selfDamage = calculateDamage(crystalPos, player)
                        if (rejectsByDamage(candidateTarget, selfDamage, targetDamage, isPlace = true)) {
                            continue
                        }

                        val existing = best
                        if (existing == null || preferCandidate(targetDamage, visible, existing)) {
                            best = PlaceCandidate(pos, candidateTarget, targetDamage, wallOnly = !visible)
                        }
                    }
                }
            }
        }

        return best
    }

    private fun findUnderminePos(target: Player): BlockPos? {
        val eyePos = player.eyePosition
        val center = BlockPos.containing(eyePos)
        var bestPos: BlockPos? = null
        var bestDamage = Float.NEGATIVE_INFINITY

        val r = ceil(range).toInt()

        for (x in -r..r) {
            for (y in -3..2) {
                for (z in -r..r) {
                    val pos = center.offset(x, y, z)

                    if (awaitingDrop.containsKey(pos)) continue

                    if (eyePos.distanceTo(pos.center) > range) continue

                    // Grim FarBreak (experimental): dig packets on blocks whose box is beyond
                    // blockInteractionRange are flagged — same box-distance clamp as placeBlock.
                    if (experimentalChecks) {
                        val maxDigDist = player.blockInteractionRange() - 0.05
                        if (AABB(pos).distanceToSqr(eyePos) > maxDigDist * maxDigDist) continue
                    }

                    val state = world.getBlockState(pos)
                    if (state.isAir) continue
                    if (state.`is`(Blocks.OBSIDIAN)) continue
                    if (state.`is`(Blocks.BEDROCK)) continue
                    if (state.getDestroySpeed(world, pos) < 0) continue

                    val below = pos.below()
                    var useful = false

                    if (world.getBlockState(below).`is`(Blocks.OBSIDIAN) ||
                        world.getBlockState(below).`is`(Blocks.BEDROCK)
                    ) {
                        val above = pos.above()
                        if (world.getBlockState(above).isAir || pos == below.above(2)) {
                            useful = true
                        }
                    }

                    if (!useful && world.getBlockState(below).canBeReplaced()) {
                        useful = world.getBlockState(pos.above()).isAir
                    }

                    val twoBelow = pos.below(2)
                    if (!useful && (world.getBlockState(twoBelow).`is`(Blocks.OBSIDIAN) ||
                            world.getBlockState(twoBelow).`is`(Blocks.BEDROCK))
                    ) {
                        if (world.getBlockState(pos.below()).isAir) {
                            useful = true
                        }
                    }

                    if (!useful) continue

                    val obsBase = if (world.getBlockState(below).`is`(Blocks.OBSIDIAN) ||
                        world.getBlockState(below).`is`(Blocks.BEDROCK)
                    ) below else pos
                    val crystalPos = crystalPos(obsBase)

                    if (!hasLineOfSight(eyePos, crystalPos) && eyePos.distanceTo(crystalPos) > wallRange) {
                        continue
                    }

                    val targetDamage = calculateDamage(crystalPos, target)
                    val selfDamage = calculateDamage(crystalPos, player)
                    if (rejectsByDamage(target, selfDamage, targetDamage, isPlace = true)) continue

                    if (targetDamage > bestDamage) {
                        bestDamage = targetDamage
                        bestPos = pos
                    }
                }
            }
        }

        return bestPos
    }

    // ── Validators (OpenMio Class_0794 / Class_1035 ports) ───────────────────

    /**
     * Crystal place validator: obsidian/bedrock base, air (or fire, which is destroyed right
     * before placing) above, optional 1.12 two-air rule, and no entity intersecting the
     * crystal box — except crystals inside our break range (detonated first) and drops from a
     * base SpeedMine just broke.
     */
    private fun canPlaceCrystal(pos: BlockPos): Boolean {
        val state = world.getBlockState(pos)
        if (!state.`is`(Blocks.OBSIDIAN) && !state.`is`(Blocks.BEDROCK)) {
            return false
        }

        val above = world.getBlockState(pos.above())
        if (!above.isAir && !above.`is`(Blocks.FIRE)) return false

        // 1.12-style placements need two air blocks above the base.
        if (oneDotTwelve && !world.getBlockState(pos.above(2)).isAir) return false

        val box = AABB(pos.above()).inflate(0.0, 1.0, 0.0)
        for (entity in world.getEntities(null as Entity?, box)) {
            if (entity is EndCrystal &&
                player.eyePosition.distanceToSqr(entity.position()) <= range * range
            ) {
                continue
            }
            if (entity is ItemEntity &&
                (awaitingDrop.containsKey(pos) || awaitingDrop.containsKey(pos.below()))
            ) {
                continue
            }
            return false
        }

        return true
    }

    /** BasePlace validator: replaceable, two air above, a solid neighbor and a free crystal box. */
    private fun canPlaceBaseBlock(pos: BlockPos): Boolean {
        if (!world.getBlockState(pos).canBeReplaced()) return false
        if (!world.getBlockState(pos.above()).isAir) return false
        if (!world.getBlockState(pos.above(2)).isAir) return false

        var hasNeighbor = false
        for (d in Direction.values()) {
            if (!world.getBlockState(pos.relative(d)).canBeReplaced()) {
                hasNeighbor = true
                break
            }
        }
        if (!hasNeighbor) return false

        val box = AABB(pos.above()).inflate(0.0, 1.0, 0.0)
        for (entity in world.getEntities(null as Entity?, box)) {
            if (entity is EndCrystal) continue
            return false
        }

        return true
    }

    // ── Damage model (OpenMio Class_1029 / Class_0247 ports) ─────────────────

    private fun totalHealth(entity: Player): Float = entity.health + entity.absorptionAmount

    private fun holdsTotem(p: Player): Boolean =
        p.offhandItem.`is`(Items.TOTEM_OF_UNDYING) || p.mainHandItem.`is`(Items.TOTEM_OF_UNDYING)

    /** Durability percentage of the target's worst armor piece (OpenMio PlayerUtil.method_2). */
    private fun lowestArmorPercent(p: Player): Float {
        var lowest = 100.0f
        for (stack in p.armorItems) {
            if (stack.isEmpty || stack.maxDamage <= 0) continue
            val percent = (stack.maxDamage - stack.damageValue) * 100.0f / stack.maxDamage
            if (percent < lowest) {
                lowest = percent
            }
        }
        return lowest
    }

    /**
     * Min-damage gate for [target] (OpenMio Class_1029.method_34): FacePlace lowers it to 0.6
     * against weak targets; it never exceeds the target's remaining health.
     */
    private fun minDamageGate(target: Player): Float {
        if (FacePlace.enabled &&
            (totalHealth(target) <= FacePlace.health || lowestArmorPercent(target) <= FacePlace.armor)
        ) {
            return 0.6f
        }
        return min(minDamage, totalHealth(target))
    }

    /**
     * Full rejection rule for one candidate (OpenMio Class_1029.method_2):
     *
     * - AntiSuicide: reject anything that would pop or kill us — unless it kills the target
     *   AND we hold a totem, because then we survive the trade (OpenMio POP/KILL logic).
     * - A candidate that pops or kills the target is always allowed past this point.
     * - DamageRatio (place only): reject unfavorable trades.
     * - Otherwise: reject below the min-damage gate or above the self-damage limit.
     *
     * @return true when the candidate must be rejected.
     */
    private fun rejectsByDamage(target: Player, selfDamage: Float, targetDamage: Float, isPlace: Boolean): Boolean {
        val lethalToTarget = targetDamage >= totalHealth(target)

        if (antiSuicide && selfDamage >= totalHealth(player) && !(lethalToTarget && holdsTotem(player))) {
            return true
        }
        if (lethalToTarget) {
            return false
        }
        if (isPlace && damageRatio > 0.0f && selfDamage > 0.0f && targetDamage / selfDamage < damageRatio) {
            return true
        }
        return targetDamage < minDamageGate(target) || selfDamage > maxSelfDamage
    }

    /** OpenMio AntiFriend: never place or break something that would pop or kill a friend. */
    private fun friendWouldDie(crystalPos: Vec3): Boolean {
        if (!antiFriend) return false

        for (p in world.players()) {
            if (p === player || !FriendManager.isFriend(p) || p.isDeadOrDying) continue
            if (calculateDamage(crystalPos, p) >= totalHealth(p)) return true
        }
        return false
    }

    /**
     * Vanilla-accurate end-crystal damage (exposure raycast + armor/resistance/protection)
     * via LiquidBounce's [getDamageFromExplosion]. Crystal explosion power is 6.
     */
    private fun calculateDamage(crystalPos: Vec3, target: Player): Float =
        target.getDamageFromExplosion(crystalPos, power = 6f)

    private fun crystalPos(pos: BlockPos): Vec3 = Vec3(pos.x + 0.5, pos.y + 1.0, pos.z + 0.5)

    // ── Visibility (OpenMio Class_1225 ports) ────────────────────────────────

    /** Multipoint raytrace: any sample point on the base block visible from the eye pos. */
    private fun isVisible(pos: BlockPos): Boolean {
        val eyePos = player.eyePosition
        val base = Vec3.atLowerCornerOf(pos)

        return multiPoint.offsets.any { offset ->
            var point = base.add(offset)
            // X4 traces the top corners instead when we look down onto the block (OpenMio).
            if (multiPoint == MultiPoint.X4 && eyePos.y > pos.y + 1.0) {
                point = point.add(0.0, 0.9, 0.0)
            }
            val result = world.clip(
                ClipContext(eyePos, point, ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, player)
            )
            // A ray ending inside the base block hits its face — that counts as visible.
            result.type == HitResult.Type.MISS ||
                (result.type == HitResult.Type.BLOCK && result.blockPos == pos)
        }
    }

    private fun hasLineOfSight(from: Vec3, to: Vec3): Boolean {
        val result = player.level().clip(
            ClipContext(from, to, ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, player)
        )
        return result.type == HitResult.Type.MISS
    }

    // ── Pauses (OpenMio method_639 port) ─────────────────────────────────────

    private fun isPaused(): Boolean {
        if (player.isSleeping) return true
        // Grim MultiActionsG flags any action performed from a moving vehicle.
        if (player.vehicle != null) return true
        if (!Pause.enabled) return false
        if (Pause.onEat && player.isUsingItem) return true
        if (Pause.onMine && interaction.isDestroying) return true
        return Pause.health > 0.0f && totalHealth(player) < Pause.health
    }

    /**
     * Returns true when AutoCrystal should yield to KillAura (i.e. KillAura is active and has
     * a target within the configured range). Prevents obsidian placement from fighting the
     * melee slot/rotations while KillAura can still deal damage.
     */
    private fun shouldYieldToKillAura(): Boolean {
        if (!killAuraPriority) return false

        val kaTarget = ModuleKillAura.targetTracker.target ?: return false
        if (kaTarget.isDeadOrDying || kaTarget.health <= 0) return false

        return player.distanceTo(kaTarget) <= killAuraPriorityRange
    }

    // ── Actions ──────────────────────────────────────────────────────────────

    private fun attackCrystal(crystal: EndCrystal): Boolean {
        // Grim PacketOrderJ / MultiInteractA (experimental): one action per tick-window.
        if (experimentalChecks && actedThisTick) return false

        // Grim PacketOrderI / MultiActionsF (experimental): SpeedMine's dig packets share
        // this tick-window — timestamp-based, because the two modules' handler order is
        // undefined (< 40 ms = same window; adjacent ticks are 50 ms apart).
        if (experimentalChecks && System.currentTimeMillis() - ModuleSpeedMine.lastBlockActionMs < 40L) {
            return false
        }

        // Settled-rotation gate (Grim RotationBreak / Hitboxes): a rotation requested this tick
        // only reaches the wire with the NEXT move packet, and Grim evaluates the attack with
        // the previous rotation — attacking before the aim has settled would raytrace-miss.
        if (rotateBreak && !rotationSettledAt(crystal.boundingBox.center)) {
            aimAt(crystal.boundingBox.center)
            return false
        }
        if (!rateLimit()) return false

        if (rotateBreak) {
            // Refresh the rotation target so it cannot expire mid-work (RotationsValueGroup
            // drops targets after 5 ticks).
            aimAt(crystal.boundingBox.center)
        }
        attackEntity(crystal, SwingMode.HIDE_CLIENT)
        actedThisTick = true // one action per tick-window (Grim PacketOrderJ / MultiInteractA)

        awaitPlacePos = BlockPos.containing(crystal.position()).below()
        awaitPlaceTime = System.currentTimeMillis()
        return true
    }

    /**
     * Places a crystal on [pos]: silent swap to crystals if needed, vanilla sequenced
     * interact, swing, swap back (deferred to the next tick, Grim PacketOrderE). The vanilla
     * [interaction.useItemOn] call wraps the interact packet in `startPrediction`, so the
     * sequence id is always correct (Grim BadPackets).
     */
    private fun placeCrystal(pos: BlockPos): Boolean {
        // Grim PacketOrderJ / MultiPlace (experimental): one action per tick-window.
        if (experimentalChecks && actedThisTick) return false

        // Grim PacketOrderI / MultiActionsF (experimental): SpeedMine's dig packets share
        // this tick-window — timestamp-based, because the two modules' handler order is
        // undefined (< 40 ms = same window; adjacent ticks are 50 ms apart).
        if (experimentalChecks && System.currentTimeMillis() - ModuleSpeedMine.lastBlockActionMs < 40L) {
            return false
        }

        // Hit position on the top face of the base (OpenMio raytraces a 3x3x3 grid of faces
        // for the closest legit hit vec; the top face is the common case and kept simple).
        val hitVec = Vec3(pos.x + 0.5, pos.y + 1.0, pos.z + 0.5)

        // Settled-rotation gate (Grim RotationPlace): the aim only reaches the wire with the
        // NEXT move packet, and Grim raytraces the place with the previous rotation — placing
        // before the rotation has settled guarantees a raytrace miss. Act on a later tick.
        if (rotatePlace && !rotationSettledAt(hitVec)) {
            aimAt(hitVec)
            return false
        }

        // Grim DuplicateRotPlace (experimental): flags a place when the rotation update in the
        // place's tick-window has a raw |Δyaw| > 2° AND that delta equals the delta of the
        // previous place's window within 1e-4. Tracked per outgoing look packet in
        // [packetHandler]; only applies when a look packet actually went out since the last
        // place (Grim's `rotated` flag).
        val lastPlaceDelta = lastPlaceYawDelta
        if (experimentalChecks && lookSinceLastPlace && wireYawDelta > 2.0f && lastPlaceDelta != null &&
            abs(wireYawDelta - lastPlaceDelta) < 1.0e-4f
        ) {
            return false
        }
        if (!rateLimit()) return false

        val prevSlot = player.inventory.selectedSlot
        var swappedIn = false
        var hand = getCrystalHand()
        if (hand == null) {
            val slot = findHotbarSlot(Items.END_CRYSTAL)
            if (slot == -1) return false
            silentSwap(slot)
            hand = InteractionHand.MAIN_HAND
            swappedIn = true
        }

        if (rotatePlace) {
            // Refresh the rotation target so it cannot expire mid-work (RotationsValueGroup
            // drops targets after 5 ticks).
            aimAt(hitVec)
        }

        interaction.useItemOn(player, hand, BlockHitResult(hitVec, Direction.UP, pos, false))
        // Vanilla swings AFTER the interact packet; HIDE_CLIENT sends the swing packet without
        // playing the client-side animation.
        SwingMode.HIDE_CLIENT.swing(hand)

        // Defer the swap-back to the start of the next tick: a held-item-change in the same
        // tick-window AFTER a place is flagged by Grim PacketOrderE. Offhand placements never
        // swapped in, so they owe nothing.
        if (swapBack && swappedIn) {
            pendingSwapBackSlot = prevSlot
        }

        actedThisTick = true // one action per tick-window (Grim PacketOrderJ / MultiPlace)
        // Grim DuplicateRotPlace (experimental): record this window's delta only when a look
        // packet actually went out (Grim's `rotated` flag), then consume it.
        if (lookSinceLastPlace) lastPlaceYawDelta = wireYawDelta
        lookSinceLastPlace = false

        // With ExperimentalChecks on, HitFactor stays off even if the user enabled it: attacks
        // on unspawned entity ids are flagged AND cancelled by Grim BadPacketsW, and the burst
        // can put 2 attacks into one tick-window (Grim MultiInteractA, experimental).
        if (HitFactor.enabled && !experimentalChecks) {
            hitFactorAttacks()
        }
        return true
    }

    /**
     * HitFactor id prediction (OpenMio method_176): attacks the entity ids the server is
     * expected to assign to the crystal we just placed. Never attacks ids that already belong
     * to a real non-crystal entity. Grim BadPacketsW certainly flags AND cancels attacks on
     * entity ids Grim has never spawned, so this cannot work on Grim — it stays for non-Grim
     * servers and defaults OFF.
     */
    private fun hitFactorAttacks() {
        repeat(HitFactor.attacks.coerceAtMost(2)) { i ->
            val id = highestEntityId + i + 1
            val entity = world.getEntity(id)
            if (entity != null && entity !is EndCrystal) {
                return@repeat
            }
            network.send(ServerboundAttackPacket(id))
            // Grim PacketOrderB (not experimental): every ATTACK needs its own ANIMATION, so
            // the swing goes out after EACH attack packet, not once at the end.
            SwingMode.HIDE_CLIENT.swing(InteractionHand.MAIN_HAND)
        }
    }

    /** BasePlace: place an obsidian block against the best eligible solid neighbor face. */
    private fun placeBlock(pos: BlockPos, slot: Int): Boolean {
        // Grim PacketOrderJ / MultiPlace (experimental): one action per tick-window.
        if (experimentalChecks && actedThisTick) return false

        // Grim PacketOrderI / MultiActionsF (experimental): SpeedMine's dig packets share
        // this tick-window — timestamp-based, because the two modules' handler order is
        // undefined (< 40 ms = same window; adjacent ticks are 50 ms apart).
        if (experimentalChecks && System.currentTimeMillis() - ModuleSpeedMine.lastBlockActionMs < 40L) {
            return false
        }

        val eyePos = player.eyePosition
        val maxClickDistSq = (player.blockInteractionRange() - 0.05) * (player.blockInteractionRange() - 0.05)

        // Evaluate all six faces (Grim PositionPlace / FarPlace): a face is eligible only when
        // the eye is on the outer side of its plane and the clicked neighbor's box is within
        // click range; among eligible faces the one nearest to the eye wins.
        var neighbor: BlockPos? = null
        var side: Direction? = null
        var bestDistSq = Double.MAX_VALUE

        for (d in Direction.values()) {
            val p = pos.relative(d)
            if (world.getBlockState(p).canBeReplaced()) continue

            val face = d.opposite
            val faceCenter = Vec3.atCenterOf(p).add(
                face.stepX * 0.5,
                face.stepY * 0.5,
                face.stepZ * 0.5
            )
            val outside = face.stepX * (eyePos.x - faceCenter.x) +
                face.stepY * (eyePos.y - faceCenter.y) +
                face.stepZ * (eyePos.z - faceCenter.z)
            if (outside <= 0.0) continue

            if (AABB(p).distanceToSqr(eyePos) > maxClickDistSq) continue

            val distSq = eyePos.distanceToSqr(faceCenter)
            if (distSq < bestDistSq) {
                bestDistSq = distSq
                neighbor = p
                side = face
            }
        }

        if (neighbor == null || side == null) return false

        val hitVec = Vec3.atCenterOf(neighbor).add(
            side.stepX * 0.5,
            side.stepY * 0.5,
            side.stepZ * 0.5
        )

        // Settled-rotation gate (Grim RotationPlace) — see [placeCrystal].
        if (rotatePlace && !rotationSettledAt(hitVec)) {
            aimAt(hitVec)
            return false
        }

        // Grim DuplicateRotPlace (experimental) — same repeated post-place yaw-delta gate as
        // in [placeCrystal].
        val lastPlaceDelta = lastPlaceYawDelta
        if (experimentalChecks && lookSinceLastPlace && wireYawDelta > 2.0f && lastPlaceDelta != null &&
            abs(wireYawDelta - lastPlaceDelta) < 1.0e-4f
        ) {
            return false
        }
        if (!rateLimit()) return false

        if (rotatePlace) {
            aimAt(hitVec)
        }

        val prevSlot = player.inventory.selectedSlot
        silentSwap(slot)
        interaction.useItemOn(player, InteractionHand.MAIN_HAND, BlockHitResult(hitVec, side, neighbor, false))
        SwingMode.HIDE_CLIENT.swing(InteractionHand.MAIN_HAND)
        // Deferred swap-back (Grim PacketOrderE), flushed at the start of the next tick.
        if (swapBack) {
            pendingSwapBackSlot = prevSlot
        }
        actedThisTick = true // one action per tick-window (Grim PacketOrderJ / MultiPlace)
        // Grim DuplicateRotPlace (experimental) tracking — same as in [placeCrystal].
        if (lookSinceLastPlace) lastPlaceYawDelta = wireYawDelta
        lookSinceLastPlace = false
        return true
    }

    /**
     * Starts a vanilla-faithful dig on [pos] (Grim FastBreak / AirLiquidBreak / NoSwingBreak /
     * MultiBreak / RotationBreak). Insta-break blocks (fire, grass, torches) get a START only —
     * the server breaks them on START, so a STOP would be digging air (AirLiquidBreak). Slower
     * blocks are driven by the dig state machine in [continueDigging]: one swing per tick and a
     * STOP once the vanilla break time has elapsed. Only ONE dig runs at a time; a new target
     * while digging a different pos is skipped (MultiBreak).
     */
    private fun mineBlock(pos: BlockPos) {
        // Grim PacketOrderJ / MultiActionsF (experimental): one action per tick-window.
        if (experimentalChecks && actedThisTick) return
        // One dig at a time: while a dig is running, [continueDigging] drives it — a second
        // START (same or different pos) would flag Grim MultiBreak / FastBreak.
        if (diggingPos != null) return
        // Grim WrongBreak (STABLE): only ONE active dig pos across both modules — while
        // SpeedMine's dig is live, its pos was the last START on the wire, so our START and
        // later STOP would mismatch it (and vice versa). Unconditional, both modes.
        if (ModuleSpeedMine.activeDigPos != null) return
        // A STOP already went out in this tick-window; the next START waits for the window to
        // close (PacketOrderI spacing, handled by [continueDigging] running last).
        if (stopFiredThisTick) return
        // Grim FastBreak balance: STARTs must be >= 275 ms apart; use 300 ms for margin.
        if (System.currentTimeMillis() - lastMineStartMs < 300L) return
        // Grim FastBreak measures FINISH→START spacing (275 ms threshold, balance += 300-gap):
        // the next START must also wait >= 300 ms after the last STOP of EITHER module
        // (vanilla's 5-tick destroy delay ≈ 250 ms; the stable check, applies in both modes).
        if (System.currentTimeMillis() - maxOf(lastMineStopMs, ModuleSpeedMine.lastStopMs) < 300L) return

        val state = world.getBlockState(pos)
        val progress = state.getDestroyProgress(player, world, pos)
        if (progress <= 0.0f) return

        // Dig rotations run on either setting (with both off the user accepts RotationBreak
        // exposure, same as RotateBreak=false for attacks).
        val digRotations = rotatePlace || rotateBreak

        // Grim RotationBreak (experimental): another action already claimed this tick's single
        // aim, so the next flying would carry a rotation stepping toward the OTHER target and
        // Grim's post-flying raytrace of the START would miss the block — defer the dig.
        if (experimentalChecks && digRotations && lastAimVec != null && lastAimVec != pos.center) return

        // Settled-rotation gate (Grim RotationBreak) — see [attackCrystal].
        if (digRotations && !rotationSettledAt(pos.center)) {
            aimAt(pos.center)
            return
        }
        // Shares the action budget with place/attack, so a START never lands in their
        // tick-window (the limiter allows only one action per handler pass).
        if (!rateLimit()) return

        if (digRotations) {
            aimAt(pos.center)
        }

        // The packet-path swing bypasses the client swing cooldown, so the ANIMATION is always
        // on the wire before the START (Grim NoSwingBreak).
        SwingMode.HIDE_CLIENT.swing(InteractionHand.MAIN_HAND)
        val dir = faceOf(pos)
        interaction.startPrediction(world) { seq ->
            ServerboundPlayerActionPacket(
                ServerboundPlayerActionPacket.Action.START_DESTROY_BLOCK,
                pos, dir, seq
            )
        }
        val now = System.currentTimeMillis()
        lastMineStartMs = now
        // The START is this tick's one action (Grim PacketOrderJ / MultiActionsF,
        // experimental). continueDigging's per-tick swings/STOP do NOT touch this flag — the
        // STOP runs at the very end of the tick with nothing after it.
        actedThisTick = true

        if (progress >= 1.0f) {
            return // insta-break: NEVER a STOP (Grim AirLiquidBreak)
        }

        diggingPos = pos
        digStartMs = now
        digRequiredMs = (ceil(1.0 / progress) * 50 + 50).toLong() // vanilla ticks + small margin
    }

    /**
     * Per-tick dig continuation, run at the END of the tick handler (after the break/place
     * sections) so a STOP never lands in the same tick-window BEFORE an attack/place (Grim
     * PacketOrderI flags action-after-dig in one window; action-before-dig is clean).
     */
    private fun continueDigging() {
        val pos = diggingPos ?: return
        if (isPaused()) return // digging freezes while the module pauses (e.g. eating, vehicle)
        // Grim MultiInteractA / PacketOrderJ / MultiActionsF (experimental): freeze the dig
        // while KillAura has a live target — its attack lands in a tick-window the local
        // [actedThisTick] mutex cannot see. State is kept; the STOP goes out after KillAura
        // is done (a deferred STOP is safe for FastBreak).
        if (experimentalChecks && shouldYieldToKillAura()) return

        if (world.getBlockState(pos).isAir) {
            // Already gone (server-side break/explosion): a STOP would be digging air.
            diggingPos = null
            return
        }

        // Dig rotations run on either setting (with both off the user accepts RotationBreak
        // exposure, same as RotateBreak=false for attacks).
        val digRotations = rotatePlace || rotateBreak

        if (digRotations) {
            aimAt(pos.center) // keep the rotation alive while digging (Grim RotationBreak)
        }
        // ANIMATION on every dig tick (Grim NoSwingBreak) — also in deferral ticks: the swing
        // is harmless either way.
        SwingMode.HIDE_CLIENT.swing(InteractionHand.MAIN_HAND)

        if (System.currentTimeMillis() - digStartMs >= digRequiredMs) {
            if (experimentalChecks) {
                // Grim MultiActionsF (experimental): an attack/place already went out in this
                // tick-window — defer the STOP to the next tick (a late STOP never trips
                // FastBreak, which only punishes breaking too EARLY).
                if (actedThisTick) return
                // Grim MultiBreak / MultiActionsF (experimental): SpeedMine sent dig packets
                // within this tick-window — defer the STOP. Timestamp-based, because the two
                // modules' handler order is undefined (< 40 ms = same window).
                if (System.currentTimeMillis() - ModuleSpeedMine.lastBlockActionMs < 40L) return
                // Grim RotationBreak (experimental): another action claimed this tick's aim, or
                // the wire rotation has not settled on the dig pos yet — defer the STOP so
                // Grim's post-flying raytrace hits the block.
                if (digRotations &&
                    ((lastAimVec != null && lastAimVec != pos.center) || !rotationSettledAt(pos.center))
                ) {
                    return
                }
            }
            val dir = faceOf(pos)
            interaction.startPrediction(world) { seq ->
                ServerboundPlayerActionPacket(
                    ServerboundPlayerActionPacket.Action.STOP_DESTROY_BLOCK,
                    pos, dir, seq
                )
            }
            diggingPos = null
            stopFiredThisTick = true
            // Grim FastBreak measures FINISH→START spacing; [mineBlock] paces the next START
            // off this timestamp.
            lastMineStopMs = System.currentTimeMillis()
        }
    }

    private fun faceOf(pos: BlockPos): Direction {
        val state = world.getBlockState(pos)
        return raytraceBlock(
            range = player.blockInteractionRange() + 1.0,
            rotation = RotationManager.serverRotation,
            pos = pos,
            state = state,
        )?.direction ?: player.direction
    }

    // ── Swap ─────────────────────────────────────────────────────────────────

    /**
     * Silent hotbar swap: moves the client slot and lets the vanilla tracker send the
     * ServerboundSetCarriedItemPacket — only when it differs from what the server was last
     * told, so a duplicate held-item-change can never go out (Grim BadPacketsA).
     */
    private fun silentSwap(slot: Int) {
        player.inventory.selectedSlot = slot
        interaction.ensureHasSentCarriedItem()
    }

    private fun getCrystalHand(): InteractionHand? {
        if (player.offhandItem.`is`(Items.END_CRYSTAL)) return InteractionHand.OFF_HAND
        if (player.mainHandItem.`is`(Items.END_CRYSTAL)) return InteractionHand.MAIN_HAND
        return null
    }

    private fun findHotbarSlot(item: Item): Int {
        for (i in 0..<9) {
            if (player.inventory.getItem(i).item == item) {
                return i
            }
        }
        return -1
    }

    // ── Rate limit / rotations ───────────────────────────────────────────────

    /**
     * Enforces a configurable minimum gap between any action packet (place/attack/mine).
     * Grim tracks rapid action sequences; spacing them by at least [grimActionRate] ms
     * reduces BadPackets and action-rate flags.
     */
    private fun rateLimit(): Boolean {
        val now = System.currentTimeMillis()
        return if (now - lastActionPacketTime >= grimActionRate) {
            lastActionPacketTime = now
            true
        } else {
            false
        }
    }

    /**
     * True when the rotation currently on the wire ([RotationManager.serverRotation]) already
     * points at [vec]. Rotations requested this tick only reach the server with the NEXT move
     * packet, and Grim evaluates places/attacks with the rotation from BEFORE that packet —
     * acting before the aim has settled guarantees a raytrace miss (RotationPlace/RotationBreak).
     */
    private fun rotationSettledAt(vec: Vec3, tolerance: Float = 3.0f): Boolean =
        RotationManager.serverRotation.approximatelyEquals(
            Rotation.lookingAt(point = vec, from = player.eyePosition),
            tolerance
        )

    private fun aimAt(vec: Vec3) {
        val player = mc.player ?: return
        if (player.tickCount == lastAimTick) {
            return
        }
        lastAimTick = player.tickCount
        lastAimVec = vec // Grim RotationBreak (experimental): competing-aim detection for digs
        RotationManager.setRotationTarget(
            Rotation.lookingAt(point = vec, from = player.eyePosition),
            valueGroup = rotations,
            priority = Priority.IMPORTANT_FOR_PLAYER_LIFE,
            provider = this
        )
    }

}
