/*
 * This file is part of LiquidBounce (https://github.com/CCBlueX/LiquidBounce)
 *
 * Copyright (c) 2015 - 2026 CCBlueX
 *
 * LiquidBounce is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 */
package net.ccbluex.liquidbounce.features.module.modules.combat

import net.ccbluex.liquidbounce.features.misc.FriendManager
import net.ccbluex.liquidbounce.features.module.modules.misc.antibot.ModuleAntiBot
import net.ccbluex.liquidbounce.utils.block.getState
import net.ccbluex.liquidbounce.utils.client.player
import net.ccbluex.liquidbounce.utils.client.world
import net.ccbluex.liquidbounce.utils.entity.getDamageFromExplosion
import net.minecraft.core.BlockPos
import net.minecraft.world.entity.player.Player
import net.minecraft.world.level.ClipContext
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.level.block.RespawnAnchorBlock
import net.minecraft.world.phys.HitResult
import net.minecraft.world.phys.Vec3
import kotlin.math.ceil
import kotlin.math.sqrt

internal object AutoAnchorFinder {

    fun findTarget(range: Float): Player? {
        val maxRange = range + 2.0f
        return world.players().filter { isValidTarget(it, maxRange) }.minByOrNull { player.distanceTo(it) }
    }

    private fun isValidTarget(entity: Player, maxRange: Float): Boolean {
        if (entity === player || entity.isDeadOrDying || entity.health <= 0) return false
        if (FriendManager.isFriend(entity) || ModuleAntiBot.isBot(entity)) return false
        return player.distanceTo(entity) <= maxRange
    }

    fun findBestAnchor(
        target: Player,
        range: Float,
        minDamage: Float,
        maxSelfDamage: Float,
        antiFriend: Boolean,
        noSelfDamage: Boolean,
    ): BlockPos? {
        val playerPos = player.blockPosition()
        val radius = ceil(range).toInt()
        var bestPos: BlockPos? = null
        var bestScore = Float.NEGATIVE_INFINITY

        for (pos in scanPositions(playerPos, radius)) {
            val score = scoreAnchor(pos, target, range, minDamage, maxSelfDamage,
                antiFriend, noSelfDamage) ?: continue
            if (score > bestScore) {
                bestScore = score
                bestPos = pos
            }
        }

        return bestPos
    }

    private fun scanPositions(center: BlockPos, radius: Int): Sequence<BlockPos> = sequence {
        for (x in -radius..radius) {
            for (y in -3..3) {
                for (z in -radius..radius) {
                    yield(center.offset(x, y, z))
                }
            }
        }
    }

    @Suppress("ReturnCount")
    private fun scoreAnchor(
        pos: BlockPos,
        target: Player,
        range: Float,
        minDamage: Float,
        maxSelfDamage: Float,
        antiFriend: Boolean,
        noSelfDamage: Boolean,
    ): Float? {
        if (!isAnchor(pos)) return null

        val distToPlayer = sqrt(player.position().distanceToSqr(pos.center))
        if (distToPlayer > range) return null

        if (noSelfDamage && !hasLineOfSight(pos, player)) return null

        // Vanilla explodes at BlockPos.getCenter() AFTER removing the anchor, so the anchor
        // cell must be excluded from the exposure rays — without that, rays from any target
        // not directly above clip the anchor itself and the damage collapses toward zero.
        val explosionPos = pos.center
        val exclude = listOf(pos)
        if (antiFriend && wouldHurtFriend(explosionPos, exclude)) return null

        val targetDamage = calculateDamage(explosionPos, target, exclude)
        if (targetDamage < minDamage) return null

        if (noSelfDamage) {
            val selfDamage = calculateDamage(explosionPos, player, exclude)
            val health = player.health + player.absorptionAmount
            if (selfDamage >= health - 2.0f || selfDamage > maxSelfDamage) return null
            return targetDamage - selfDamage * 0.5f
        }

        return targetDamage
    }

    /**
     * Finds an obsidian/bedrock base where the player can place a new respawn anchor.
     * Returns the base position (the block to click on); the anchor will be placed on
     * [base.above()].
     */
    @Suppress("ReturnCount")
    fun findAnchorPlacement(
        target: Player,
        range: Float,
        minDamage: Float,
        maxSelfDamage: Float,
        antiFriend: Boolean,
        noSelfDamage: Boolean,
    ): BlockPos? {
        val targetPos = target.blockPosition()
        val radius = ceil(range).toInt()
        var bestBase: BlockPos? = null
        var bestScore = Float.NEGATIVE_INFINITY

        for (x in -radius..radius) {
            for (y in -3..3) {
                for (z in -radius..radius) {
                    val base = targetPos.offset(x, y, z)
                    val score = scoreAnchorPlacement(base, target, range, minDamage, maxSelfDamage,
                        antiFriend, noSelfDamage) ?: continue
                    if (score > bestScore) {
                        bestScore = score
                        bestBase = base
                    }
                }
            }
        }

        return bestBase
    }

    @Suppress("ReturnCount")
    private fun scoreAnchorPlacement(
        base: BlockPos,
        target: Player,
        range: Float,
        minDamage: Float,
        maxSelfDamage: Float,
        antiFriend: Boolean,
        noSelfDamage: Boolean,
    ): Float? {
        val state = base.getState() ?: return null
        val block = state.block
        if (block != Blocks.OBSIDIAN && block != Blocks.BEDROCK) return null

        val placePos = base.above()
        if (!world.getBlockState(placePos).isAir) return null

        val distToPlayer = sqrt(player.position().distanceToSqr(placePos.center))
        if (distToPlayer > range) return null

        if (noSelfDamage && !hasLineOfSight(placePos, player)) return null

        // Same vanilla model as [scoreAnchor]: center of the (future) anchor cell, which is
        // removed before the blast.
        val explosionPos = placePos.center
        val exclude = listOf(placePos)
        if (antiFriend && wouldHurtFriend(explosionPos, exclude)) return null

        val targetDamage = calculateDamage(explosionPos, target, exclude)
        if (targetDamage < minDamage) return null

        if (noSelfDamage) {
            val selfDamage = calculateDamage(explosionPos, player, exclude)
            val health = player.health + player.absorptionAmount
            if (selfDamage >= health - 2.0f || selfDamage > maxSelfDamage) return null
            return targetDamage - selfDamage * 0.5f
        }

        return targetDamage
    }

    private fun isAnchor(pos: BlockPos): Boolean {
        val state = pos.getState() ?: return false
        return state.block is RespawnAnchorBlock
    }

    private fun hasLineOfSight(pos: BlockPos, from: Player): Boolean {
        val result = from.level().clip(
            ClipContext(
                from.eyePosition,
                pos.center.add(0.0, 0.5, 0.0),
                ClipContext.Block.COLLIDER,
                ClipContext.Fluid.NONE,
                from
            )
        )
        return result.type == HitResult.Type.MISS
    }

    private fun calculateDamage(explosionPos: Vec3, target: Player, exclude: Collection<BlockPos>? = null): Float =
        target.getDamageFromExplosion(explosionPos, power = 5f, exclude = exclude)

    private fun wouldHurtFriend(explosionPos: Vec3, exclude: Collection<BlockPos>? = null): Boolean {
        for (p in world.players()) {
            if (p === player || !FriendManager.isFriend(p)) continue
            if (calculateDamage(explosionPos, p, exclude) > 4.0f) return true
        }
        return false
    }
}
