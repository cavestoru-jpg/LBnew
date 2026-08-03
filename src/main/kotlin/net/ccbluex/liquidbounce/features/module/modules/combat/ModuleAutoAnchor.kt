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

import net.ccbluex.liquidbounce.event.events.GameTickEvent
import net.ccbluex.liquidbounce.event.events.WorldRenderEvent
import net.ccbluex.liquidbounce.event.handler
import net.ccbluex.liquidbounce.features.module.ClientModule
import net.ccbluex.liquidbounce.features.module.ModuleCategories
import net.ccbluex.liquidbounce.render.drawBox
import net.ccbluex.liquidbounce.render.engine.type.Color4b
import net.ccbluex.liquidbounce.render.renderEnvironmentForWorld
import net.ccbluex.liquidbounce.render.withPositionRelativeToCamera
import net.ccbluex.liquidbounce.utils.aiming.RotationsValueGroup
import net.ccbluex.liquidbounce.utils.block.getState
import net.ccbluex.liquidbounce.utils.block.isCharged
import net.ccbluex.liquidbounce.utils.client.Chronometer
import net.ccbluex.liquidbounce.utils.client.player
import net.ccbluex.liquidbounce.utils.client.world
import net.ccbluex.liquidbounce.utils.inventory.Slots
import net.ccbluex.liquidbounce.utils.inventory.findClosestSlot
import net.minecraft.core.BlockPos
import net.minecraft.core.Direction
import net.minecraft.world.entity.player.Player
import net.minecraft.world.item.Item
import net.minecraft.world.item.Items
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.level.block.RespawnAnchorBlock
import net.minecraft.world.phys.AABB
import net.minecraft.world.phys.Vec3
import kotlin.math.sqrt

/**
 * AutoAnchor module
 *
 * Anti-cheat-safe respawn-anchor combat for Minecraft 1.21.1.
 * Finds a charged respawn anchor near the target and detonates it.
 *
 * Ported from ThunderHack-Recode and rewritten to respect LiquidBounce's rotation,
 * raycast, placement and delay abstractions.
 */
@Suppress("MagicNumber", "TooManyFunctions")
object ModuleAutoAnchor : ClientModule("AutoAnchor", ModuleCategories.COMBAT) {

    private val autoCharge by boolean("AutoCharge", true)
    private val autoDetonate by boolean("AutoDetonate", true)
    private val autoPlace by boolean("AutoPlace", true)
    private val antiFriend by boolean("AntiFriend", true)
    private val noSelfDamage by boolean("NoSelfDamage", true)
    private val onlyAirborne by boolean("OnlyAirborne", true)
    private val highlight by boolean("Highlight", true)
    private val range by float("Range", 4.0f, 1.0f..6.0f)
    private val wallsRange by float("WallsRange", 3.0f, 0.0f..6.0f)
    private val placeDelay by int("PlaceDelay", 100, 0..1000, "ms")
    private val chargeDelay by int("ChargeDelay", 50, 0..1000, "ms")
    private val detonateDelay by int("DetonateDelay", 50, 0..1000, "ms")
    private val actionRate by int("ActionRate", 12, 1..20)
    private val minDamage by float("MinDamage", 6.0f, 0.0f..36.0f)
    private val maxSelfDamage by float("MaxSelfDamage", 8.0f, 0.0f..36.0f)

    private val rotations = tree(RotationsValueGroup(this))

    private var currentTarget: Player? = null
    private var targetAnchor: BlockPos? = null
    private var targetBase: BlockPos? = null
    private var renderAnchor: BlockPos? = null
    private var renderBase: BlockPos? = null
    private var renderCharge: BlockPos? = null

    private val chargeChronometer = Chronometer()
    private val detonateChronometer = Chronometer()
    private val placeChronometer = Chronometer()
    private var actionsThisWindow = 0
    private var windowStart = 0L
    private var lastActionTick = 0

    override fun onEnabled() {
        chargeChronometer.reset()
        detonateChronometer.reset()
        placeChronometer.reset()
        actionsThisWindow = 0
        windowStart = 0L
        lastActionTick = 0
        super.onEnabled()
    }

    override fun onDisabled() {
        AutoAnchorInteractor.flushRestore()
        currentTarget = null
        targetAnchor = null
        targetBase = null
        renderAnchor = null
        renderBase = null
        renderCharge = null
        actionsThisWindow = 0
    }

    private val tickHandler = handler<GameTickEvent> {
        // Hand back the hotbar slot owed from the previous tick's interaction FIRST — never a
        // held-item change in the same tick-window as a use packet (Grim PacketOrderE).
        AutoAnchorInteractor.tickRestore()

        val target = AutoAnchorFinder.findTarget(range) ?: run {
            clearTarget()
            return@handler
        }
        currentTarget = target

        val now = System.currentTimeMillis()
        if (now - windowStart >= 1000L) {
            actionsThisWindow = 0
            windowStart = now
        }

        if (actionsThisWindow >= actionRate || player.tickCount == lastActionTick) {
            return@handler
        }

        val jitter = if (actionRate > 1) (0..50).random() else 0
        val anchor = AutoAnchorFinder.findBestAnchor(target, range, minDamage, maxSelfDamage,
            antiFriend, noSelfDamage)

        val state = anchor?.getState()
        val block = state?.block as? RespawnAnchorBlock

        if (anchor != null && block != null) {
            targetAnchor = anchor
            targetBase = null
            renderAnchor = anchor
            renderBase = null

            val charged = block.isCharged(state)

            // Commit to an anchor we are working: while it still needs charging or detonating,
            // this handler owns the whole tick and NEVER falls through to placement. Otherwise a
            // charge/detonate that merely aims this tick (rotation not settled), or waits on its
            // delay or the airborne gate, would drop into the place branch and spam fresh anchors
            // instead of finishing the one already down — exactly the "places 3, charges none" bug.
            if (!charged && autoCharge) {
                if (chargeChronometer.hasAtLeastElapsed(chargeDelay.toLong() + jitter) && tryCharge(anchor)) {
                    chargeChronometer.reset()
                    actionsThisWindow++
                    lastActionTick = player.tickCount
                    renderCharge = anchor
                }
                return@handler
            }

            if (charged && autoDetonate) {
                // Waiting for the target to leave the ground is a deliberate hold, not a reason to
                // keep placing — we already have a charged anchor ready for the moment they jump.
                if (!onlyAirborne || !target.onGround()) {
                    if (detonateChronometer.hasAtLeastElapsed(detonateDelay.toLong() + jitter) &&
                        tryDetonate(anchor)
                    ) {
                        detonateChronometer.reset()
                        chargeChronometer.reset()
                        placeChronometer.reset()
                        actionsThisWindow++
                        lastActionTick = player.tickCount
                    }
                }
                return@handler
            }
        }

        if (autoPlace && placeChronometer.hasAtLeastElapsed(placeDelay.toLong() + jitter)) {
            val base = targetBase?.takeIf { isStillValidPlacement(it) }
                ?: AutoAnchorFinder.findAnchorPlacement(target, range, minDamage, maxSelfDamage,
                    antiFriend, noSelfDamage)
            if (base != null) {
                targetBase = base
                renderBase = base
                if (tryPlaceAnchor(base)) {
                    targetBase = null
                    placeChronometer.reset()
                    chargeChronometer.reset(System.currentTimeMillis() - chargeDelay.toLong())
                    detonateChronometer.reset(System.currentTimeMillis() - detonateDelay.toLong())
                    actionsThisWindow++
                    lastActionTick = player.tickCount
                    return@handler
                }
            } else {
                targetBase = null
                renderBase = null
            }
        }

        if (anchor == null) {
            clearAnchor()
        }
    }

    private fun isStillValidPlacement(base: BlockPos): Boolean {
        val placePos = base.above()
        val state = base.getState() ?: return false
        val validBase = state.block == Blocks.OBSIDIAN || state.block == Blocks.BEDROCK
        val inRange = sqrt(player.position().distanceToSqr(placePos.center)) <= range
        return validBase && world.getBlockState(placePos).isAir && inRange
    }


    private val renderHandler = handler<WorldRenderEvent> { event ->
        if (!highlight) return@handler

        renderEnvironmentForWorld(event.matrixStack) {
            renderAnchor?.let { pos ->
                val color = if (isChargedAnchor(pos)) Color4b(0, 255, 0, 96) else Color4b(255, 165, 0, 96)
                withPositionRelativeToCamera(Vec3.atLowerCornerOf(pos)) {
                    drawBox(AABB(0.0, 0.0, 0.0, 1.0, 1.0, 1.0), color, null)
                }
            }
        }
    }

    private fun isChargedAnchor(pos: BlockPos): Boolean {
        val state = pos.getState() ?: return false
        val block = state.block as? RespawnAnchorBlock ?: return false
        return block.isCharged(state)
    }

    private fun clearTarget() {
        currentTarget = null
        targetAnchor = null
        renderAnchor = null
        renderCharge = null
    }

    private fun clearAnchor() {
        targetAnchor = null
        targetBase = null
        renderAnchor = null
        renderBase = null
        renderCharge = null
    }

    private fun getSlot(item: Item): Int? =
        Slots.OffhandWithHotbar.findClosestSlot(item)?.inventorySlot

    private fun tryPlaceAnchor(base: BlockPos): Boolean {
        val slot = getSlot(Items.RESPAWN_ANCHOR) ?: return false
        if (!AutoAnchorInteractor.isLookingAtAnchor(base, Direction.UP, range, wallsRange)) {
            AutoAnchorInteractor.aimAt(base.center.add(0.0, 0.6, 0.0), rotations, this)
            return false
        }
        val hit = AutoAnchorInteractor.buildPlacementHit(base, Direction.UP) ?: return false
        return AutoAnchorInteractor.useOnBlock(hit, slot)
    }

    private fun tryDetonate(anchor: BlockPos): Boolean {
        val slot = findDetonateSlot() ?: return false
        return interactWithAnchor(anchor, slot)
    }

    /**
     * Anything that is not glowstone detonates a charged anchor — an empty hand included.
     * Prefer the slot already selected (zero swap traffic); the old requirement of a spare
     * respawn anchor made detonation silently impossible once the anchors ran out.
     */
    private fun findDetonateSlot(): Int? {
        val selected = player.inventory.selectedSlot
        if (!player.inventory.getItem(selected).`is`(Items.GLOWSTONE)) return selected

        for (slot in 0..8) {
            if (slot != selected && !player.inventory.getItem(slot).`is`(Items.GLOWSTONE)) {
                return slot
            }
        }
        return null
    }

    private fun tryCharge(anchor: BlockPos): Boolean {
        val slot = getSlot(Items.GLOWSTONE) ?: return false
        return interactWithAnchor(anchor, slot)
    }

    private fun interactWithAnchor(anchor: BlockPos, slot: Int): Boolean {
        val hit = AutoAnchorInteractor.raytraceToAnchor(anchor, range, wallsRange)
        if (hit == null) {
            AutoAnchorInteractor.aimAt(anchor.center, rotations, this)
            return false
        }

        return AutoAnchorInteractor.useOnBlock(hit, slot)
    }
}
