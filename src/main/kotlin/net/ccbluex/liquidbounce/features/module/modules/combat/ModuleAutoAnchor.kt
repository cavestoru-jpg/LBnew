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

import net.ccbluex.liquidbounce.config.types.ValueType
import net.ccbluex.liquidbounce.config.types.group.ToggleableValueGroup
import net.ccbluex.liquidbounce.config.types.group.ValueGroup
import net.ccbluex.liquidbounce.event.events.GameTickEvent
import net.ccbluex.liquidbounce.event.events.WorldRenderEvent
import net.ccbluex.liquidbounce.event.handler
import net.ccbluex.liquidbounce.features.misc.FriendManager
import net.ccbluex.liquidbounce.features.module.ClientModule
import net.ccbluex.liquidbounce.features.module.ModuleCategories
import net.ccbluex.liquidbounce.features.module.modules.misc.antibot.ModuleAntiBot
import net.ccbluex.liquidbounce.render.drawBox
import net.ccbluex.liquidbounce.render.engine.type.Color4b
import net.ccbluex.liquidbounce.render.renderEnvironmentForWorld
import net.ccbluex.liquidbounce.render.withPositionRelativeToCamera
import net.ccbluex.liquidbounce.utils.aiming.RotationManager
import net.ccbluex.liquidbounce.utils.aiming.RotationsValueGroup
import net.ccbluex.liquidbounce.utils.aiming.data.Rotation
import net.ccbluex.liquidbounce.features.module.modules.combat.crystalaura.SwitchMode
import net.ccbluex.liquidbounce.utils.block.SwingMode
import net.ccbluex.liquidbounce.utils.block.getState
import net.ccbluex.liquidbounce.utils.block.isCharged
import net.ccbluex.liquidbounce.utils.client.Chronometer
import net.ccbluex.liquidbounce.utils.client.player
import net.ccbluex.liquidbounce.utils.combat.TargetSelector
import net.ccbluex.liquidbounce.utils.entity.getDamageFromExplosion
import net.ccbluex.liquidbounce.utils.inventory.InventoryManager
import net.ccbluex.liquidbounce.utils.inventory.Slots
import net.ccbluex.liquidbounce.utils.inventory.findClosestSlot
import net.ccbluex.liquidbounce.utils.kotlin.Priority
import net.ccbluex.liquidbounce.utils.network.clickBlockWithSlot
import net.ccbluex.liquidbounce.utils.raytracing.raytraceBlock
import net.minecraft.core.BlockPos
import net.minecraft.core.Direction
import net.minecraft.world.InteractionHand
import net.minecraft.world.item.Items
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.level.block.RespawnAnchorBlock
import net.minecraft.world.phys.AABB
import net.minecraft.world.phys.BlockHitResult
import net.minecraft.world.phys.HitResult
import net.minecraft.world.phys.Vec3
import kotlin.math.ceil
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
@Suppress("MagicNumber")
object ModuleAutoAnchor : ClientModule("AutoAnchor", ModuleCategories.COMBAT) {

    private val autoCharge by boolean("AutoCharge", true)
    private val autoDetonate by boolean("AutoDetonate", true)
    private val antiFriend by boolean("AntiFriend", true)
    private val noSelfDamage by boolean("NoSelfDamage", true)
    private val onlyAirborne by boolean("OnlyAirborne", true)
    private val highlight by boolean("Highlight", true)
    private val range by float("Range", 4.5f, 1.0f..6.0f)
    private val wallsRange by float("WallsRange", 3.0f, 0.0f..6.0f)
    private val chargeDelay by int("ChargeDelay", 250, 0..1000, "ms")
    private val detonateDelay by int("DetonateDelay", 150, 0..1000, "ms")
    private val maxActionsPerSecond by int("MaxActionsPerSecond", 6, 1..20)
    private val minDamage by float("MinDamage", 6.0f, 0.0f..36.0f)
    private val maxSelfDamage by float("MaxSelfDamage", 8.0f, 0.0f..36.0f)

    private val rotations = tree(RotationsValueGroup(this))

    private var currentTarget: net.minecraft.world.entity.player.Player? = null
    private var targetAnchor: BlockPos? = null
    private var renderAnchor: BlockPos? = null
    private var renderCharge: BlockPos? = null

    private val chargeChronometer = Chronometer()
    private val detonateChronometer = Chronometer()
    private var actionsThisSecond = 0
    private var lastActionSecond = 0L

    override fun onEnabled() {
        chargeChronometer.reset()
        detonateChronometer.reset()
        actionsThisSecond = 0
        lastActionSecond = 0L
        super.onEnabled()
    }

    override fun onDisabled() {
        currentTarget = null
        targetAnchor = null
        renderAnchor = null
        renderCharge = null
        actionsThisSecond = 0
    }

    @Suppress("LongMethod", "CognitiveComplexMethod", "NestedBlockDepth")
    private val tickHandler = handler<GameTickEvent> {
        val target = findTarget() ?: run {
            currentTarget = null
            targetAnchor = null
            renderAnchor = null
            renderCharge = null
            return@handler
        }
        currentTarget = target

        val now = System.currentTimeMillis()
        val second = now / 1000L
        if (second != lastActionSecond) {
            actionsThisSecond = 0
            lastActionSecond = second
        }

        if (actionsThisSecond >= maxActionsPerSecond) {
            return@handler
        }

        val anchor = findBestAnchor(target) ?: run {
            targetAnchor = null
            renderAnchor = null
            renderCharge = null
            return@handler
        }
        targetAnchor = anchor
        renderAnchor = anchor

        val state = anchor.getState() ?: return@handler
        val block = state.block
        if (block !is RespawnAnchorBlock) return@handler
        val charged = block.isCharged(state)

        if (autoDetonate && charged && detonateChronometer.hasAtLeastElapsed(detonateDelay.toLong())) {
            if (onlyAirborne && target.onGround()) return@handler

            if (tryDetonate(anchor, target)) {
                detonateChronometer.reset()
                chargeChronometer.reset()
                actionsThisSecond++
                return@handler
            }
        }

        if (autoCharge && !charged && chargeChronometer.hasAtLeastElapsed(chargeDelay.toLong())) {
            if (tryCharge(anchor)) {
                chargeChronometer.reset()
                actionsThisSecond++
                renderCharge = anchor
            }
        }
    }

    @Suppress("unused")
    private val renderHandler = handler<WorldRenderEvent> { event ->
        if (!highlight) {
            return@handler
        }

        renderEnvironmentForWorld(event.matrixStack) {
            renderAnchor?.let { pos ->
                val color = if (pos.getState()?.block is RespawnAnchorBlock &&
                    (pos.getState()?.block as? RespawnAnchorBlock)?.isCharged(pos.getState()!!) == true
                ) {
                    Color4b(0, 255, 0, 96)
                } else {
                    Color4b(255, 165, 0, 96)
                }
                withPositionRelativeToCamera(Vec3.atLowerCornerOf(pos)) {
                    drawBox(AABB(0.0, 0.0, 0.0, 1.0, 1.0, 1.0), color, null)
                }
            }
        }
    }

    private fun findTarget(): net.minecraft.world.entity.player.Player? {
        var closest: net.minecraft.world.entity.player.Player? = null
        var closestDist = Double.MAX_VALUE

        for (p in world.players()) {
            if (p === player) continue
            if (p.isDeadOrDying || p.health <= 0) continue
            if (FriendManager.isFriend(p)) continue
            if (ModuleAntiBot.isBot(p)) continue

            val dist = player.distanceTo(p)
            if (dist > range + 2) continue

            if (dist < closestDist) {
                closestDist = dist.toDouble()
                closest = p
            }
        }

        return closest
    }

    private fun findBestAnchor(target: net.minecraft.world.entity.player.Player): BlockPos? {
        val playerPos = player.blockPosition()
        var bestPos: BlockPos? = null
        var bestScore = Float.NEGATIVE_INFINITY

        val r = ceil(range).toInt()

        for (x in -r..r) {
            for (y in -3..3) {
                for (z in -r..r) {
                    val pos = playerPos.offset(x, y, z)

                    if (!isAnchorBase(pos)) continue

                    val distToPlayer = sqrt(player.position().distanceToSqr(pos.center))
                    if (distToPlayer > range) continue

                    if (noSelfDamage && !hasLineOfSightToAnchor(pos, player)) continue

                    val explosionPos = pos.center.add(0.0, 0.5, 0.0)
                    if (antiFriend && wouldHurtFriend(explosionPos)) continue

                    val targetDamage = calculateDamage(explosionPos, target)
                    if (targetDamage < minDamage) continue

                    if (noSelfDamage) {
                        val selfDamage = calculateDamage(explosionPos, player)
                        val health = player.health + player.absorptionAmount
                        if (selfDamage >= health - 2.0f) continue
                        if (selfDamage > maxSelfDamage) continue

                        val score = targetDamage - selfDamage * 0.5f
                        if (score > bestScore) {
                            bestScore = score
                            bestPos = pos
                        }
                    } else {
                        if (targetDamage > bestScore) {
                            bestScore = targetDamage
                            bestPos = pos
                        }
                    }
                }
            }
        }

        return bestPos
    }

    private fun isAnchorBase(pos: BlockPos): Boolean {
        val state = pos.getState() ?: return false
        val block = state.block

        if (block is RespawnAnchorBlock) return true

        return block == Blocks.OBSIDIAN || block == Blocks.BEDROCK
    }

    private fun hasLineOfSightToAnchor(pos: BlockPos, from: net.minecraft.world.entity.player.Player): Boolean {
        return from.level().clip(
            net.minecraft.world.level.ClipContext(
                from.eyePosition,
                pos.center.add(0.0, 0.5, 0.0),
                net.minecraft.world.level.ClipContext.Block.COLLIDER,
                net.minecraft.world.level.ClipContext.Fluid.NONE,
                from
            )
        ).type == HitResult.Type.MISS
    }

    private fun calculateDamage(explosionPos: Vec3, target: net.minecraft.world.entity.player.Player): Float =
        target.getDamageFromExplosion(explosionPos, power = 5f)

    private fun wouldHurtFriend(explosionPos: Vec3): Boolean {
        for (p in world.players()) {
            if (p === player) continue
            if (!FriendManager.isFriend(p)) continue

            val friendDamage = calculateDamage(explosionPos, p)
            if (friendDamage > 4.0f) return true
        }
        return false
    }

    private fun getAnchorSlot(): Int? =
        Slots.OffhandWithHotbar.findClosestSlot(Items.RESPAWN_ANCHOR)?.inventorySlot

    private fun getGlowstoneSlot(): Int? =
        Slots.OffhandWithHotbar.findClosestSlot(Items.GLOWSTONE)?.inventorySlot

    private fun tryDetonate(anchor: BlockPos, target: net.minecraft.world.entity.player.Player): Boolean {
        val slot = getAnchorSlot() ?: return false

        if (!isLookingAtAnchor(anchor, Direction.UP)) {
            aimAt(anchor.center.add(0.0, 0.5, 0.0))
            return false
        }

        val hit = buildBlockHit(anchor, Direction.UP) ?: return false
        player.clickBlockWithSlot(hit, slot, SwingMode.HIDE_BOTH, SwitchMode.SILENT)
        return true
    }

    private fun tryCharge(anchor: BlockPos): Boolean {
        val slot = getGlowstoneSlot() ?: return false

        if (!isLookingAtAnchor(anchor, Direction.UP)) {
            aimAt(anchor.center.add(0.0, 0.5, 0.0))
            return false
        }

        val hit = buildBlockHit(anchor, Direction.UP) ?: return false
        player.clickBlockWithSlot(hit, slot, SwingMode.HIDE_BOTH, SwitchMode.SILENT)
        return true
    }

    private fun isLookingAtAnchor(anchor: BlockPos, side: Direction): Boolean {
        val serverRotation = RotationManager.serverRotation ?: return false
        val hit = raytraceBlock(
            range.toDouble().coerceAtLeast(wallsRange.toDouble()),
            serverRotation,
            anchor,
            anchor.getState() ?: return false
        ) ?: return false

        return hit.type == HitResult.Type.BLOCK && hit.blockPos == anchor && hit.direction == side
    }

    private fun buildBlockHit(anchor: BlockPos, side: Direction): BlockHitResult? {
        val targetPoint = anchor.center.add(0.0, 0.5, 0.0)
        return BlockHitResult(targetPoint, side, anchor, false)
    }

    private fun aimAt(vec: Vec3) {
        RotationManager.setRotationTarget(
            Rotation.lookingAt(point = vec, from = player.eyePosition),
            valueGroup = rotations,
            priority = Priority.IMPORTANT_FOR_PLAYER_LIFE,
            provider = this
        )
    }
}
