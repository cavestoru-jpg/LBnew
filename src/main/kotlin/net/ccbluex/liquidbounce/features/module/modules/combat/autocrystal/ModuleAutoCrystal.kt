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
package net.ccbluex.liquidbounce.features.module.modules.combat.autocrystal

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
import net.ccbluex.liquidbounce.render.drawBox
import net.ccbluex.liquidbounce.render.engine.type.Color4b
import net.ccbluex.liquidbounce.render.renderEnvironmentForWorld
import net.ccbluex.liquidbounce.render.withPositionRelativeToCamera
import net.ccbluex.liquidbounce.utils.aiming.RotationManager
import net.ccbluex.liquidbounce.utils.aiming.RotationsValueGroup
import net.ccbluex.liquidbounce.utils.aiming.data.Rotation
import net.ccbluex.liquidbounce.utils.entity.armorItems
import net.ccbluex.liquidbounce.utils.entity.lastRenderPos
import net.ccbluex.liquidbounce.utils.kotlin.Priority
import net.ccbluex.liquidbounce.utils.render.TargetRenderer
import net.minecraft.core.BlockPos
import net.minecraft.network.protocol.game.ClientboundAddEntityPacket
import net.minecraft.network.protocol.game.ClientboundLoginPacket
import net.minecraft.network.protocol.game.ServerboundMovePlayerPacket
import net.minecraft.world.entity.EntityType
import net.minecraft.world.entity.boss.enderdragon.EndCrystal
import net.minecraft.world.entity.player.Player
import net.minecraft.world.item.Items
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.phys.AABB
import net.minecraft.world.phys.Vec3
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs
import kotlin.math.max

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
 *
 * File split (pure structural refactor, no behavior changes): this hub file owns the module
 * declaration, all settings, the shared state, the public hooks and the event handlers. The
 * mechanics live in `internal fun ModuleAutoCrystal.*` extension functions in the sibling
 * files of this package: AutoCrystalPlace.kt (place scan, place validators, visibility,
 * crystal/obsidian placement), AutoCrystalBreak.kt (break scan, crystal attacks, spawn-packet
 * Sequential/Instant discipline, HitFactor id prediction), AutoCrystalDig.kt (undermine
 * digging state machine), AutoCrystalDamage.kt (damage model and rejection gates) and
 * AutoCrystalSwap.kt (silent hotbar swap helpers). Shared helper types ([PlaceCandidate],
 * [PendingSpawn], the mode enums) stay here; everything they touch is `internal`.
 */
@Suppress("TooManyFunctions", "MagicNumber", "ComplexCondition")
object ModuleAutoCrystal : ClientModule("AutoCrystal", ModuleCategories.COMBAT) {

    // ── Toggles ──────────────────────────────────────────────────────────────

    internal val autoPlace by boolean("Place", true)
    internal val autoBreak by boolean("Break", true)

    // ── Ranges ───────────────────────────────────────────────────────────────

    // OpenMio splits Place/BreakRange and Place/BreakWallRange; we keep one pair for both
    // actions (the previous implementation also used a single Range).
    internal val range by float("Range", 4.5f, 1.0f..6.0f)
    internal val wallRange by float("WallRange", 3.0f, 0.0f..6.0f)
    private val targetRange by float("TargetRange", 10.0f, 3.0f..16.0f)

    // ── Timing ───────────────────────────────────────────────────────────────

    private val placeDelay by int("PlaceDelay", 0, 0..20, "ticks")
    private val breakDelay by int("BreakDelay", 0, 0..20, "ticks")

    // Wall-clock cooldown before re-placing at the SAME position (ghost-place protection —
    // a second place into a spot whose crystal has not spawned yet is a wasted, desynced
    // packet). A re-place at [awaitPlacePos] is exempt: the break confirmed the spot free.
    private val rePlaceDelay by int("RePlaceDelayMs", 50, 0..200, "ms")

    // Minimum crystal age in ticks before we break it (OpenMio BreakAge).
    internal val crystalAge by int("CrystalAge", 0, 0..20, "ticks")

    // ── Damage model (OpenMio Class_1029 / Class_0247 port) ──────────────────

    internal val minDamage by float("MinDamage", 4.0f, 0.0f..36.0f)
    internal val maxSelfDamage by float("MaxSelfDamage", 10.0f, 0.0f..36.0f)
    internal val antiSuicide by boolean("AntiSuicide", true)

    // Reject placements whose target/self damage ratio is below this (0 = disabled).
    internal val damageRatio by float("DamageRatio", 0.0f, 0.0f..5.0f)

    // Score placements against a shield CARRIER as if the shield were already raised toward
    // the crystal. A human blocks reactively: the shield that is down when we place is up by
    // the time the crystal pops, and the crystal is wasted into it — so the placement scan
    // flanks preemptively. Break decisions keep using the live blocking state (the explosion
    // is immediate there).
    internal val assumeShield by boolean("AssumeShield", true)

    // Never break crystals that would hurt us at least as much as the target.
    internal val balance by boolean("Balance", false)
    internal val antiFriend by boolean("AntiFriend", true)
    private val ignoreNakeds by boolean("IgnoreNakeds", false)

    /**
     * Lowers the min-damage gate against weak targets (OpenMio FacePlace): target health at or
     * below [health], or the durability of their worst armor piece at or below [armor] percent.
     */
    internal object FacePlace : ToggleableValueGroup(this, "FacePlace", true) {
        val health by float("Health", 10.0f, 0.0f..36.0f)
        val armor by int("Armor", 20, 0..100, "%")
    }

    // ── Placement ────────────────────────────────────────────────────────────

    internal val multiPoint by enumChoice("MultiPoint", MultiPoint.X4)
    internal val oneDotTwelve by boolean("1.12Place", false)

    // Accept placement positions that are neither visible nor within wall range (OpenMio).
    internal val forcePlace by boolean("ForcePlace", false)

    // Place an obsidian base when no valid crystal base exists (OpenMio BasePlace).
    private val basePlace by boolean("BasePlace", true)
    private val undermine by boolean("Undermine", true)

    // ── Sequential / Instant (spawn-packet discipline) ───────────────────────

    internal val sequential by enumChoice("Sequential", SequentialMode.STRICT)
    internal val instant by enumChoice("Instant", InstantMode.STRICT)

    // Skip the instant re-break when SpeedMine just mined the crystal's base: the crystal pops
    // from the block update on its own (OpenMio's Await coupling to its SpeedMine).
    internal val await by boolean("Await", true)

    /**
     * ID prediction (OpenMio "HitFactor"): after placing a crystal, attack the entity ids the
     * server is expected to assign to it, before the spawn packet even arrives.
     *
     * OFF by default and NOT usable on Grim: BadPacketsW certainly flags AND cancels attacks
     * on entity ids Grim has never spawned. Kept for non-Grim servers.
     */
    internal object HitFactor : ToggleableValueGroup(this, "HitFactor", false) {
        val attacks by int("Attacks", 1, 1..2)
    }

    // ── Rotations / swap ─────────────────────────────────────────────────────

    internal val rotatePlace by boolean("RotatePlace", true)
    internal val rotateBreak by boolean("RotateBreak", true)
    internal val swapBack by boolean("SwapBack", true)

    // ── Pauses (OpenMio method_639 port) ─────────────────────────────────────

    private object Pause : ToggleableValueGroup(this, "Pause", true) {
        val onEat by boolean("OnEat", true)
        val onMine by boolean("OnMine", true)

        // Pause below this total health (health + absorption); 0 disables the health check.
        val health by float("Health", 0.0f, 0.0f..36.0f)
    }

    // ── Kept from the previous implementation ────────────────────────────────

    private val highlight by boolean("Highlight", true)

    /** Prints the full damage breakdown of the best place candidate ~once/second. */
    internal val debugDamage by boolean("DebugDamage", false)
    internal var lastDamageDebugMs = 0L

    // When enabled, AutoCrystal will not place obsidian while KillAura has a target
    // within the configured range. This gives KillAura priority and avoids slot/rot conflicts.
    private val killAuraPriority by boolean("KillAuraPriority", true)
    private val killAuraPriorityRange by float("KillAuraPriorityRange", 3.0f, 1.0f..6.0f)

    // Grim safety: minimum gap between action packets to avoid action-rate checks. One
    // deliberate exception: the sequential break→place pair shares a single tick-window —
    // PacketOrderJ/MultiActionsF only flag that under experimental checks, where the
    // [actedThisTick] mutex forbids the pair anyway.
    private val grimActionRate by int("GrimActionRateMs", 20, 20..100)

    // Extra gates for Grim servers running `experimental-checks: true` (DuplicateRotPlace,
    // MultiPlace, MultiInteractA, FarBreak, PacketOrderJ/E, MultiActionsF are experimental and
    // off by default; enable this on servers that turn them on). Adds: per-look-packet
    // DuplicateRotPlace tracking, dig-STOP deferral on busy/competing-aim ticks, no raw
    // id-attack fallback, and a full yield to KillAura while it has a live target.
    internal val experimentalChecks by boolean("ExperimentalChecks", false)

    private val rotations = tree(RotationsValueGroup(this))

    @Volatile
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
    internal var lastAimVec: Vec3? = null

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

    internal var lastPlacedPos: BlockPos? = null
    internal var lastPlaceTime = 0L

    // Sequential discipline (OpenMio field_4136): base pos of the last crystal we broke. While
    // set, Sequential=None only re-places at this position. Expires after a short timeout.
    internal var awaitPlacePos: BlockPos? = null
    internal var awaitPlaceTime = 0L

    // STRICT instant (OpenMio field_4146): never instantly re-break the same spot twice in a row.
    internal var lastInstantPos: BlockPos? = null

    // STRICT sequential (OpenMio field_4139): at most one sequential re-place per tick.
    internal var sequentialPlacedThisTick = false

    // Grim: track last action packet time to enforce rate limits.
    private var lastActionPacketTime = 0L

    // Slot to swap back to at the start of the next tick. Grim PacketOrderE flags a
    // held-item-change that lands in a tick-window AFTER an attack/place, so the swap-back
    // is deferred out of the action tick.
    internal var pendingSwapBackSlot: Int? = null

    // Grim DuplicateRotPlace (experimental): Grim compares the RAW yaw delta
    // (`yaw - lastYaw`, NO wrapDegrees) of the rotation update in the place's tick-window,
    // and only updates lastPlacedDeltaX when a rotation update actually happened. Tracked
    // per outgoing look packet in [packetHandler]; [lookSinceLastPlace] mirrors Grim's
    // `rotated` flag.
    private var lastLookYaw = 0f
    internal var wireYawDelta = 0f
    internal var lookSinceLastPlace = false
    internal var lastPlaceYawDelta: Float? = null

    // Grim PacketOrderJ / MultiActionsF / MultiPlace / MultiInteractA (experimental): hard
    // one-action-per-tick mutex, so attack+place, place+place or attack+attack can never land
    // in one tick-window regardless of the wall-clock limiter.
    internal var actedThisTick = false

    // Highest entity id seen so far, for HitFactor id prediction.
    internal var highestEntityId = 0

    internal data class PendingSpawn(val id: Int, val pos: Vec3, val retries: Int = 0)

    /**
     * Ids attacked in the last few hundred ms, shared between the netty instant path and the
     * tick paths. A crystal killed by the netty attack stays alive CLIENT-side until the
     * removal packet returns (~RTT), and without this every such crystal was attacked a
     * second time by the tick scan — a wasted action that also burned the tick's rotation.
     */
    internal val recentlyAttacked = ConcurrentHashMap<Int, Long>()

    /**
     * Base position of a netty-scheduled sequential re-place that has not run yet. The tick
     * place path skips this position, otherwise a tick landing between the spawn packet and
     * the task pump double-places the same base within milliseconds.
     */
    @Volatile
    internal var pairReplacePending: BlockPos? = null

    /**
     * End-crystal spawns received since the last tick. [PacketEvent] can fire on the netty
     * thread (MixinConnection hooks `genericsFtw` before the vanilla thread check), so the
     * packet handler must not touch the world or send game packets — the tick handler drains
     * this queue on the main thread instead. At that point the spawn packet has already been
     * processed, so the crystal entity exists client-side and attacking it is legitimate.
     */
    internal val pendingSpawns = ConcurrentLinkedQueue<PendingSpawn>()

    private var renderPlacePos: BlockPos? = null
    internal var renderCrystal: EndCrystal? = null
    private var renderUnderminePos: BlockPos? = null

    /**
     * Vanilla-faithful digging state (Grim FastBreak / AirLiquidBreak / NoSwingBreak /
     * MultiBreak): at most one dig at a time, STOP sent only once the vanilla break time has
     * elapsed, an ANIMATION on every dig tick, and never a STOP for blocks the server
     * insta-breaks on START. [stopFiredThisTick] keeps a STOP and the next START out of the
     * same tick-window (PacketOrderI spacing).
     */
    internal var diggingPos: BlockPos? = null
    internal var digStartMs = 0L
    internal var digRequiredMs = 0L
    internal var lastMineStartMs = 0L
    internal var lastMineStopMs = 0L
    internal var stopFiredThisTick = false

    internal data class PlaceCandidate(
        val pos: BlockPos,
        val target: Player,
        val damage: Float,
        val wallOnly: Boolean,
    )

    internal enum class SequentialMode(override val tag: String) : Tagged {
        NONE("None"),
        STRICT("Strict"),
        STRONG("Strong")
    }

    internal enum class InstantMode(override val tag: String) : Tagged {
        NONE("None"),
        ALWAYS("Always"),
        STRICT("Strict")
    }

    /** Multipoint visibility raytraces against the placement block (OpenMio Class_1172). */
    internal enum class MultiPoint(override val tag: String, val offsets: List<Vec3>) : Tagged {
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

    /** How long an attacked id is considered handled — a bit above a bad ping's RTT. */
    internal const val RECENT_ATTACK_MS = 500L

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
        recentlyAttacked.clear()
        pairReplacePending = null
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
                    val spawn = PendingSpawn(packet.id, Vec3(packet.x, packet.y, packet.z))
                    // Mio mechanism: OpenMio handles the crystal spawn INSIDE the packet event
                    // (its Class_0127.method_7 is a lock around runnable.run() on the calling
                    // thread), so the break goes out mid-tick at pure RTT. The instant path
                    // declines into the tick queue when a gate cannot be evaluated safely here.
                    if (!instantBreakFromPacket(spawn)) {
                        pendingSpawns.add(spawn)
                    }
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
        recentlyAttacked.entries.removeIf { now - it.value > RECENT_ATTACK_MS }
        if (awaitPlacePos != null && now - awaitPlaceTime > AWAIT_PLACE_TIMEOUT_MS) {
            awaitPlacePos = null
        }

        // The uppercut combo (see [shouldYieldToKillAura]): while the melee target is grounded
        // in sword range, the offensive crystal cycle stays out of KillAura's way — the sword
        // does the launching. Defensive crystal breaking keeps running throughout. Experimental
        // checks still yield the whole module during the melee phase (KillAura's attack shares
        // the tick-window and the local mutex cannot see it).
        val meleePhase = shouldYieldToKillAura()
        if (experimentalChecks && meleePhase) return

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

        val placeCandidate = if (autoPlace && !meleePhase) findBestPlacePos() else null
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

        if (undermine && !meleePhase && placeCandidate == null && targetCrystal == null) {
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
        if (placeCandidate == null && basePlace && targetCrystal == null && !meleePhase) {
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

        // A netty-scheduled pair re-place for this base is still in flight — placing here too
        // would double-place the position within one tick.
        if (pos == pairReplacePending) {
            return
        }

        // Sequential discipline (OpenMio Await): while a re-place is pending, Sequential=None
        // only allows re-placing at the position of the crystal we just broke.
        if (awaitPlacePos != null && sequential == SequentialMode.NONE && pos != awaitPlacePos) {
            return
        }

        if (lastPlacedPos == pos && pos != awaitPlacePos && now - lastPlaceTime < rePlaceDelay) {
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

    internal fun isValidTarget(p: Player): Boolean {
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

    // ── Pauses (OpenMio method_639 port) ─────────────────────────────────────

    internal fun isPaused(): Boolean {
        if (player.isSleeping) return true
        // Grim MultiActionsG flags any action performed from a moving vehicle.
        if (player.vehicle != null) return true
        if (!Pause.enabled) return false
        if (Pause.onEat && player.isUsingItem) return true
        if (Pause.onMine && interaction.isDestroying) return true
        return Pause.health > 0.0f && totalHealth(player) < Pause.health
    }

    /**
     * The uppercut combo, phase selector. True = melee phase: KillAura's target is in sword
     * range and ON THE GROUND, so the sword owns the engagement — its knockback is what
     * launches the target. The yield lifts the moment the target is airborne FROM A HIT
     * (`hurtTime` still running), and the crystal cycle takes over to detonate it mid-air.
     *
     * A target that merely jumps (airborne, but not recently hurt) stays in the melee phase —
     * the trigger is the launch, not the hop. While the melee phase holds, only the OFFENSIVE
     * crystal cycle pauses (place, base place, undermine); breaking keeps running, because an
     * enemy crystal at our feet outranks any sword hit.
     */
    internal fun shouldYieldToKillAura(): Boolean {
        if (!killAuraPriority) return false

        val kaTarget = ModuleKillAura.targetTracker.target ?: return false
        if (kaTarget.isDeadOrDying || kaTarget.health <= 0) return false
        if (player.distanceTo(kaTarget) > killAuraPriorityRange) return false

        val launched = !kaTarget.onGround() && kaTarget.hurtTime > 0
        return !launched
    }

    // ── Rate limit / rotations ───────────────────────────────────────────────

    /**
     * Enforces a configurable minimum gap between any action packet (place/attack/mine).
     * Grim tracks rapid action sequences; spacing them by at least [grimActionRate] ms
     * reduces BadPackets and action-rate flags.
     */
    internal fun rateLimit(): Boolean {
        val now = System.currentTimeMillis()
        // Mio mechanism: no wall-clock pacing between actions. Grim's same-window checks
        // (PacketOrderJ / MultiActionsF / MultiPlace) are experimental-only, so the limiter
        // only gates when ExperimentalChecks is on; otherwise tick cadence rules.
        if (!experimentalChecks) {
            lastActionPacketTime = now
            return true
        }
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
    /**
     * True when the rotation already on the wire raytraces INTO [box] — the same eye-ray test
     * Grim runs when it validates an attack (Hitboxes/RotationBreak), so it is both the correct
     * gate and the fastest one: a rotation settled on the base's top face lies exactly on the
     * crystal box's bottom face and passes with zero ticks of re-aiming. The point-tolerance
     * check kept the cycle waiting a tick between every place and the following break, because
     * the base-top aim and the crystal-center aim differ by far more than 3 degrees up close.
     */
    internal fun rotationIntersects(box: AABB, reach: Double = 6.0): Boolean {
        val eye = player.eyePosition
        val end = eye.add(RotationManager.serverRotation.directionVector.scale(reach))
        return box.clip(eye, end).isPresent
    }

    internal fun rotationSettledAt(vec: Vec3, tolerance: Float = 3.0f): Boolean =
        RotationManager.serverRotation.approximatelyEquals(
            Rotation.lookingAt(point = vec, from = player.eyePosition),
            tolerance
        )

    internal fun aimAt(vec: Vec3) {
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
