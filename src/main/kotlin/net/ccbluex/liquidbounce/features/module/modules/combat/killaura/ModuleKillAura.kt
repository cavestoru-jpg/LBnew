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
package net.ccbluex.liquidbounce.features.module.modules.combat.killaura

import com.google.gson.JsonObject
import net.ccbluex.liquidbounce.config.types.group.ToggleableValueGroup
import net.ccbluex.liquidbounce.config.types.list.Tagged

import net.ccbluex.liquidbounce.event.events.RotationUpdateEvent
import net.ccbluex.liquidbounce.event.events.SprintEvent
import net.ccbluex.liquidbounce.event.events.WorldRenderEvent
import net.ccbluex.liquidbounce.event.handler
import net.ccbluex.liquidbounce.event.tickHandler
import net.ccbluex.liquidbounce.features.module.ClientModule
import net.ccbluex.liquidbounce.features.module.ModuleCategories
import net.ccbluex.liquidbounce.features.module.modules.combat.ModuleAutoWeapon
import net.ccbluex.liquidbounce.features.module.modules.combat.criticals.ModuleCriticals.CriticalsSelectionMode
import net.ccbluex.liquidbounce.features.module.modules.combat.ModuleAutoCrystal
import net.ccbluex.liquidbounce.features.module.modules.combat.elytratarget.ModuleElytraTarget
import net.ccbluex.liquidbounce.features.module.modules.combat.killaura.KillAuraRotationsValueGroup.KillAuraRotationTiming.ON_TICK
import net.ccbluex.liquidbounce.features.module.modules.combat.killaura.KillAuraRotationsValueGroup.KillAuraRotationTiming.SNAP
import net.ccbluex.liquidbounce.features.module.modules.combat.killaura.KillAuraRotationsValueGroup.KillAuraRotationTiming.TICKED
import net.ccbluex.liquidbounce.features.module.modules.combat.killaura.ModuleKillAura.RaycastMode.TRACE_ALL
import net.ccbluex.liquidbounce.features.module.modules.combat.killaura.ModuleKillAura.RaycastMode.TRACE_NONE
import net.ccbluex.liquidbounce.features.module.modules.combat.killaura.ModuleKillAura.RaycastMode.TRACE_ONLYENEMY
import net.ccbluex.liquidbounce.features.module.modules.combat.killaura.ModuleKillAura.waitTicks
import net.ccbluex.liquidbounce.features.module.modules.combat.killaura.features.KillAuraAutoBlock
import net.ccbluex.liquidbounce.features.module.modules.combat.killaura.features.KillAuraFailSwing
import net.ccbluex.liquidbounce.features.module.modules.combat.killaura.features.KillAuraFailSwing.dealWithFakeSwing
import net.ccbluex.liquidbounce.features.module.modules.combat.killaura.features.KillAuraFightBot
import net.ccbluex.liquidbounce.features.module.modules.combat.killaura.features.KillAuraNotifyWhenFail
import net.ccbluex.liquidbounce.features.module.modules.combat.killaura.features.KillAuraNotifyWhenFail.failedHits
import net.ccbluex.liquidbounce.features.module.modules.combat.killaura.features.KillAuraNotifyWhenFail.renderFailedHits
import net.ccbluex.liquidbounce.features.module.modules.combat.killaura.features.KillAuraRange
import net.ccbluex.liquidbounce.features.module.modules.combat.killaura.features.KillAuraRangeIndicator
import net.ccbluex.liquidbounce.features.module.modules.misc.debugrecorder.modes.GenericDebugRecorder
import net.ccbluex.liquidbounce.features.module.modules.render.ModuleDebug
import net.ccbluex.liquidbounce.features.module.modules.render.ModuleDebug.debugGeometry
import net.ccbluex.liquidbounce.features.module.modules.render.ModuleDebug.debugParameter
import net.ccbluex.liquidbounce.render.engine.type.Color4b
import net.ccbluex.liquidbounce.render.renderEnvironmentForWorld
import net.ccbluex.liquidbounce.utils.aiming.RotationManager
import net.ccbluex.liquidbounce.utils.aiming.data.Rotation
import net.ccbluex.liquidbounce.utils.aiming.data.RotationWithVector
import net.ccbluex.liquidbounce.utils.aiming.point.PointTracker
import net.ccbluex.liquidbounce.utils.aiming.preference.LeastDifferencePreference
import net.ccbluex.liquidbounce.utils.aiming.utils.raytraceBox
import net.ccbluex.liquidbounce.utils.aiming.utils.raytraceFanning
import net.ccbluex.liquidbounce.utils.block.SwingMode
import net.ccbluex.liquidbounce.utils.combat.CombatManager
import net.ccbluex.liquidbounce.utils.combat.attackEntity
import net.ccbluex.liquidbounce.utils.combat.shouldBeAttacked
import net.ccbluex.liquidbounce.utils.entity.rotation
import net.ccbluex.liquidbounce.utils.entity.squaredBoxedDistanceTo
import net.ccbluex.liquidbounce.utils.inventory.InventoryManager.isInventoryOpen
import net.ccbluex.liquidbounce.utils.inventory.isInContainerScreen

import net.ccbluex.liquidbounce.utils.kotlin.Priority
import net.ccbluex.liquidbounce.utils.math.pointAtProportion
import net.ccbluex.liquidbounce.utils.math.sq

import net.ccbluex.liquidbounce.utils.raytracing.findEntityInCrosshair
import net.ccbluex.liquidbounce.utils.raytracing.isLookingAtEntity
import net.ccbluex.liquidbounce.utils.render.TargetRenderer
import net.minecraft.client.gui.screens.inventory.ContainerScreen
import net.minecraft.world.entity.Entity
import net.minecraft.world.entity.LivingEntity
import net.minecraft.world.item.ItemStack
import net.minecraft.world.phys.AABB
import net.minecraft.world.phys.Vec3

/**
 * KillAura module
 *
 * Automatically attacks enemies.
 */
@Suppress("MagicNumber")
object ModuleKillAura : ClientModule("KillAura", ModuleCategories.COMBAT) {

    // Attack speed
    val clicker = tree(KillAuraClicker)
    val range = tree(KillAuraRange)
    val targetTracker = tree(KillAuraTargetTracker)

    // Rotation
    private val rotations = tree(KillAuraRotationsValueGroup)
    private val pointTracker = tree(PointTracker(this))

    private val requires by multiEnumChoice<KillAuraRequirements>("Requires")

    private val requirementsMet
        get() = requires.all { it.asBoolean }

    // Bypass techniques
    internal val raycast by enumChoice("Raycast", TRACE_ALL)
    private val criticalsSelectionMode by enumChoice("Criticals", CriticalsSelectionMode.SMART)
    private val keepSprint by boolean("KeepSprint", true)

    // Inventory Handling
    internal val ignoreOpenInventory by boolean("IgnoreOpenInventory", true)
    internal val simulateInventoryClosing by boolean("SimulateInventoryClosing", true)

    /**
     * The use of suspend [waitTicks] is a bit too
     * risky for a large and complex module
     * such as KillAura. So back to the basics.
     */
    internal var waitTicks = 0

    /**
     * Human reaction delay before the first strike. Once the aim first lands on a hittable target,
     * KillAura waits a randomized [HitDelay.delay] (ms, sampled from-to) before the first hit, so a
     * fresh engagement doesn't fire the instant the crosshair snaps on — it reacts like a person.
     * Re-rolled every time a target is (re-)acquired; subsequent hits on the same locked target are
     * governed by the normal clicker CPS, not this delay.
     */
    object HitDelay : ToggleableValueGroup(this, "HitDelay", false) {
        val delay by intRange("Delay", 150..250, 0..2000, "ms")
    }

    // Nanotime the aim first became hittable this engagement (0 = not currently acquired), plus the
    // reaction delay rolled for it.
    private var aimAcquiredAt = 0L
    private var rolledHitDelayMs = 0

    init {
        tree(KillAuraAutoBlock)
        tree(HitDelay)
        tree(TargetRenderer(this) {
            targetTracker.target?.takeUnless { ModuleElytraTarget.isSameTargetRendering(it) }
        })
        tree(KillAuraFailSwing)
        tree(KillAuraFightBot)
        tree(KillAuraRangeIndicator)
    }

    override fun onDisabled() {
        targetTracker.reset()
        failedHits.clear()
        KillAuraNotifyWhenFail.failedHitsIncrement = 0
        resetHitDelay()
    }

    @Suppress("unused")
    private val renderHandler = handler<WorldRenderEvent> { event ->
        renderFailedHits(event.matrixStack)
        renderEnvironmentForWorld(event.matrixStack) {
            KillAuraRangeIndicator.render(this, event.partialTicks)
        }
    }

    @Suppress("unused")
    private val rotationUpdateHandler = handler<RotationUpdateEvent> {
        if (waitTicks > 0) {
            waitTicks--
        }

        // Make sure killaura-logic is not running while inventory is open
        val isInInventoryScreen = isInventoryOpen || mc.screen is ContainerScreen
        val shouldResetTarget = player.isSpectator || player.isDeadOrDying || !requirementsMet

        if (isInInventoryScreen && !ignoreOpenInventory || shouldResetTarget) {
            // Reset current target
            targetTracker.reset()
            return@handler
        }

        // Update the current target tracker to make sure you attack the best enemy
        updateTarget()

        // Update Auto Weapon
        ModuleAutoWeapon.onTarget(targetTracker.target)
    }

    @Suppress("unused")
    private val gameHandler = tickHandler {
        if (player.isDeadOrDying || player.isSpectator) {
            return@tickHandler
        }

        // Check if there is target to attack
        val target = targetTracker.target

        if (CombatManager.shouldPauseCombat) {
            KillAuraAutoBlock.stopBlocking()
            return@tickHandler
        }

        if (target == null) {
            // No target — reset the reaction timer so the next engagement re-rolls its delay.
            resetHitDelay()

            val hasUnblocked = KillAuraAutoBlock.stopBlocking()

            // Deal with fake swing when there is no target
            if (KillAuraFailSwing.enabled && requirementsMet) {
                if (hasUnblocked && KillAuraAutoBlock.pauseOnUnblockTicks > 0) {
                    waitTicks = KillAuraAutoBlock.pauseOnUnblockTicks
                } else {
                    dealWithFakeSwing(null)
                }
            }
            return@tickHandler
        }

        // Check if the module should (not) continue after the blocking state is updated
        if (!requirementsMet) {
            return@tickHandler
        }

        val rotation = (if (rotations.rotationTiming == ON_TICK || rotations.rotationTiming == TICKED) {
            // [ON_TICK] and [TICKED] resolve the strike rotation freshly here instead of trusting
            // the last AngleSmooth step ([RotationManager.currentRotation]). A slow smoother may
            // not have closed the full gap in the aim phase, and a ray-check against that
            // not-yet-arrived rotation would report "not looking at entity" → the hit is skipped
            // and the cycle has to repeat, which reads as a strike delay. Computing the on-target
            // rotation directly means the strike can fire the instant the weapon is ready, even if
            // the visible crosshair is still catching up.
            findRotation(target, range.interactionRange, range.interactionThroughWallsRange)?.rotation
        } else {
            null
        } ?: RotationManager.currentRotation ?: player.rotation).normalize()

        val crosshairTarget = when {
            raycast != TRACE_NONE -> {
                findEntityInCrosshair(range.interactionRange.toDouble(), rotation, predicate = {
                    when (raycast) {
                        TRACE_ONLYENEMY -> it.shouldBeAttacked()
                        TRACE_ALL -> true
                        else -> false
                    }
                })?.entity ?: target
            }
            else -> target
        }

        if (crosshairTarget is LivingEntity && crosshairTarget.shouldBeAttacked() && crosshairTarget != target) {
            targetTracker.target = crosshairTarget
        }

        prepareSprintForCrit()
        attackTarget(crosshairTarget, rotation)
    }

    // True while sprint should be suppressed for an upcoming crit.
    // Active whenever we're in the air with a live target in any non-Ignore crit mode,
    // unless we're in the post-attack recovery window that lets the player sprint briefly
    // between hits. Sprint is stopped via the SprintEvent handler (vanilla movement-tick
    // path) — no explicit STOP_SPRINTING packet is sent directly before the attack.
    val shouldBlockSprinting
        get() = !ModuleElytraTarget.running
            && criticalsSelectionMode != CriticalsSelectionMode.IGNORE
            && !player.onGround()
            && targetTracker.target != null
            && !isInSprintRecoveryWindow

    // After each crit attack, allow the player to sprint for this many ticks before
    // blocking sprint again. Keeps the sprint pattern natural between hits.
    private val sprintRecoverTicks by intRange("SprintRecoverTicks", 0..0, 0..20, "ticks")
    private var sprintBlockUntilTick: Int = Int.MIN_VALUE
    private val isInSprintRecoveryWindow: Boolean
        get() = (mc.player?.tickCount ?: Int.MAX_VALUE) < sprintBlockUntilTick

    // Fanned aim anchor (Human/Chaotic smoothers), held as box-relative proportions so it
    // tracks the moving target between re-rolls instead of teleporting to a fresh random spot
    // every tick. Per-tick re-rolling kept path-based smoothers from ever converging on the
    // hitbox (the "rotation goes strange / never locks on" bug). Re-rolled on a short window.
    private var heldFanProp: Vec3? = null
    private var fanTicksLeft = 0

    @Suppress("unused")
    private val sprintHandler = handler<SprintEvent> { event ->
        if (shouldBlockSprinting && (event.source == SprintEvent.Source.MOVEMENT_TICK ||
                event.source == SprintEvent.Source.INPUT)) {
            event.sprint = false
        }
    }

    /**
     * Clears the local sprint flag so [sendIsSprintingIfNeeded] in the movement tick
     * (which fires AFTER our game handler) sends STOP_SPRINTING naturally through the
     * movement path. The attack fires on the NEXT tick, so the server sees
     * [STOP_SPRINTING from movement] → [attack] in the correct order — a crit.
     *
     * No explicit STOP_SPRINTING packet is sent from our code, so BadPacketsF cannot
     * trigger. [player.isSprinting] = false is set without going through the network.
     */
    private fun prepareSprintForCrit() {
        if (!shouldBlockSprinting) return
        if (!player.isSprinting) return
        player.isSprinting = false
    }

    @Suppress("CognitiveComplexMethod", "CyclomaticComplexMethod")
    private fun attackTarget(target: Entity, rotation: Rotation) {
        // Make it seem like we are blocking
        KillAuraAutoBlock.makeSeemBlock()

        debugParameter("Rotation") { rotation }
        debugParameter("Target") { target.scoreboardName }

        val attackHitResult = isLookingAtEntity(
            toEntity = target,
            rotation = rotation,
            range = range.interactionRange.toDouble(),
            throughWallsRange = range.interactionThroughWallsRange.toDouble()
        )

        debugParameter("Target Hit Result") { attackHitResult?.location }

        val isInRange = ModuleElytraTarget.canIgnoreKillAuraRotations ||
            attackHitResult != null && range.isInRange(pos = attackHitResult.location)
        debugParameter("Is In Range") { isInRange }

        // Check if our target is in range, otherwise deal with auto block
        if (!isInRange) {
            // Aim isn't on a hittable target — drop the reaction timer so re-acquiring re-rolls it.
            resetHitDelay()

            if (KillAuraAutoBlock.enabled && KillAuraAutoBlock.onScanRange &&
                player.squaredBoxedDistanceTo(target) <= range.scanRange.sq()) {
                if (KillAuraClicker.ticksSinceLastClick >= KillAuraAutoBlock.reblockTicks) {
                    KillAuraAutoBlock.startBlocking()
                }

                return
            }

            // Make sure we are not blocking
            val hasUnblocked = KillAuraAutoBlock.stopBlocking()
            if (hasUnblocked && KillAuraAutoBlock.pauseOnUnblockTicks > 0) {
                waitTicks = KillAuraAutoBlock.pauseOnUnblockTicks
            }else if (KillAuraFailSwing.enabled) {
                dealWithFakeSwing(target)
            }
            return
        }

        debugParameter("Valid Rotation") { rotation }

        val mainHandStack = player.mainHandItem

        // Human reaction delay: hold the first strike of an engagement until the rolled delay has
        // elapsed. Keep auto-blocking while we wait so the pause reads as a defensive beat.
        if (!hitDelayElapsed()) {
            if (KillAuraClicker.ticksSinceLastClick >= KillAuraAutoBlock.reblockTicks) {
                KillAuraAutoBlock.startBlocking()
            }
            return
        }

        // Attack enemy, according to the attack scheduler
        if (clicker.isClickTick && canAttackNow(target, mainHandStack) &&
            !KillAuraAutoBlock.isPrioritizingBlocking) {
            clicker.prepareForAttack(rotation) {
                // On each click, we check if we are still ready to attack
                if (!canAttackNow(target, mainHandStack)) {
                    return@prepareForAttack false
                }

                // Attack enemy
                attackEntity(target, SwingMode.DO_NOT_HIDE, keepSprint && !shouldBlockSprinting)
                // After a crit attack, open a window where sprint is allowed again.
                if (criticalsSelectionMode != CriticalsSelectionMode.IGNORE) {
                    val recover = sprintRecoverTicks.random()
                    if (recover > 0) sprintBlockUntilTick = player.tickCount + recover
                }
                range.update()
                KillAuraNotifyWhenFail.failedHitsIncrement = 0
                KillAuraAutoBlock.hasBlockedSinceAttack = false

                GenericDebugRecorder.recordDebugInfo(ModuleKillAura, "attackEntity", JsonObject().apply {
                    add("player", GenericDebugRecorder.debugObject(player))
                    add("targetPos", GenericDebugRecorder.debugObject(target))
                })

                true
            }
        } else if (KillAuraClicker.ticksSinceLastClick >= KillAuraAutoBlock.reblockTicks) {
            KillAuraAutoBlock.startBlocking()
        }
    }

    private fun updateTarget() {
        // Calculate maximum range based on enemy distance
        val maximumRange = if (targetTracker.closestSquaredEnemyDistance > range.interactionRange.sq()) {
            range.scanRange
        } else {
            range.interactionRange
        }

        debugParameter("Maximum Range") { maximumRange }
        debugParameter("Range") { range }
        val squaredMaxRange = maximumRange.sq()
        val squaredNormalRange = range.interactionRange.sq()

        // Find a suitable target
        val target = targetTracker.targets()
            .filter { entity -> entity.squaredBoxedDistanceTo(player) <= squaredMaxRange }
            .sortedBy { entity -> if (entity.squaredBoxedDistanceTo(player) <= squaredNormalRange) 0 else 1 }
            .firstOrNull { entity -> processTarget(entity, maximumRange, range.interactionThroughWallsRange) }

        if (target != null) {
            targetTracker.target = target
        } else if (KillAuraFightBot.enabled) {
            KillAuraFightBot.updateTarget()

            if (!ModuleAutoCrystal.isRotating) {
                RotationManager.setRotationTarget(
                    rotations.toRotationTarget(
                        KillAuraFightBot.getMovementRotation(),
                        considerInventory = !ignoreOpenInventory
                    ),
                    priority = Priority.IMPORTANT_FOR_USAGE_2,
                    provider = ModuleKillAura
                )
            }
        } else {
            targetTracker.reset()
        }
    }

    @Suppress("ReturnCount")
    private fun processTarget(
        entity: LivingEntity,
        range: Float,
        wallsRange: Float
    ): Boolean {
        val (rotation, _) = findRotation(entity, range, wallsRange) ?: return false
        val ticks = rotations.calculateTicks(rotation)
        debugParameter("Rotation Ticks") { ticks }

        when (rotations.rotationTiming) {

            // SNAP holds the player's natural rotation until a click is imminent, then hands the
            // rotation target to the regular RotationManager pipeline. The chosen AngleSmooth
            // does the actual motion (Linear 180/180 → 1-tick snap; slower smoother → brief
            // multi-tick aim). The lead window is randomized per tick so two attacks never fire
            // at the same pre-click offset.
            SNAP -> if (!rotations.snapGateOpen()) {
                return true
            }

            // [ON_TICK] will always instantly aim onto the target on attack, however, if
            // our rotation is unable to be ready in time, we can at least start aiming towards
            // the target.
            ON_TICK -> if (ticks <= 1) {
                return true
            }

            // [TICKED] runs a fixed rotate → strike → release cycle of [AimTicks] homing ticks
            // plus one strike tick plus one instant release back to the cursor (minimum 3 ticks
            // at AimTicks = 1). Like SNAP it only feeds RotationManager while a click is exactly
            // AimTicks ticks away, so the homing phase ends right on the strike tick.
            TICKED -> if (!rotations.tickedGateOpen()) {
                return true
            }

            else -> {
                // Continue with regular aiming
            }
        }

        // Yield rotation control to AutoCrystal while it is actively aiming (higher priority)
        if (!ModuleAutoCrystal.isRotating) {
            RotationManager.setRotationTarget(
                rotations.toRotationTarget(
                    rotation,
                    entity,
                    considerInventory = !ignoreOpenInventory
                ),
                priority = Priority.IMPORTANT_FOR_USAGE_2,
                provider = this@ModuleKillAura
            )
        }
        return true
    }

    /**
     * Get the best spot to attack the entity
     *
     * @param entity The entity to attack
     * @param range The range to attack the entity (NOT SQUARED)
     *
     *  @return The best spot to attack the entity
     */
    private fun findRotation(entity: Entity, range: Float, wallsRange: Float): RotationWithVector? {
        val eyes = player.eyePosition
        val point = pointTracker.findPoint(eyes, entity)

        debugGeometry("Box") { ModuleDebug.DebuggedBox(point.box, Color4b.ORANGE.with(a = 90)) }
        debugGeometry("Point") { ModuleDebug.DebuggedPoint(point.pos, Color4b.WHITE, size = 0.1) }

        // Strong humanizers (Human, Chaotic) get a fanning aim-point picker: many random spots
        // on the hitbox, then a random pick from the few closest to the current rotation. The
        // chosen anchor is HELD (as box-relative proportions, so it tracks the moving target) for a
        // short window rather than re-rolled every tick — a per-tick re-roll gives the smoother a
        // new target each tick, so a path-based smoother (Human) never converges and the crosshair
        // wanders without locking on. Re-rolling on a window gives a fresh anchor every few ticks
        // while staying stable enough to actually aim.
        if (rotations.prefersFannedAimPoint) {
            val currentRotation = RotationManager.currentRotation ?: player.rotation

            if (heldFanProp == null || fanTicksLeft <= 0) {
                val fanned = raytraceFanning(
                    eyes = eyes,
                    box = point.box,
                    currentRotation = currentRotation,
                    range = range.toDouble(),
                    wallsRange = wallsRange.toDouble(),
                ) ?: if (rotations.aimThroughWalls) {
                    raytraceFanning(
                        eyes = eyes,
                        box = point.box,
                        currentRotation = currentRotation,
                        range = range.toDouble(),
                        wallsRange = range.toDouble(),
                    )
                } else {
                    null
                }

                if (fanned != null) {
                    heldFanProp = boxProportionOf(fanned.vec, point.box)
                    fanTicksLeft = (5..9).random()
                }
            }
            fanTicksLeft--

            val prop = heldFanProp
            if (prop != null) {
                // Aim at the stable held spot via the normal box raytrace (handles range/visibility
                // and box clamping). If it's no longer reachable, drop it so we re-roll next tick.
                val spot = point.box.pointAtProportion(prop.x, prop.y, prop.z)
                val pref = LeastDifferencePreference.leastDifferenceToLastPoint(eyes, spot)
                val fannedRotation = raytraceBox(
                    eyes = eyes,
                    box = point.box,
                    range = range.toDouble(),
                    wallsRange = wallsRange.toDouble(),
                    rotationPreference = pref,
                ) ?: if (rotations.aimThroughWalls) {
                    raytraceBox(
                        eyes = eyes,
                        box = point.box,
                        range = range.toDouble(),
                        wallsRange = range.toDouble(),
                        rotationPreference = pref,
                    )
                } else {
                    null
                }

                if (fannedRotation != null) {
                    return fannedRotation
                }
                heldFanProp = null
            }
            // Fall through to the deterministic raytraceBox path if fanning produced nothing usable.
        }

        val rotationPreference = LeastDifferencePreference.leastDifferenceToLastPoint(eyes, point.pos)

        // raytrace to the point
        val rotation = raytraceBox(
            eyes = eyes,
            box = point.box,
            range = range.toDouble(),
            wallsRange = wallsRange.toDouble(),
            rotationPreference = rotationPreference
        )

        return if (rotation == null && rotations.aimThroughWalls) {
            val rotationThroughWalls = raytraceBox(
                eyes = eyes,
                box = point.box,
                // Since [range] is squared, we need to square root
                range = range.toDouble(),
                wallsRange = range.toDouble(),
                rotationPreference = rotationPreference
            )

            rotationThroughWalls
        } else {
            rotation
        }
    }

    /** Converts a world point on [box] to its clamped [0,1] proportion along each axis. */
    private fun boxProportionOf(v: Vec3, box: AABB): Vec3 = Vec3(
        if (box.xsize > 0) ((v.x - box.minX) / box.xsize).coerceIn(0.0, 1.0) else 0.5,
        if (box.ysize > 0) ((v.y - box.minY) / box.ysize).coerceIn(0.0, 1.0) else 0.5,
        if (box.zsize > 0) ((v.z - box.minZ) / box.zsize).coerceIn(0.0, 1.0) else 0.5,
    )

    /**
     * Check if we can attack the target at the current moment
     */
    internal fun canAttackNow(
        target: Entity? = null,
        itemStack: ItemStack = player.mainHandItem,
    ): Boolean {
        if (!itemStack.isItemEnabled(world.enabledFeatures())) {
            return false
        }

        if (player.cannotAttackWithItem(itemStack, 0)) {
            return false
        }

        val criticalHitAllowed = target == null || player.isFallFlying || criticalsSelectionMode.isCriticalHit(target)
        if (!criticalHitAllowed) {
            return false
        }

        val isInventoryBlockingAttack = (isInventoryOpen || isInContainerScreen) &&
            !ignoreOpenInventory && !simulateInventoryClosing
        return !isInventoryBlockingAttack
    }

    /**
     * Reaction-delay gate. Called every tick the aim is on a hittable target: on the first such
     * tick of an engagement it stamps [aimAcquiredAt] and rolls a delay from [HitDelay.delay];
     * returns true only once that many milliseconds have elapsed. Disabled group = always ready.
     */
    private fun hitDelayElapsed(): Boolean {
        if (!HitDelay.enabled) {
            aimAcquiredAt = 0L
            return true
        }

        val now = System.nanoTime()
        if (aimAcquiredAt == 0L) {
            aimAcquiredAt = now
            rolledHitDelayMs = HitDelay.delay.random()
        }

        val elapsedMs = (now - aimAcquiredAt) / 1_000_000L
        debugParameter("Hit Delay Left") { (rolledHitDelayMs - elapsedMs).coerceAtLeast(0L) }
        return elapsedMs >= rolledHitDelayMs
    }

    /** Clears the reaction-delay timer so the next target acquisition re-rolls the delay. */
    private fun resetHitDelay() {
        aimAcquiredAt = 0L
    }

    enum class RaycastMode(override val tag: String) : Tagged {
        TRACE_NONE("None"),
        TRACE_ONLYENEMY("Enemy"),
        TRACE_ALL("All")
    }

}
