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
package net.ccbluex.liquidbounce.features.module.modules.combat.crystal

import net.ccbluex.liquidbounce.config.types.group.ValueGroup
import net.ccbluex.liquidbounce.config.types.list.Tagged
import net.ccbluex.liquidbounce.event.events.PacketEvent
import net.ccbluex.liquidbounce.event.events.TransferOrigin
import net.ccbluex.liquidbounce.event.events.RotationUpdateEvent
import net.ccbluex.liquidbounce.event.events.WorldChangeEvent
import net.ccbluex.liquidbounce.event.events.WorldRenderEvent
import net.ccbluex.liquidbounce.event.handler
import net.ccbluex.liquidbounce.features.module.ClientModule
import net.ccbluex.liquidbounce.features.misc.FriendManager
import net.ccbluex.liquidbounce.render.drawBox
import net.ccbluex.liquidbounce.render.engine.type.Color4b
import net.ccbluex.liquidbounce.render.renderEnvironmentForWorld
import net.ccbluex.liquidbounce.render.withPositionRelativeToCamera
import net.ccbluex.liquidbounce.features.module.ModuleCategories
import net.ccbluex.liquidbounce.features.module.modules.world.speedmine.ModuleSpeedMine
import net.ccbluex.liquidbounce.features.module.modules.combat.crystal.calc.ConfigState
import net.ccbluex.liquidbounce.features.module.modules.combat.crystal.calc.CalcResult
import net.ccbluex.liquidbounce.features.module.modules.combat.crystal.calc.CrystalCalc
import net.ccbluex.liquidbounce.features.module.modules.combat.crystal.calc.CrystalCalcWorker
import net.ccbluex.liquidbounce.features.module.modules.combat.crystal.calc.CrystalDamage
import net.ccbluex.liquidbounce.features.module.modules.combat.crystal.calc.CrystalPrediction
import net.ccbluex.liquidbounce.features.module.modules.combat.crystal.place.CatleanBlockPlacer
import net.ccbluex.liquidbounce.features.module.modules.combat.crystal.place.PlaceMode
import net.ccbluex.liquidbounce.features.module.modules.combat.crystal.place.PlaceSwitchMode
import net.ccbluex.liquidbounce.features.module.modules.combat.crystal.place.SwitchMode
import net.ccbluex.liquidbounce.utils.aiming.RotationManager
import net.ccbluex.liquidbounce.utils.aiming.RotationTarget
import net.ccbluex.liquidbounce.utils.aiming.features.MovementCorrection
import net.ccbluex.liquidbounce.utils.aiming.data.Rotation
import net.ccbluex.liquidbounce.utils.client.Chronometer
import net.ccbluex.liquidbounce.utils.client.ServerObserver
import net.ccbluex.liquidbounce.utils.client.SilentHotbar
import net.ccbluex.liquidbounce.utils.client.chat
import net.ccbluex.liquidbounce.event.TickLoopTaskExecutor
import net.ccbluex.liquidbounce.utils.entity.squaredBoxedDistanceTo
import net.ccbluex.liquidbounce.utils.inventory.Slots
import net.ccbluex.liquidbounce.utils.kotlin.Priority
import net.minecraft.core.BlockPos
import net.minecraft.core.registries.Registries
import net.minecraft.util.Mth
import net.minecraft.network.protocol.game.ClientboundAddEntityPacket
import net.minecraft.network.protocol.game.ServerboundAttackPacket
import net.minecraft.network.protocol.game.ServerboundSwingPacket
import net.minecraft.world.InteractionHand
import net.minecraft.world.entity.EntityType
import net.minecraft.world.effect.MobEffects
import net.minecraft.world.entity.EquipmentSlot
import net.minecraft.world.entity.ai.attributes.Attributes
import net.minecraft.world.entity.boss.enderdragon.EndCrystal
import net.minecraft.world.entity.item.ItemEntity
import net.minecraft.world.entity.projectile.arrow.AbstractArrow
import net.minecraft.world.entity.player.Player
import net.minecraft.world.phys.AABB
import net.minecraft.world.phys.Vec3
import net.minecraft.world.inventory.ContainerInput
import net.ccbluex.liquidbounce.utils.item.isAxe
import net.ccbluex.liquidbounce.utils.item.isSword
import net.minecraft.tags.ItemTags
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.Items
import net.minecraft.world.item.enchantment.EnchantmentHelper
import net.minecraft.world.item.enchantment.Enchantments
import net.minecraft.world.level.block.Blocks
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.random.Random

/**
 * AutoCrystal, ported from catlean (`su.catlean.js`).
 *
 * Replaces the fork's own AutoCrystal wholesale rather than borrowing from it. The moving parts live
 * next door and each is its own file: [CrystalCalc] finds and scores positions,
 * [net.ccbluex.liquidbounce.features.module.modules.combat.crystal.calc.CrystalDamage] is the
 * explosion model, [CatleanBlockPlacer] does the placing, [CrystalTracker] remembers what has been
 * sent and not yet answered.
 *
 * ### Settings
 *
 * The names and defaults are the original's, read out of its static initialiser: `PlaceRange` 5.0,
 * `BreakRange` 5.0, `MinDamage` 6.0, `MaxSelfDamage` 10.0, and so on. They are grouped as it grouped
 * them, so a configuration carries over by meaning even though the casing changed.
 *
 * ### What is not wired yet
 *
 * Declared so saved configurations do not have to be rewritten when these land, but currently inert:
 * `OffHandPause` (see its own note — the quantity it needs is not available in this fork),
 * the whole `IdPredict` group, `Timing`, `LimitPlace`, `LimitBreak`, `FacePlaceSync`, `GappleSwitch`,
 * `CrystalMultiPoint`, `AntiPortal`, `AntiQuiver`, `AntiEChestFarm`, `CalcShields`, `ArmorPercent`,
 * `MaxDamageReduction`, `GrimBreakRange`, `FakeCrystalRemove`, `RemoveDelay`, `TargetEsp` and
 * `TextPattern`.
 *
 * `CrystalMultiPoint` is NOT among them and is not declared at all: it is inert in the original as
 * well — nothing reads it there either — so carrying it across would have been a switch that cannot
 * do anything in either client.
 */
object ModuleAutoCrystal : ClientModule("AutoCrystal", ModuleCategories.COMBAT) {

    // ------------------------------------------------------------------ main

    private object Main : ValueGroup("Main") {
        val timing by enumChoice("Timing", Timing.VANILLA)
        val oneTickAction by boolean("OneTickAction", true)
        val onCrystalSpawn by enumChoice("OnCrystalSpawn", OnCrystalSpawn.ACTION_X)
        val spawnTiming by enumChoice("SpawnTiming", SpawnTiming.ADD_TO_WORLD)
        val rotate by boolean("Rotate", true)
        val rayTrace by boolean("RayTrace", false)
        val asyncCalc by boolean("AsyncCalc", false)
        val failNotify by boolean("FailNotify", false)

        /** Print, once a second, how many candidate cells died at each gate. */
        val debug by boolean("Debug", false)
        val predict by enumChoice("Predict", Predict.AUTO)
        val predictTicks by int("PredictTicks", 3, 1..10)
    }

    // ------------------------------------------------------------------ place

    private object Place : ValueGroup("Place") {
        val oldVer by boolean("1.12", false)
        val placeDelay by int("PlaceDelay", 0, 0..10)
        val placeRange by float("PlaceRange", 5.0f, 1.0f..6.0f)
        val limitPlace by boolean("LimitPlace", true)
        val removeFire by boolean("RemoveFire", true)
        val removeLava by boolean("RemoveLava", true)
    }

    // ------------------------------------------------------------------ break

    private object Break : ValueGroup("Break") {
        val breakDelay by int("BreakDelay", 0, 0..10)
        val grimBreakRange by boolean("GrimBreakRange", false)
        val breakRange by float("BreakRange", 5.0f, 1.0f..6.0f)
        val limitBreak by boolean("LimitBreak", true)
        val randomizeDelay by boolean("RandomizeDelay", false)
    }

    // ------------------------------------------------------------------ pause

    private object Pause : ValueGroup("Pause") {
        val mining by boolean("Mining", false)
        val eating by boolean("Eating", false)
        val inventory by boolean("Inventory", false)
        val switchPause by int("SwitchPause", 0, 0..10)
        /**
         * NOT IMPLEMENTED, and left declared only so a saved configuration keeps the value.
         *
         * The original counts totems POPPED during the fight — `5 - Autototem.popped < threshold` —
         * through a totem module this fork does not have. The closest quantity available here is how
         * many totems are CARRIED, which is a different thing, and implementing it as that paused
         * the module outright for anybody fighting without a totem stack: no placements, no breaks,
         * and no debug output either, since the pause returns before anything else runs.
         *
         * A clause with the wrong quantity is worse than a missing one, so there is no clause.
         */
        val offHandPause by int("OffHandPause", 0, 0..5)
    }

    // ------------------------------------------------------------------ damages

    private object Damages : ValueGroup("Damages") {
        val assumeBestArmor by boolean("AssumeBestArmor", false)
        val minDamage by float("MinDamage", 6.0f, 2.0f..20.0f)
        val maxSelfDamage by float("MaxSelfDamage", 10.0f, 2.0f..20.0f)
        val efficiencyFactor by float("MinDamageFactor", 0.1f, 0.1f..5.0f)
        val lethalMultiplier by int("LethalMultiplier", 1, 1..3)
        val overrideSelfDamage by boolean("OverrideSelfDamage", true)
        val overrideMinDamage by boolean("OverrideMinDamage", true)
        val armorScale by float("ArmorPercent", 5.0f, 0.0f..40.0f)
        val facePlaceHp by float("FacePlaceHp", 5.0f, 0.0f..20.0f)
        val explodeEChestFarm by boolean("AntiEChestFarm", true)
        val antiPortal by boolean("AntiPortal", true)
        val antiQuiver by boolean("AntiQuiver", true)
        val terrainIgnore by boolean("DestructibleTerrain", true)
        val friendProtection by enumChoice("FriendProtection", ConfigState.FriendProtection.ONLY_LETHAL)
        val calcShields by boolean("CalcShields", false)
        /**
         * Throttle placements against server tick rate.
         *
         * A crystal placed faster than the server can process it is a crystal the server discards,
         * so past a point more speed is only more packets. `Conditions` throttles but lets the cases
         * that matter through; `Always` throttles everything; `Off` never throttles.
         */
        val damageSync by enumChoice("DamageSync", DamageSync.OFF)
        val facePlaceSync by boolean("FacePlaceSync", true)
        val lowCrystals by boolean("LowCrystals", true)
        val stacksLeft by float("StacksLeft", 1.5f, 0.5f..5.0f)
        val minimizeSelfDamage by boolean("MinimizeSelfDamage", true)
        val maxDamageReduction by float("MaxDamageReduction", 1.5f, 0.01f..10.0f)
    }

    // ------------------------------------------------------------------ switch

    private object Switch : ValueGroup("Switch") {
        val switchMode by enumChoice("AutoSwitch", SwitchMode.NORMAL)
        val gappleSwitch by boolean("GappleSwitch", true)

        /**
         * Swap to a weapon before punching a crystal while under Weakness.
         *
         * Weakness applies to the attack, and an empty hand under it can fail to break a crystal at
         * all — so the effect quietly turns the aura off until it is noticed. A sword or axe carries
         * enough base damage to get through.
         */
        val antiWeakness by enumChoice("AntiWeakness", SwitchMode.SILENT)
    }

    // ------------------------------------------------------------------ id predict

    private object IdPredict : ValueGroup("IdPredict") {
        val idPredict by boolean("Predict", false)
        val idOffset by int("IdOffset", 1, 1..10)
        val idAttacks by int("IdAttacks", 3, 1..10)
        val idDelay by int("IdDelay", 25, 0..500)
        val onlyInDuels by boolean("PredictOnlyInDuels", false)
        val swingOnce by boolean("SwingOnce", false)
        val onlyBreakingSurround by boolean("OnlyBreakingSurround", false)
    }

    // ------------------------------------------------------------------ targeting

    private object Targeting : ValueGroup("Targeting") {
        val targetSort by enumChoice("TargetSort", TargetSort.DISTANCE)
        val ignoreCreative by boolean("IgnoreCreative", true)
        val ignoreNaked by boolean("IgnoreNaked", false)
    }

    // ------------------------------------------------------------------ interaction

    /**
     * Only the two settings that actually reach the placement.
     *
     * `Interact`, `Ignore` and `WallRange` used to live here and were removed rather than left in:
     * AutoCrystal does not go through the placer's face search at all — the calculation has already
     * solved the face and the point, and the placement is made from that hit directly — so none of
     * the three could ever have an effect. A setting in the menu that cannot act is worse than one
     * that is missing.
     */
    private object Interaction : ValueGroup("Interaction") {
        val placeMode by enumChoice("PlaceMode", PlaceMode.NORMAL)
        val placeSwitch by enumChoice("PlaceSwitch", PlaceSwitchMode.SILENT)
    }

    // ------------------------------------------------------------------ render

    private object Render : ValueGroup("Render") {
        val fakeCrystalRemove by boolean("FakeCrystalRemove", false)
        val removeDelay by int("RemoveDelay", 50, 0..200)
        val targetEsp by enumChoice("HighlightTarget", TargetEsp.COMETS)
        val renderMode by enumChoice("RenderMode", RenderMode.SHADER)
        val textPattern by text("TextPattern", "damage / self")
        val alpha by float("Alpha", 0.4f, 0.0f..1.0f)
    }

    init {
        tree(Main); tree(Place); tree(Break); tree(Pause); tree(Damages)
        tree(Switch); tree(IdPredict); tree(Targeting); tree(Interaction); tree(Render)
    }

    // ------------------------------------------------------------------ state

    private var currentTarget: Player? = null

    /** The cell the render group draws, set by whichever placement the tick settled on. */
    private var renderedPos: BlockPos? = null

    /**
     * This tick's placements, so nothing runs the scan twice.
     *
     * The scan is the expensive thing the module does — a cube of cells, each surviving one costing
     * two damage calculations' worth of rays — and AutoBasePlace needs exactly the same answer to
     * decide whether a base would improve on it. Recomputing it there doubled the cost of having
     * both modules on for no new information.
     */
    internal var lastScan: List<CalcResult> = emptyList()
        private set

    /**
     * Whether [lastScan] belongs to the tick being processed.
     *
     * The scan is written inside the placement path, which is skipped whenever the place delay has
     * not elapsed or there is no crystal to place — so "we have a scan" and "we have THIS tick's
     * scan" are different questions, and anything comparing against it needs the second.
     */
    internal var scannedThisTick = false
        private set
    private val placeClock = Chronometer()
    private val breakClock = Chronometer()
    private val switchClock = Chronometer()
    private val notifyClock = Chronometer()
    private val syncClock = Chronometer()
    private val debugClock = Chronometer()
    private var failures = 0

    /**
     * What has already gone out this tick.
     *
     * Grim's `MultiActionsF` and `PacketOrderJ` both look for a block interaction and an entity
     * interaction inside one tick window, and the crystal loop produces that pair naturally — a
     * placement and the attack on the crystal it makes. The main loop can be sequenced to avoid it,
     * but the reaction to a crystal SPAWNING arrives on the network thread and does not go through
     * the loop at all, so it needs to see the same state.
     */
    /**
     * Counted rather than flagged, because a boolean cannot say WHICH tick it belongs to.
     *
     * The spawn reaction is deferred through the tick-loop executor, which drains BEFORE the tick
     * handler — so a flag cleared at the top of the handler was already read, and cleared, in the
     * wrong order. Comparing tick numbers is order-independent and says what was actually meant.
     */
    /** Ticks since the module started, used only to vary the randomised crystal age. */
    private var tickCounter = 0L

    private val placedThisTick: Boolean
        get() = CrystalTickGuard.placedThisTick

    private val attackedThisTick: Boolean
        get() = CrystalTickGuard.attackedThisTick

    /**
     * The rotation being aimed at, and how long since it was last set.
     *
     * The source keeps exactly this pair — a `Vec3` and a stopwatch — and re-issues the aim request
     * every tick until 500 ms have passed with nothing new to aim at. The aim outlives the action
     * that asked for it, which is what stops the crosshair snapping back the instant a placement is
     * sent and then having to travel out again for the next one.
     *
     * An earlier attempt here latched the PLACEMENT for ten ticks instead. That is not the same
     * thing: it froze the choice of position as well as the aim, so a better position appearing
     * mid-turn was ignored, and the number was picked rather than derived.
     */
    private var aimRotation: Rotation? = null
    private val aimHold = Chronometer()

    /** Crystal id to the moment it becomes visible again. See [hideCrystal]. */
    private val hiddenCrystals = ConcurrentHashMap<Int, Long>()

    /**
     * Members other modules read. Kept identical to the AutoCrystal this replaces so SpeedMine,
     * KillAura and ElytraTarget keep working untouched — the port changes what happens inside the
     * module, not what it promises to the rest of the client.
     */
    val target: Player?
        get() = currentTarget

    val awaitingDrop = ConcurrentHashMap<BlockPos, Long>()
    val bilateralLock = AtomicBoolean(false)

    internal var diggingPos: BlockPos? = null
    internal var lastMineStopMs = 0L
    internal val experimentalChecksActive: Boolean get() = false
    internal var lastActionMs = 0L
        private set

    val isRotating: Boolean
        get() = running && Main.rotate && currentTarget != null

    // ------------------------------------------------------------------ loop

    @Suppress("unused")
    private val updateHandler = handler<RotationUpdateEvent> {
        scannedThisTick = false
        tickCounter++
        CrystalTickGuard.strict = !Main.oneTickAction

        val paused = isPaused()
        val target = if (paused) null else selectTarget()
        currentTarget = target

        // Reported before anything can return, so a module that is doing nothing says WHY rather
        // than saying nothing — which is indistinguishable from the debug itself being broken.
        if (Main.debug && debugClock.hasElapsed(DEBUG_INTERVAL_MS)) {
            debugClock.reset()
            chat(
                "§7[AutoCrystal] §fpaused=$paused target=${target?.gameProfile?.name ?: "none"} " +
                    "crystal=${Slots.Hotbar.findSlot(Items.END_CRYSTAL)?.hotbarIndex ?: -1} " +
                    "${CrystalCalc.Rejections}"
            )
        }

        if (paused) {
            return@handler
        }

        if (target == null) {
            return@handler
        }

        val config = snapshot(target)

        // Both decisions are taken before anything is sent, because the ROTATION has to be decided
        // once for the whole tick. Aiming for the break and then again for the placement puts two
        // requests of equal priority into the same tick: the crosshair ends up wherever the loser
        // left it, and the use packet goes out under an angle that belongs to the other action —
        // which is a placement the server has every reason to reject.
        val crystal = pickBreakTarget(config)
        val placement = pickPlacement(config)

        // The placement owns the aim when there is one. An attack is validated against the
        // crystal's whole hitbox and tolerates being a few degrees off; a placement is validated
        // against the exact face and point, and does not.
        val rotation = if (Main.rotate) {
            placement?.rotation
                ?: crystal?.let { target ->
                    crystalAimPoint(target, config)?.let { Rotation.lookingAt(it, player.eyePosition) }
                }
        } else {
            null
        }

        // The aim OUTLIVES the action that asked for it: setting a point resets its hold, and with
        // nothing new to aim at the previous point keeps being requested until the hold runs out.
        // That is the source's `sR`/`sa` pair, and it is what stops the crosshair snapping home the
        // instant an action is sent only to have to travel out again for the next one.
        restoreGappleIfEating()

        rotation?.let {
            aimRotation = it
            aimHold.reset()
        }

        val held = aimRotation?.takeUnless { aimHold.hasElapsed(AIM_HOLD_MS) }
        if (held == null) {
            aimRotation = null
        } else {
            aimAt(held)
        }

        // Nothing is sent until the rotation ALREADY ON THE WIRE points at what the action was
        // computed for. The interaction leaves before this tick's movement packet — the order a
        // vanilla client produces — so the rotation the server checks it against is the previous
        // one, and that is the one that has to be right. Holding the aim is what makes this
        // reachable: the point stays put across ticks, so the rotation does arrive at it.
        val aimed = rotation == null || RotationManager.serverRotation.angleTo(rotation) <= AIM_TOLERANCE

        // Sent HERE, before the movement packet. The source sends its own break and place closures
        // from a PostSync handler instead — after the packet that carries their rotation, which is
        // strictly better and needs no `aimed` test at all. That ordering is not available on this
        // server: since 1.21.11 the client emits CLIENT_TICK_END right behind the movement packet,
        // and Grim's `PacketOrderO` flags anything landing in between. The source predates the check
        // and contains no reference to tick-end, so it never had to choose.
        val broke = aimed && crystal != null && doBreak(crystal)

        // `OneTickAction` decides whether the tick is over now. Without it the aura alternates
        // break, place, break, place and can only ever act every other tick; with it the cell a
        // crystal just vacated is refilled immediately, which is most of the rate.
        if (broke && !Main.oneTickAction) {
            return@handler
        }

        if (placement != null && aimed) {
            doPlace(placement)
            failures = 0
        } else if (!broke && placement == null) {
            noteFailure()
        }
    }

    /**
     * Attack a crystal the moment it appears, without waiting for the next tick.
     *
     * This is where most of the speed lives. A crystal placed by anyone spawns between our ticks,
     * and an aura that only looks once a tick loses up to fifty milliseconds before it can react —
     * long enough for the person who placed it to blow it up first.
     *
     * `SpawnTiming` decides how early we are allowed to see it. `Packet` reacts on the spawn packet
     * itself, which is as early as the information exists but means attacking an entity the client
     * has not finished adding. `AddToWorld` waits for it to exist properly, one step later and
     * safer.
     */
    @Suppress("unused")
    private val spawnHandler = handler<PacketEvent> { event ->
        if (Main.onCrystalSpawn == OnCrystalSpawn.NO_REACTION) {
            return@handler
        }

        if (event.origin != TransferOrigin.INCOMING) {
            return@handler
        }

        val packet = event.packet as? ClientboundAddEntityPacket ?: return@handler
        if (packet.type != EntityType.END_CRYSTAL) {
            return@handler
        }

        // Both timings hang off the same packet because this fork has no separate entity-add event.
        // `Packet` fires now, before the client has built the entity — the earliest the information
        // exists. `AddToWorld` defers to the end of the tick loop, by which point the entity is real
        // and everything that reads it is safe.
        val position = Vec3(packet.x, packet.y, packet.z)

        // The spawn is also the confirmation that retires the placement that caused it.
        CrystalTracker.onCrystalSpawned(position)

        if (Main.spawnTiming == SpawnTiming.PACKET) {
            onCrystalAppeared(packet.id, position)
        } else {
            TickLoopTaskExecutor.executeInTickLoop { onCrystalAppeared(packet.id, position) }
        }
    }

    /**
     * Hit a freshly appeared crystal if it is ours to hit.
     *
     * Reach is checked against the position from the spawn itself rather than from an entity that
     * may not exist yet, and the tracker keeps the ordinary loop from attacking it a second time on
     * the next tick.
     */
    private fun onCrystalAppeared(id: Int, position: Vec3) {
        if (!running || currentTarget == null || CrystalTracker.isAttacked(id)) {
            return
        }

        // The placement that caused this crystal went out in this same tick. Hitting it now is the
        // block-then-entity pair the checks are looking for; one tick later it is an ordinary hit.
        if (placedThisTick) {
            return
        }

        val range = Break.breakRange.toDouble()
        if (player.eyePosition.distanceToSqr(position) > range * range) {
            return
        }

        network.send(ServerboundAttackPacket(id))

        // `ActionX` swings, `Attack` does not. A swing is what a real click produces, and leaving it
        // out is one fewer packet — which is the trade the setting exists to offer.
        if (Main.onCrystalSpawn == OnCrystalSpawn.ACTION_X && !IdPredict.swingOnce) {
            network.send(ServerboundSwingPacket(InteractionHand.MAIN_HAND))
        }

        CrystalTracker.markAttacked(id)
        CrystalTickGuard.markAttacked()
        lastActionMs = System.currentTimeMillis()
    }

    /**
     * Draw the cell the aura has settled on.
     *
     * Deliberately shows the position it is COMMITTED to rather than every candidate: a scan turns
     * up dozens, and a screen full of boxes says nothing about what the module is about to do.
     */
    @Suppress("unused")
    private val renderHandler = handler<WorldRenderEvent> { event ->
        if (Render.renderMode == RenderMode.OFF) {
            return@handler
        }

        val alpha = (Render.alpha * MAX_ALPHA).toInt().coerceIn(0, MAX_ALPHA)

        renderEnvironmentForWorld(event.matrixStack) {
            renderedPos?.let { pos ->
                withPositionRelativeToCamera(Vec3(pos.x.toDouble(), pos.y + 1.0, pos.z.toDouble())) {
                    drawBox(
                        CRYSTAL_BOX,
                        Color4b.WHITE.with(a = alpha),
                        Color4b.WHITE.with(a = MAX_ALPHA)
                    )
                }
            }

            // The target highlight is a separate question from the position box: one says what the
            // aura is about to do, the other says who it is doing it to, and in a crowd the second
            // is the one that is not obvious.
            if (Render.targetEsp != TargetEsp.OFF) {
                currentTarget?.let { target ->
                    withPositionRelativeToCamera(target.position()) {
                        drawBox(
                            target.boundingBox.move(-target.x, -target.y, -target.z),
                            Color4b.RED.with(a = alpha),
                            Color4b.RED.with(a = MAX_ALPHA)
                        )
                    }
                }
            }
        }
    }

    /**
     * The label the render group draws over the chosen position.
     *
     * `TextPattern` is a template rather than a format string: the words `damage` and `self` are
     * replaced by the two figures, so the default `"damage / self"` reads as `"8.4 / 2.1"`. Exposed
     * for the HUD rather than drawn here, since world-space text needs a camera-facing pass this
     * handler does not set up.
     */
    val statusText: String?
        get() {
            val data = bestOf(lastScan)?.damageData ?: return null

            return Render.textPattern
                .replace("damage", "%.1f".format(data.targetDamage))
                .replace("self", "%.1f".format(data.selfDamage))
        }

    @Suppress("unused")
    private val worldChangeHandler = handler<WorldChangeEvent> {
        CrystalTracker.clear()
        awaitingDrop.clear()
        currentTarget = null
    }

    private fun isPaused(): Boolean = when {
        // The player is trying to eat and a crystal is in the way of it. Placing through that means
        // the gapple never goes down — the one moment where doing nothing is the whole job.
        Switch.gappleSwitch && wantsToEat() -> true
        Pause.mining && interaction.isDestroying -> true
        Pause.eating && player.isUsingItem -> true
        else -> false
    }

    /**
     * Snapshot the settings and the world for this tick.
     *
     * Built even when the calculation runs on the game thread, because it is what makes the two
     * paths identical — turning `AsyncCalc` on must not change any answer, only where it is worked
     * out.
     */
    /**
     * The settings this tick, for anything that has to reason about the same world the aura is
     * reasoning about. AutoBasePlace is the caller: its whole job is to compare what the aura can do
     * now against what it could do with one more block on the ground.
     */
    internal fun snapshotFor(target: Player): ConfigState = snapshot(target)

    /**
     * Damage of the placement currently chosen, or zero when there is none.
     *
     * AutoBasePlace compares against this: a base is only worth putting down if the crystal it
     * unlocks beats what is already about to be placed.
     */
    internal val committedDamage: Float
        get() = bestOf(lastScan)?.damageData?.targetDamage ?: 0.0f

    /** Whether the worker is the thing producing scans right now. */
    internal val asyncCalcEnabled: Boolean
        get() = Main.asyncCalc

    private fun snapshot(target: Player): ConfigState = ConfigState(
        eye = player.eyePosition,
        predictedTargetPos = CrystalPrediction.feet(target, predictTicks()),
        predictedSelfPos = CrystalPrediction.feet(player, selfPredictTicks()),
        friendBoxes = collectFriends(),
        assumeBestArmor = Damages.assumeBestArmor,
        ghostBlocks = listOfNotNull(ModuleSpeedMine.activeDigPos.takeIf { ModuleSpeedMine.running }),
        blockingBoxes = CrystalCalc.collectBlockingBoxes(
            maxOf(Place.placeRange, Break.breakRange).toDouble() + 1.0,
            predictTicks()
        ),
        target = freeze(target, predictTicks()),
        self = freeze(player, selfPredictTicks()),
        difficulty = world.difficulty,
        placeRange = Place.placeRange,
        explodeRange = Break.breakRange,
        minDamage = Damages.minDamage,
        maxSelfDamage = Damages.maxSelfDamage,
        overrideMinDamage = Damages.overrideMinDamage,
        overrideSelfDamage = Damages.overrideSelfDamage,
        armorScale = Damages.armorScale,
        armorAboutToBreak = hasWornArmor(target),
        facePlaceHp = Damages.facePlaceHp,
        efficiencyFactor = Damages.efficiencyFactor,
        lethalMultiplier = Damages.lethalMultiplier,
        minimizeSelfDamage = Damages.minimizeSelfDamage,
        maxDamageReduction = Damages.maxDamageReduction,
        oldVer = Place.oldVer,
        rayTrace = Main.rayTrace,
        removeFire = Place.removeFire,
        removeLava = Place.removeLava,
        terrainIgnore = Damages.terrainIgnore,
        calcShields = Damages.calcShields,
        grimBreakRange = Break.grimBreakRange,
        explodeEChestFarm = Damages.explodeEChestFarm,
        droppedObsidian = Damages.explodeEChestFarm && hasDroppedObsidian(),
        freshArrowNearTarget = Damages.antiQuiver && hasFreshArrowNear(target),
        antiPortal = Damages.antiPortal,
        antiQuiver = Damages.antiQuiver,
        friendProtection = Damages.friendProtection
    )

    /**
     * The hotbar slot to place from, or null when we have no way to reach a crystal.
     *
     * `AutoSwitch` decides how far we may go for one. `None` places only from the hand we are
     * already holding — the honest option, and the only one that never produces a slot change to be
     * ordered against anything. The rest let the placement claim a slot, which the placer then
     * handles per its own `PlaceSwitch`.
     *
     * `Inventory` additionally pulls a crystal out of the main inventory. That is a container click
     * and it is deliberately NOT combined with a placement in the same tick: the two are separate
     * interactions, and sending both together is a pattern nothing legitimate produces.
     */
    private fun crystalSlot(): Int? {
        // A held-item change arriving in a tick window that already carried an attack is precisely
        // what `PacketOrderE` flags — and the very first crystal of a fight is where it happens,
        // because that is the one tick where the slot actually has to move.
        if (CrystalTickGuard.attackedRaw && player.mainHandItem.item !== Items.END_CRYSTAL) {
            return null
        }

        val hotbar = Slots.Hotbar.findSlot(Items.END_CRYSTAL)

        if (hotbar != null) {
            val index = hotbar.hotbarIndex ?: return null

            return when (Switch.switchMode) {
                SwitchMode.NONE -> index.takeIf { it == player.inventory.selectedSlot }
                else -> index
            }
        }

        if (Switch.switchMode != SwitchMode.INVENTORY) {
            return null
        }

        pullCrystalFromInventory()
        return null
    }

    private fun pullCrystalFromInventory() {
        if (!switchClock.hasElapsed(Pause.switchPause.toLong() * MS_PER_TICK)) {
            return
        }

        val source = Slots.Inventory.findSlot(Items.END_CRYSTAL) ?: return
        val sourceIndex = source.getIdForServerWithCurrentScreen() ?: return

        interaction.handleContainerInput(
            player.inventoryMenu.containerId,
            sourceIndex,
            player.inventory.selectedSlot,
            ContainerInput.SWAP,
            player
        )

        switchClock.reset()
    }

    /**
     * How many ticks ahead to aim, for the TARGET.
     *
     * `Auto` derives it from latency with a one-and-a-half multiplier — the round trip plus the
     * server's own processing, which is what the gap between deciding and exploding actually is. It
     * can legitimately come out as zero on a local connection, and that is correct: with no delay
     * there is nothing to lead.
     */
    private fun predictTicks(): Int = when (Main.predict) {
        Predict.OFF -> 0
        Predict.CUSTOM -> Main.predictTicks
        Predict.AUTO -> {
            val latency = (player.playerInfo?.latency ?: 0).toDouble()
            floor(latency * PREDICT_LATENCY_FACTOR / MS_PER_TICK).toInt()
                .coerceIn(0, CrystalPrediction.HORIZON)
        }
    }

    /**
     * How many ticks ahead to place OURSELVES.
     *
     * Deliberately a shorter horizon than the target's, and the source keeps them separate for a
     * reason: the target's lead is about where the blast has to land, ours is about where we will be
     * standing when it does. Ours has no latency multiplier.
     */
    private fun selfPredictTicks(): Int = when (Main.predict) {
        Predict.OFF -> 0
        Predict.CUSTOM -> Main.predictTicks
        Predict.AUTO -> {
            val latency = (player.playerInfo?.latency ?: 0).toDouble()
            floor(latency / MS_PER_TICK).toInt().coerceIn(0, CrystalPrediction.HORIZON)
        }
    }

    /**
     * Copy everything the calculation needs about somebody, here on the game thread.
     *
     * This is the fix for a hard crash, not a tidy-up. The worker used to read the live entity —
     * attributes, effects, equipment — and `LivingEntity.refreshDirtyAttributes` iterates the very
     * set `getAttribute` reaches into, so the game thread and the worker met inside it and the
     * client went down with a null iterator.
     *
     * The box is the PREDICTED one, not the current one: the damage the crystal deals is dealt where
     * they will be standing when it goes off.
     */
    private fun freeze(entity: Player, ticksAhead: Int): ConfigState.EntityState = ConfigState.EntityState(
        box = CrystalPrediction.box(entity, ticksAhead),
        position = CrystalPrediction.feet(entity, ticksAhead),
        health = entity.health,
        absorption = entity.absorptionAmount,
        armorValue = entity.armorValue.toFloat(),
        armorToughness = entity.getAttribute(Attributes.ARMOR_TOUGHNESS)?.value?.toFloat() ?: 0.0f,
        resistanceAmplifier = entity.getEffect(MobEffects.RESISTANCE)?.amplifier,
        protectionPoints = protectionPointsOf(entity),
        creative = entity.isCreative,
        usingItem = entity.isUsingItem,
        holdingShield = entity.mainHandItem.item === Items.SHIELD ||
            entity.offhandItem.item === Items.SHIELD,
        holdingBow = entity.isHolding(Items.BOW),
        lookAngle = entity.lookAngle
    )

    /**
     * Enchantment protection to credit somebody with.
     *
     * We cannot read another player's enchantments, so `AssumeBestArmor` answers the only question
     * available: guess high or guess low. High counts every worn piece as fully enchanted — eight
     * points, the cap — which under-estimates the damage and passes up hits that would land. Low
     * counts none of it and wastes crystals. Our OWN enchantments are readable, so they are read
     * rather than guessed either way.
     */
    private fun protectionPointsOf(entity: Player): Float {
        val guess = Damages.assumeBestArmor && entity !== player
        val registry = world.registryAccess().lookupOrThrow(Registries.ENCHANTMENT)
        val blastHolder = registry.getOrThrow(Enchantments.BLAST_PROTECTION)
        val plainHolder = registry.getOrThrow(Enchantments.PROTECTION)

        var points = 0.0f
        for (slot in ARMOR_SLOTS) {
            val stack = entity.getItemBySlot(slot)
            if (stack.isEmpty) {
                continue
            }

            points += if (guess) {
                ASSUMED_PROTECTION_PER_PIECE
            } else {
                // Blast protection counts double against an explosion; ordinary protection once.
                val blast = EnchantmentHelper.getItemEnchantmentLevel(blastHolder, stack)
                val plain = EnchantmentHelper.getItemEnchantmentLevel(plainHolder, stack)
                (blast * 2 + plain).toFloat()
            }
        }

        return points
    }

    /**
     * Friends near enough to be caught, as positions and remaining health.
     *
     * Collected here rather than in the calculation because the calculation may be running off the
     * game thread by then, and health is read now for the same reason.
     */
    private fun collectFriends(): List<ConfigState.FriendInfo> {
        val reach = maxOf(Place.placeRange, Break.breakRange).toDouble() + BLAST_MARGIN

        return world.players().asSequence()
            .filter { it !== player && it.isAlive && FriendManager.isFriend(it) }
            .filter { it.position().distanceToSqr(player.position()) <= reach * reach }
            .map { ConfigState.FriendInfo(it.position(), it.health + it.absorptionAmount) }
            .toList()
    }

    /**
     * Blow up the best crystal in range, if any is worth blowing up.
     *
     * A crystal already in the world is evaluated with the same damage model as a placement, so the
     * two are directly comparable and the module is not biased toward whichever it happens to check
     * first.
     */
    private fun pickBreakTarget(config: ConfigState): EndCrystal? {
        if (!breakClock.hasElapsed(delayMs(Break.breakDelay))) {
            return null
        }

        val eye = player.eyePosition

        // Scored by the SAME damage model placements use, then ranked by the same comparator. That
        // is what makes a break and a placement comparable at all — an earlier version took the
        // nearest crystal and bolted a bespoke safety check onto it, which left the module unable to
        // say that blowing up what is already standing beats spending a crystal on something better.
        //
        // The seven-block bound is the source's own and is deliberately not `BreakRange`: it trims
        // the candidate set before any ray is cast, and reach is judged afterwards by the aim search.
        val scored = world.entitiesForRendering()
            .filterIsInstance<EndCrystal>()
            // `LimitBreak` is what makes the already-attacked ledger a rule rather than a courtesy.
            // Off, a crystal may be hit again while the first hit is still in flight — faster, and
            // one more packet than the server needed.
            .filter { it.isAlive && !(Break.limitBreak && CrystalTracker.isAttacked(it.id)) }
            .filterNot { CrystalTracker.isGhost(it.id) }
            .filter { it.position().distanceToSqr(eye) <= BREAK_PREFILTER_SQ }
            .filter { isOldEnough(it) }
            .filter { crystalAimPoint(it, config) != null }
            .mapNotNull { crystal ->
                CrystalCalc.evaluateExplosion(crystal.position(), config)
                    ?.let { CalcResult(crystal, it) }
            }

        return bestOf(scored)?.breakTarget
    }

    /**
     * Whether a crystal has existed long enough to be worth hitting.
     *
     * `RandomizeDelay` makes this a small random age rather than none, so the gap between a crystal
     * appearing and being hit is not the same number every time. A perfectly constant reaction is a
     * stronger signal than a fast one.
     */
    private fun isOldEnough(crystal: EndCrystal): Boolean {
        if (!Break.randomizeDelay) {
            return true
        }

        val spread = (tickCounter % RANDOM_AGE_MODULO).toInt()
        val minimum = if (spread == 0) 2 else Random.nextInt(1, spread + 1)

        return crystal.tickCount >= minimum
    }

    /**
     * Where to aim on a crystal (`su.catlean.us.l`).
     *
     * Not a fixed offset and not the nearest surface point: a lattice of twenty-seven points spanning
     * the crystal's own volume — one block either side horizontally, two blocks up — ordered by
     * distance from the eye, taking the first that is actually within reach. Points that fail the
     * reach test are SKIPPED rather than clamped, which is what matters for a crystal above or below:
     * the closest point on it may be one we cannot legally interact with, and the next one along can
     * be.
     *
     * Null when nothing on the crystal is reachable, which is the same answer as "do not hit it".
     */
    private fun crystalAimPoint(crystal: EndCrystal, config: ConfigState): Vec3? {
        val eye = player.eyePosition
        val base = crystal.position()
        val candidates = ArrayList<Vec3>(LATTICE_STEPS * LATTICE_STEPS * LATTICE_STEPS)

        for (x in 0 until LATTICE_STEPS) {
            for (y in 0 until LATTICE_STEPS) {
                for (z in 0 until LATTICE_STEPS) {
                    candidates.add(Vec3(base.x - 1.0 + x, base.y + y, base.z - 1.0 + z))
                }
            }
        }

        return candidates
            .sortedBy { eye.distanceToSqr(it) }
            .firstOrNull { CrystalCalc.isReachableForBreak(it, config.predictedSelfPos, config) }
    }

    private fun doBreak(crystal: EndCrystal): Boolean {
        // The weapon swap BRACKETS the attack — it goes in before and the original slot comes back
        // after. Swapping without restoring leaves the player holding a sword out of a crystal
        // exchange, which is both surprising and, on the next tick, a missing crystal.
        val restoreTo = applyAntiWeakness()

        network.send(ServerboundAttackPacket(crystal.id))
        network.send(ServerboundSwingPacket(InteractionHand.MAIN_HAND))

        restoreTo?.let {
            player.inventory.selectedSlot = it
            interaction.ensureHasSentCarriedItem()
        }

        CrystalTracker.markAttacked(crystal.id)
        hideCrystal(crystal.id)
        CrystalTickGuard.markAttacked()
        breakClock.reset()
        lastActionMs = System.currentTimeMillis()
        return true
    }

    /**
     * Hide a crystal we have just attacked, client-side, for [Render.removeDelay] ms.
     *
     * The server has not destroyed it yet, so it stays on screen for a round trip — long enough to
     * hide what is behind it and to look like the attack did nothing. This makes the screen agree
     * with what is about to happen. It is cosmetic, and the delay is capped so a crystal the server
     * REFUSED to destroy does not stay invisible.
     */
    private fun hideCrystal(id: Int) {
        if (!Render.fakeCrystalRemove) {
            return
        }

        hiddenCrystals[id] = System.currentTimeMillis()
    }

    /** Whether a crystal is currently being hidden by `FakeCrystalRemove`. */
    fun isHidden(id: Int): Boolean {
        if (!Render.fakeCrystalRemove || currentTarget == null) {
            return false
        }

        val attackedAt = hiddenCrystals[id] ?: return false
        val age = System.currentTimeMillis() - attackedAt

        if (age >= VISIBLE_AGAIN_MS) {
            hiddenCrystals.remove(id)
            return false
        }

        // Hidden BETWEEN `RemoveDelay` and the hard ceiling, not before `RemoveDelay`. The crystal
        // stays visible for the first stretch — long enough that a break the server accepts simply
        // removes it and nothing was faked — and only then is hidden. The ceiling is what brings it
        // back when the server refused, so a fake removal cannot leave a crystal invisible forever.
        return age >= Render.removeDelay
    }

    /**
     * Place a crystal at the best position the calculation found, if there is one.
     *
     * "Best" is lethal first, then raw damage: a position that finishes the target is worth more
     * than one that hurts it more, because the fight ends either way and only one of them ends it
     * now.
     */
    /**
     * The placement to aim at, kept the same across ticks until it is used or goes stale.
     *
     * Re-picking every tick is what stopped the aim ever arriving. A commitment expires when its
     * position stops being placeable, or after [COMMIT_TICKS] — long enough for any turn, short
     * enough that a better position is not ignored while the fight moves.
     */
    private fun pickPlacement(config: ConfigState): CatleanBlockPlacer.Placement? {
        if (!placeClock.hasElapsed(delayMs(Place.placeDelay))) {
            return null
        }

        if (!passesRateGate()) {
            return null
        }

        val slot = crystalSlot() ?: return null

        lastScan = placementsFor(config)
        scannedThisTick = true
        renderedPos = null

        val best = lastScan
            .maxWithOrNull(
                compareBy<net.ccbluex.liquidbounce.features.module.modules.combat.crystal.calc.CalcResult> {
                    it.damageData.lethal
                }.thenBy { it.damageData.targetDamage }
            )
            ?: return null

        val hit = best.placeHit ?: return null

        if (!isStillValid(hit.blockPos)) {
            return null
        }

        renderedPos = hit.blockPos

        return CatleanBlockPlacer.placementFor(
            hit = hit,
            slot = slot,
            mode = Interaction.placeMode,
            switchMode = Interaction.placeSwitch
        )
    }

    private fun doPlace(placement: CatleanBlockPlacer.Placement): Boolean {
        // An attack has already gone out this tick, so this placement would share its tick window —
        // the pair `MultiActionsF` and `PacketOrderJ` look for. `OneTickAction` is the setting that
        // accepts that risk in exchange for the rate, so it is the setting that decides here.
        //
        // Refusing unconditionally, as this did, meant that any tick with a crystal in range lost
        // its placement: against another crystal user there is always one, so the module stopped
        // placing for the whole exchange and `OneTickAction` could never do anything.
        if (attackedThisTick && !Main.oneTickAction) {
            return false
        }

        if (placement.action() != CatleanBlockPlacer.PlacementOutcome.PLACED) {
            return false
        }

        CrystalTickGuard.markPlaced()

        placement.pos.let(CrystalTracker::markPlaced)
        syncClock.reset()
        fireIdPredict()
        placeClock.reset()
        lastActionMs = System.currentTimeMillis()
        return true
    }

    /**
     * This tick's placements, from whichever side of the thread boundary is in charge.
     *
     * Under `AsyncCalc` the answer is whatever the worker last finished, which is at least a tick
     * old — so [tryPlaceValid] re-checks the position before anything is sent. Synchronously it is
     * computed here and is exact.
     */
    private fun placementsFor(config: ConfigState): List<CalcResult> {
        if (!Main.asyncCalc) {
            return CrystalCalc.scanPlacements(config, ::isReserved)
        }

        CrystalCalcWorker.submit(config, ::isReserved, ModuleAutoBasePlace.running)
        return CrystalCalcWorker.result?.placements.orEmpty()
    }

    /**
     * Whether a position the calculation chose is still the position it thought it was.
     *
     * Only meaningful for an asynchronous result, and essential for one: between the scan and now
     * the support can have been mined, the cell filled, or a crystal placed into it by somebody
     * else. Cheap enough to run unconditionally.
     */
    private fun isStillValid(pos: BlockPos): Boolean {
        val state = world.getBlockState(pos)
        if (!state.`is`(Blocks.OBSIDIAN) && !state.`is`(Blocks.BEDROCK)) {
            return false
        }

        if (!world.isEmptyBlock(pos.above())) {
            return false
        }

        return !isReserved(pos)
    }

    /**
     * Whether a crystal already on its way would occupy this cell.
     *
     * `LimitPlace` decides how wide that reaches — see [CrystalTracker.isReserved]. Passed to the
     * scan as a function rather than a precomputed set because the answer is about volumes, and only
     * the tracker knows the shape.
     */
    internal fun isReserved(pos: BlockPos): Boolean =
        CrystalTracker.isReserved(pos, Place.limitPlace)

    /**
     * How positions are ordered.
     *
     * Lethal first, because the fight ends either way and only one of them ends it now. Then raw
     * damage. `MinimizeSelfDamage` adds a final tiebreak preferring the position that costs us less,
     * which only ever separates positions that were otherwise equal — it never trades away damage.
     */
    internal val ranking: Comparator<CalcResult>
        get() = compareBy<CalcResult> { it.damageData.lethal }
            .thenBy { it.damageData.targetDamage }

    /**
     * The best position, with `MinimizeSelfDamage` applied on top.
     *
     * The two settings work as a pair and neither means much alone. Minimizing self damage as a
     * plain tiebreak only ever separates positions that were already equal, which is almost never;
     * what makes it useful is being allowed to give up a LITTLE damage for a much safer position,
     * and `MaxDamageReduction` is how much — 1.5 damage by default.
     *
     */
    private fun bestOf(results: List<CalcResult>): CalcResult? {
        val best = results.maxWithOrNull(ranking) ?: return null

        if (!Damages.minimizeSelfDamage || results.size <= 1) {
            return best
        }

        // `MaxDamageReduction` is ONE number doing TWO jobs, which is why guessing at it went wrong:
        // the self-damage saving must EXCEED it before a swap is considered at all, and the target
        // damage given up must NOT exceed it unless the replacement still kills. The first half stops
        // the aura trading position for a rounding error; the second stops it trading away the hit.
        //
        // The first qualifying candidate in list order wins and the search stops — not the safest
        // one overall.
        for (candidate in results) {
            if (candidate === best) {
                continue
            }

            val saved = best.damageData.selfDamage - candidate.damageData.selfDamage
            if (saved <= Damages.maxDamageReduction) {
                continue
            }

            val given = best.damageData.targetDamage - candidate.damageData.targetDamage
            if (given > Damages.maxDamageReduction && !candidate.damageData.lethal) {
                continue
            }

            // A lethal position is only ever replaced by another lethal one.
            if (best.damageData.lethal && !candidate.damageData.lethal) {
                continue
            }

            return candidate
        }

        return best
    }

    /**
     * Whether we have crystals to spare.
     *
     * Belongs to `DamageSync`, which ships off — wiring it to the placement path directly meant
     * `StacksLeft` (1.5 stacks, ninety-six crystals) silently blocked everything for anyone carrying
     * a normal amount.
     */
    private fun hasCrystalsToSpare(): Boolean {
        if (!Damages.lowCrystals) {
            return true
        }

        val count = Slots.HotbarAndInventory
            .filter { it.itemStack.item === Items.END_CRYSTAL }
            .sumOf { it.itemStack.count }

        return count > Damages.stacksLeft * STACK_SIZE
    }

    /**
     * The `DamageSync` throttle: scaled by the server's tick rate rather than a fixed delay, because
     * what is being respected is how fast the server can actually accept placements.
     *
     * `FacePlaceSync` is the exception clause — a hit that finishes the target is let through, since
     * the throttle exists to avoid wasting crystals and that one is not wasted.
     */
    private fun passesRateGate(): Boolean {
        if (Damages.damageSync == DamageSync.OFF) {
            return true
        }

        if (!hasCrystalsToSpare()) {
            return false
        }

        if (Damages.damageSync == DamageSync.CONDITIONS && Damages.facePlaceSync) {
            val targetHp = currentTarget?.let { it.health + it.absorptionAmount } ?: 0.0f
            if (targetHp <= Damages.facePlaceHp) {
                return true
            }
        }

        val tps = ServerObserver.tps.coerceAtLeast(1.0)
        return syncClock.hasElapsed((SYNC_BASE_MS / tps).toLong())
    }

    /**
     * Whether the player is asking to eat rather than to fight.
     *
     * Narrow on purpose, as the source is: the use key held, a crystal in the MAIN hand and none in
     * the off hand — the exact situation where the aura has taken the hand the gapple was going to
     * be eaten from. `Silent` and `Inventory` are exempt because they hand the slot back themselves.
     */
    private fun wantsToEat(): Boolean {
        if (!mc.options.keyUse.isDown || !player.offhandItem.isEmpty) {
            return false
        }

        if (Switch.switchMode == SwitchMode.SILENT || Switch.switchMode == SwitchMode.INVENTORY) {
            return false
        }

        val holding = player.mainHandItem.item
        return holding === Items.ENCHANTED_GOLDEN_APPLE || holding === Items.GOLDEN_APPLE
    }

    /**
     * Put the gapple back in hand when the player is clearly trying to eat one.
     *
     * The active half of `GappleSwitch`: holding right-click with a crystal in hand means the aura
     * took the slot the gapple was in, so the held click does nothing at all. Only the enchanted
     * apple and only the hotbar, as the source has it.
     */
    private fun restoreGappleIfEating() {
        if (!Switch.gappleSwitch || !mc.options.keyUse.isDown) {
            return
        }

        if (!player.offhandItem.isEmpty || player.mainHandItem.item !== Items.END_CRYSTAL) {
            return
        }

        val gapple = Slots.Hotbar.findSlot(Items.ENCHANTED_GOLDEN_APPLE)?.hotbarIndex ?: return
        player.inventory.selectedSlot = gapple
        interaction.ensureHasSentCarriedItem()
    }

    /**
     * Obsidian on the ground within reach — somebody is breaking ender chests here.
     *
     * Both of these walk the entity list, so both are answered once per tick on the game thread and
     * carried in the snapshot rather than asked per candidate cell.
     */
    private fun hasDroppedObsidian(): Boolean = world
        .getEntitiesOfClass(ItemEntity::class.java, player.boundingBox.inflate(ECHEST_SCAN_RANGE))
        .any { it.item.item === Items.OBSIDIAN }

    private fun hasFreshArrowNear(target: Player): Boolean = world
        .getEntitiesOfClass(AbstractArrow::class.java, target.boundingBox.inflate(ARROW_SCAN_RANGE))
        .any { it.tickCount < FRESH_ARROW_TICKS }

    /**
     * Put a weapon in hand when Weakness would otherwise soak the punch.
     *
     * Strength does not simply cancel Weakness: the source requires the strength amplifier to be at
     * LEAST the weakness amplifier before it stops bothering. The weapon predicate is also wider than
     * swords and axes — pickaxes and shovels carry enough base damage, which matters when that is all
     * the hotbar has.
     *
     * Returns the slot to restore afterwards, or null when nothing was changed.
     */
    private fun applyAntiWeakness(): Int? {
        if (Switch.antiWeakness == SwitchMode.NONE) {
            return null
        }

        val weakness = player.getEffect(MobEffects.WEAKNESS) ?: return null
        val strength = player.getEffect(MobEffects.STRENGTH)
        if (strength != null && strength.amplifier >= weakness.amplifier) {
            return null
        }

        if (isWeapon(player.mainHandItem)) {
            return null
        }

        val weapon = Slots.Hotbar.findSlot { isWeapon(it) }?.hotbarIndex ?: return null
        val previous = player.inventory.selectedSlot

        player.inventory.selectedSlot = weapon
        interaction.ensureHasSentCarriedItem()
        return previous
    }

    private fun isWeapon(stack: ItemStack): Boolean =
        stack.isSword || stack.isAxe || stack.`is`(ItemTags.PICKAXES) || stack.`is`(ItemTags.SHOVELS)

    /**
     * Guess the crystal's entity id and hit it before we are told it exists.
     *
     * Both extra conditions narrow it to where the guess is likely to be right: a small world border
     * means few other entities competing for ids, and something being mined means the exchange is a
     * surround break rather than open field.
     */
    private fun fireIdPredict() {
        if (!IdPredict.idPredict) {
            return
        }

        if (IdPredict.onlyInDuels && world.worldBorder.size >= DUEL_BORDER_SIZE) {
            return
        }

        if (IdPredict.onlyBreakingSurround && !ModuleSpeedMine.running) {
            return
        }

        CrystalIdPredictor.onPlacementSent(
            IdPredict.idOffset,
            IdPredict.idAttacks,
            IdPredict.idDelay,
            IdPredict.swingOnce
        )
    }

    /**
     * Say so when the aura keeps failing at the same thing.
     *
     * The threshold scales with latency, as the source's does — a slow connection legitimately needs
     * more attempts before something is actually wrong. It reports a configuration that quietly
     * cannot work, which otherwise looks exactly like an aura with no target.
     */
    private fun noteFailure() {
        if (!Main.failNotify) {
            return
        }

        failures++
        val latency = (player.playerInfo?.latency ?: 0).toDouble()
        val threshold = max(MIN_FAILURES, ceil(latency / FAILURE_PING_DIVISOR).toInt())

        if (failures < threshold) {
            return
        }

        failures = 0
        chat("§c[AutoCrystal] §fFailed to place, change your config!")
    }

    private fun aimAt(rotation: Rotation) {
        RotationManager.setRotationTarget(
            RotationTarget(
                rotation = rotation,
                ticksUntilReset = 1,
                resetThreshold = RESET_THRESHOLD,
                considerInventory = Pause.inventory,
                movementCorrection = MovementCorrection.SILENT
            ),
            Priority.IMPORTANT_FOR_USAGE_2,
            this
        )
    }

    override fun onDisabled() {
        CrystalTracker.clear()
        CrystalCalcWorker.clear()
        lastScan = emptyList()
        currentTarget = null
        aimRotation = null
        renderedPos = null
        hiddenCrystals.clear()
        bilateralLock.set(false)
        super.onDisabled()
    }

    /**
     * Pick who to hit.
     *
     * Creative players are skipped by default because they cannot be hurt, and a target that cannot
     * be hurt keeps the whole calculation busy producing zeroes.
     */
    private fun selectTarget(): Player? {
        val eye = player.eyePosition
        val reach = maxOf(Place.placeRange, Break.breakRange) + TARGET_MARGIN
        val reachSq = reach.toDouble() * reach

        // Friends are excluded HERE, at selection. The source refuses to make one a target at all
        // rather than relying on the blast check further down — which only ever asks whether a
        // friend would be caught by a crystal aimed at somebody else, and would happily aim at the
        // friend themselves.
        val candidates = world.players().asSequence()
            .filter { it !== player && !it.isDeadOrDying && !FriendManager.isFriend(it) }
            .filter { !Targeting.ignoreCreative || !it.isCreative }
            .filter { !Targeting.ignoreNaked || !isNaked(it) }
            .filter { player.distanceTo(it) < reach }
            .sortedBy { player.distanceTo(it) }

        return when (Targeting.targetSort) {
            TargetSort.DISTANCE -> candidates.firstOrNull()
            TargetSort.HEALTH -> candidates.minByOrNull { it.health + it.absorptionAmount }

            // Yaw only, against the client's own yaw — the source does not consider pitch here, and
            // a crystal aura turning to a target above or below is not "looking away" from it.
            TargetSort.FOV -> candidates.minByOrNull { yawDeltaTo(it) }
        }
    }

    private fun isNaked(candidate: Player): Boolean = candidate.armorValue <= 0

    private fun yawDeltaTo(candidate: Player): Float {
        val dx = candidate.x - player.x
        val dz = candidate.z - player.z
        val toTarget = Mth.wrapDegrees(Math.toDegrees(atan2(dz, dx)).toFloat() - 90.0f)

        return abs(toTarget - Mth.wrapDegrees(player.yRot))
    }

    /**
     * Whether any armour piece the target wears is nearly spent.
     *
     * Durability is public on the stack, so this is readable for anybody — unlike enchantments. It
     * feeds the minimum-damage override: armour about to break makes the small hits worth taking.
     */
    private fun hasWornArmor(target: Player): Boolean = ARMOR_SLOTS.any { slot ->
        val stack = target.getItemBySlot(slot)

        !stack.isEmpty && stack.maxDamage > 0 &&
            (stack.maxDamage - stack.damageValue).toFloat() / stack.maxDamage * PERCENT <
            Damages.armorScale
    }

    /**
     * A configured delay in milliseconds, jittered when `RandomizeDelay` is on.
     *
     * An exactly constant interval between actions is a stronger signal than a fast one — it is a
     * property no hand produces. The jitter is a whole tick either way because that is the only
     * resolution the game actually has.
     */
    private fun delayMs(ticks: Int): Long {
        val base = ticks.toLong() * MS_PER_TICK
        if (!Break.randomizeDelay) {
            return base
        }

        return (base + Random.nextInt(0, MS_PER_TICK + 1)).coerceAtLeast(0L)
    }

    /** The cell a crystal occupies, drawn one block above its support. */
    private val CRYSTAL_BOX = AABB(0.0, 0.0, 0.0, 1.0, 2.0, 1.0)

    private const val MAX_ALPHA = 255

    /**
     * How far the rotation already on the wire may be from the one an action was computed for.
     *
     * This is NOT "the aim has arrived" — it cannot be. A vanilla client handles input at the top of
     * the tick and syncs position at the bottom, so its interactions are ALWAYS validated against the
     * previous tick's rotation; the same is true here, and demanding an exact match asks for
     * something no client achieves.
     *
     * It has to be TIGHT — `RotationPlace` ray-traces from the rotation to the block and rejects a
     * placement that does not hit it, so a few degrees of slack is a few degrees of not looking at
     * the block. It was widened to twenty at one point to stop the gate blocking everything; that
     * cured the symptom and caused the flag.
     *
     * What makes a tight value workable is that the placement is LATCHED — see [committed]. The aim
     * has one fixed point to reach instead of a new one every tick, so it does reach it.
     */
    private const val AIM_TOLERANCE = 2.0f

    /** How long a chosen placement is held while the aim travels to it. */
    /** How long an aim point keeps being requested after the last thing that wanted it. */
    private const val AIM_HOLD_MS = 500L

    /** Points per axis over the crystal's volume, as the original samples it. */
    private const val LATTICE_STEPS = 3

    /** How far the aim may be dragged off by something else before the plan is abandoned. */
    private const val RESET_THRESHOLD = 2.0f

    private const val MS_PER_TICK = 50

    private const val STACK_SIZE = 64

    /** Turns the remaining-durability fraction into the percentage `ArmorPercent` is expressed in. */
    private const val PERCENT = 100.0f

    /** The source's latency multiplier for the target's lead: round trip plus server processing. */
    private const val PREDICT_LATENCY_FACTOR = 1.5

    /** The source's own candidate bound for breaking, applied before any reach test. */
    private const val BREAK_PREFILTER_SQ = 49.0

    /** Spread of the randomised minimum crystal age, in ticks. */
    private const val RANDOM_AGE_MODULO = 4

    /** Failure threshold floor, and the latency divisor that scales it. */
    private const val MIN_FAILURES = 5
    private const val FAILURE_PING_DIVISOR = 25.0

    /** Divided by the server's tick rate to get the `DamageSync` interval. */
    private const val SYNC_BASE_MS = 510.0

    /** World border below which the fight counts as a duel for `PredictOnlyInDuels`. */
    private const val DUEL_BORDER_SIZE = 100.0

    /** How far to look for dropped obsidian around us. */
    private const val ECHEST_SCAN_RANGE = 6.0

    /** How far around the target an arrow counts, and how young it has to be. */
    private const val ARROW_SCAN_RANGE = 3.0
    private const val FRESH_ARROW_TICKS = 5

    /** Hard ceiling on a fake removal, so a refused break cannot hide a crystal indefinitely. */
    private const val VISIBLE_AGAIN_MS = 201L

    /** Protection points credited per worn piece when the real enchantments cannot be read. */
    private const val ASSUMED_PROTECTION_PER_PIECE = 8.0f

    private val ARMOR_SLOTS = arrayOf(
        EquipmentSlot.HEAD,
        EquipmentSlot.CHEST,
        EquipmentSlot.LEGS,
        EquipmentSlot.FEET
    )

    private const val DEBUG_INTERVAL_MS = 1_000L

    /** World border below which the fight counts as a duel for `PredictOnlyInDuels`. */

    /** Divided by the server's tick rate to get the `DamageSync` interval. */

    /** How long the anti-weakness weapon stays claimed before the slot goes back. */
    private const val ANTI_WEAKNESS_TICKS = 2

    /** Consecutive idle ticks before `FailNotify` says anything, and how often it may repeat. */
    private const val FAILURES_BEFORE_NOTIFY = 40
    private const val NOTIFY_INTERVAL_MS = 5_000L

    /** How far to look for dropped obsidian around us. */

    /** How far around the target an arrow counts, and how young it has to be. */

    /** Ceiling on automatic prediction: past this the extrapolation is guesswork. */
    private const val MAX_PREDICT_TICKS = 10

    /** How far past our own reach a friend can still be caught by a blast. */
    private const val BLAST_MARGIN = 12.0

    /** Targets a little past our own reach still matter: they are about to be inside it. */
    private const val TARGET_MARGIN = 12.0f

    enum class Timing(override val tag: String) : Tagged {
        VANILLA("Vanilla"), SEQUENTIAL("Sequential")
    }

    enum class OnCrystalSpawn(override val tag: String) : Tagged {
        NO_REACTION("NoReaction"), ATTACK("Attack"), ACTION_X("ActionX")
    }

    enum class SpawnTiming(override val tag: String) : Tagged {
        PACKET("Packet"), ADD_TO_WORLD("AddToWorld")
    }

    enum class Predict(override val tag: String) : Tagged {
        AUTO("Auto"), CUSTOM("Custom"), OFF("Off")
    }

    enum class DamageSync(override val tag: String) : Tagged {
        ALWAYS("Always"), CONDITIONS("Conditions"), OFF("Off")
    }

    enum class TargetSort(override val tag: String) : Tagged {
        DISTANCE("Distance"), FOV("Fov"), HEALTH("Health")
    }

    enum class TargetEsp(override val tag: String) : Tagged {
        OFF("Off"), COMETS("Comets"), SELECTION("Selection"), BLOOM_CIRCLE("BloomCircle")
    }

    /** `DEAFULT` in the original. The typo is not carried over. */
    enum class RenderMode(override val tag: String) : Tagged {
        SHADER("Shader"), DEFAULT("Default"), TECHNO("Techno"), OFF("Off")
    }

}
