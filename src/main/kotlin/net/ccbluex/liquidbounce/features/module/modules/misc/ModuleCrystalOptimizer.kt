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
package net.ccbluex.liquidbounce.features.module.modules.misc

import net.ccbluex.liquidbounce.event.events.GameTickEvent
import net.ccbluex.liquidbounce.event.events.WorldRenderEvent
import net.ccbluex.liquidbounce.event.handler
import net.ccbluex.liquidbounce.features.module.ClientModule
import net.ccbluex.liquidbounce.features.module.ModuleCategories
import net.ccbluex.liquidbounce.render.drawBox
import net.ccbluex.liquidbounce.render.engine.type.Color4b
import net.ccbluex.liquidbounce.render.renderEnvironmentForWorld
import net.ccbluex.liquidbounce.render.withPositionRelativeToCamera
import net.ccbluex.liquidbounce.utils.block.SwingMode
import net.ccbluex.liquidbounce.utils.combat.attackEntity
import net.minecraft.core.BlockPos
import net.minecraft.core.Direction
import net.minecraft.world.InteractionHand
import net.minecraft.world.entity.boss.enderdragon.EndCrystal
import net.minecraft.world.item.Items
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.phys.AABB
import net.minecraft.world.phys.BlockHitResult
import net.minecraft.world.phys.HitResult
import net.minecraft.world.phys.Vec3

/**
 * CrystalOptimizer module
 *
 * Spams end crystals and detonates them while the use key is held down.
 *
 * Ported from the wyvern client (CrystalOptimizer).
 */
object ModuleCrystalOptimizer : ClientModule("CrystalOptimizer", ModuleCategories.MISC) {

    private val breakDelay by int("BreakDelay", 0, 0..10)
    private val placeDelay by int("PlaceDelay", 0, 0..10)
    private val maxBreakPerTick by int("MaxBreakPerTick", 2, 1..5)
    private val wallBypass by boolean("WallBypass", true)
    private val obsidianEsp by boolean("ObsidianESP", true)
    private val espRange by int("ESPRange", 10, 5..30)

    private var breakTimer = 0
    private var placeTimer = 0

    override fun onEnabled() {
        breakTimer = 0
        placeTimer = 0
        super.onEnabled()
    }

    @Suppress("unused")
    private val tickHandler = handler<GameTickEvent> {
        if (!mc.options.keyUse.isDown) {
            return@handler
        }

        val isMainHand = player.mainHandItem.item == Items.END_CRYSTAL
        val isOffHand = player.offhandItem.item == Items.END_CRYSTAL
        if (!isMainHand && !isOffHand) {
            return@handler
        }

        var hitResult: BlockHitResult? = null

        if (wallBypass) {
            hitResult = customRayTrace(5.0)
        }

        if (hitResult == null) {
            val standardHit = mc.hitResult
            if (standardHit is BlockHitResult && standardHit.type == HitResult.Type.BLOCK) {
                hitResult = standardHit
            }
        }

        if (hitResult == null) {
            return@handler
        }

        val blockPos = hitResult.blockPos
        val block = world.getBlockState(blockPos).block
        if (block != Blocks.OBSIDIAN && block != Blocks.BEDROCK) {
            return@handler
        }

        val maxBreaks = maxBreakPerTick

        val crystalPos = blockPos.above()
        val crystalBox = AABB(crystalPos).inflate(0.5)

        if (breakTimer >= breakDelay) {
            val crystals = world.getEntitiesOfClass(EndCrystal::class.java, crystalBox) { it.isAlive }
            crystals.sortBy { it.distanceToSqr(player) }

            val breakHand = if (isOffHand) InteractionHand.OFF_HAND else InteractionHand.MAIN_HAND
            var broken = 0

            for (crystal in crystals) {
                attackEntity(crystal, SwingMode.HIDE_BOTH)
                player.swing(breakHand)
                broken++
                if (broken >= maxBreaks) {
                    break
                }
            }

            if (broken > 0) {
                breakTimer = 0
            }
        } else {
            breakTimer++
        }

        if (placeTimer >= placeDelay) {
            if (world.isEmptyBlock(crystalPos) &&
                world.isEmptyBlock(crystalPos.above()) &&
                world.getEntitiesOfClass(EndCrystal::class.java, crystalBox) { it.isAlive }.isEmpty()
            ) {
                val hand = if (isOffHand) InteractionHand.OFF_HAND else InteractionHand.MAIN_HAND
                interaction.useItemOn(player, hand, hitResult)
                player.swing(hand)
                placeTimer = 0
            }
        } else {
            placeTimer++
        }
    }

    @Suppress("unused")
    private val renderHandler = handler<WorldRenderEvent> { event ->
        if (!obsidianEsp) {
            return@handler
        }

        val range = espRange
        val playerPos = player.blockPosition()
        val boxColor = Color4b(0, 160, 255, 80)

        renderEnvironmentForWorld(event.matrixStack) {
            for (x in -range..range) {
                for (y in -range..range) {
                    for (z in -range..range) {
                        val pos = playerPos.offset(x, y, z)
                        val block = world.getBlockState(pos).block
                        if (block == Blocks.OBSIDIAN || block == Blocks.BEDROCK) {
                            withPositionRelativeToCamera(Vec3.atLowerCornerOf(pos)) {
                                drawBox(AABB(0.0, 0.0, 0.0, 1.0, 1.0, 1.0), boxColor, null)
                            }
                        }
                    }
                }
            }
        }
    }

    private fun customRayTrace(range: Double): BlockHitResult? {
        val start = player.eyePosition
        val dir = player.lookAngle

        var d = 0.0
        while (d < range) {
            val posVec = start.add(dir.scale(d))
            val pos = BlockPos.containing(posVec)
            val block = world.getBlockState(pos).block

            if (block == Blocks.OBSIDIAN || block == Blocks.BEDROCK) {
                return BlockHitResult(posVec, Direction.UP, pos, false)
            }
            d += 0.08
        }

        return null
    }

}
