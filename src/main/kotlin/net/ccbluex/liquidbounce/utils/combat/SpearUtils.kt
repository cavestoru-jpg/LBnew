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
package net.ccbluex.liquidbounce.utils.combat

import net.ccbluex.liquidbounce.utils.aiming.utils.RotationUtil
import net.ccbluex.liquidbounce.utils.client.player
import net.ccbluex.liquidbounce.utils.client.world
import net.ccbluex.liquidbounce.utils.item.getEnchantment
import net.minecraft.core.Holder
import net.minecraft.util.Mth
import net.minecraft.world.entity.Entity
import net.minecraft.world.entity.EquipmentSlot
import net.minecraft.world.entity.LivingEntity
import net.minecraft.world.entity.ai.attributes.Attribute
import net.minecraft.world.entity.ai.attributes.AttributeModifier
import net.minecraft.world.entity.ai.attributes.Attributes
import net.minecraft.world.entity.player.Player
import net.minecraft.world.item.Item
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.Items
import net.minecraft.world.item.enchantment.Enchantments
import net.minecraft.world.level.ClipContext
import net.minecraft.world.phys.AABB
import net.minecraft.world.phys.HitResult
import net.minecraft.world.phys.Vec3

/**
 * Spear utilities for cooldown prediction and spear-related targeting.
 *
 * Ported from Echo client.
 */
@Suppress("TooManyFunctions")
object SpearUtils {

    /**
     * Tracks the player's tickCount at the time of the last hand swing.
     * On the server, ServerPlayer.swing() calls resetAttackStrengthTicker() which
     * resets both attackStrengthTicker and itemSwapTicker to 0. The client does NOT
     * reset these tickers on swing (only on attack/item change), causing a desync
     * when the player uses an item or places a block. We track swings ourselves to
     * mirror the server's behavior.
     */
    private var lastSwingPlayerTick = Int.MIN_VALUE

    @JvmStatic
    fun onPlayerSwing(player: Player?) {
        if (player != null) {
            lastSwingPlayerTick = player.tickCount
        }
    }

    private fun getSwingTicker(player: Player?): Int =
        if (player == null) Int.MAX_VALUE else player.tickCount - lastSwingPlayerTick

    @JvmStatic
    fun isSpearFullyCooled(player: Player, spearStack: ItemStack, partialTicks: Float): Boolean =
        getProjectedSpearAttackStrengthScale(player, spearStack, partialTicks) >= 1.0f

    @JvmStatic
    fun isSpearSwapFullyCooled(player: Player, spearStack: ItemStack, partialTicks: Float): Boolean {
        val effectiveTicker = minOf(getItemSwapTicker(player), getSwingTicker(player))
        return getProjectedSpearScale(player, spearStack, partialTicks, effectiveTicker) >= 1.0f
    }

    fun getProjectedSpearAttackStrengthScale(player: Player, spearStack: ItemStack, partialTicks: Float): Float =
        getProjectedSpearScale(player, spearStack, partialTicks, getAttackStrengthTicker(player))

    fun getProjectedSpearSwapStrengthScale(player: Player, spearStack: ItemStack, partialTicks: Float): Float {
        val effectiveTicker = minOf(getItemSwapTicker(player), getSwingTicker(player))
        return getProjectedSpearScale(player, spearStack, partialTicks, effectiveTicker)
    }

    fun getRemainingSpearAttackCooldownSeconds(player: Player, spearStack: ItemStack, partialTicks: Float): Double =
        getRemainingCooldownSeconds(player, spearStack, partialTicks, getAttackStrengthTicker(player))

    fun getRemainingSpearSwapCooldownSeconds(player: Player, spearStack: ItemStack, partialTicks: Float): Double {
        val effectiveTicker = minOf(getItemSwapTicker(player), getSwingTicker(player))
        return getRemainingCooldownSeconds(player, spearStack, partialTicks, effectiveTicker)
    }

    private fun getAttackStrengthTicker(player: Player): Int =
        (player as LivingEntity).attackStrengthTicker

    private fun getItemSwapTicker(player: Player): Int =
        (player as LivingEntity).itemSwapTicker

    private fun getProjectedSpearScale(player: Player, spearStack: ItemStack, partialTicks: Float, ticker: Int): Float {
        val projectedDelay = getProjectedSpearAttackDelay(player, spearStack)
        if (projectedDelay <= 0.0f) return 0.0f
        return Mth.clamp((ticker + partialTicks) / projectedDelay, 0.0f, 1.0f)
    }

    @Suppress("MaxLineLength")
    private fun getRemainingCooldownSeconds(
        player: Player,
        spearStack: ItemStack,
        partialTicks: Float,
        ticker: Int
    ): Double {
        val projectedDelay = getProjectedSpearAttackDelay(player, spearStack)
        if (projectedDelay <= 0.0f) return 0.0
        return maxOf(0.0, (projectedDelay - (ticker + partialTicks)) / 20.0)
    }

    private fun getProjectedSpearAttackDelay(player: Player, spearStack: ItemStack): Float {
        if (player.isRemoved || spearStack.isEmpty) return 0.0f

        val attackSpeedInstance = player.getAttribute(Attributes.ATTACK_SPEED)
        val base = if (attackSpeedInstance == null) {
            player.getCurrentItemAttackStrengthDelay().toDouble()
        } else {
            attackSpeedInstance.baseValue
        }

        var add = 0.0
        var addMultBase = 0.0
        var addMultTotal = 1.0

        if (attackSpeedInstance != null) {
            for (modifier in attackSpeedInstance.modifiers) {
                if (modifier.id() == Item.BASE_ATTACK_SPEED_ID) continue
                val (a, b, c) = applyModifier(modifier, add, addMultBase, addMultTotal)
                add = a
                addMultBase = b
                addMultTotal = c
            }
        }

        spearStack.forEachModifier(EquipmentSlot.MAINHAND) { holder: Holder<Attribute>, modifier: AttributeModifier ->
            if (holder.`is`(Attributes.ATTACK_SPEED)) {
                val (a, b, c) = applyModifier(modifier, add, addMultBase, addMultTotal)
                add = a
                addMultBase = b
                addMultTotal = c
            }
        }

        val withAdds = base + add
        val withBaseMultiplier = withAdds + (withAdds * addMultBase)
        var projectedSpeed = withBaseMultiplier * addMultTotal
        projectedSpeed = Attributes.ATTACK_SPEED.value().sanitizeValue(projectedSpeed)

        return if (projectedSpeed <= 0.0) 0.0f else (20.0 / projectedSpeed).toFloat()
    }

    private fun applyModifier(
        modifier: AttributeModifier,
        add: Double,
        addMultBase: Double,
        addMultTotal: Double
    ): Triple<Double, Double, Double> = when (modifier.operation()) {
        AttributeModifier.Operation.ADD_VALUE -> Triple(add + modifier.amount(), addMultBase, addMultTotal)
        AttributeModifier.Operation.ADD_MULTIPLIED_BASE -> Triple(add, addMultBase + modifier.amount(), addMultTotal)
        AttributeModifier.Operation.ADD_MULTIPLIED_TOTAL -> {
            val total = addMultTotal * (1.0 + modifier.amount())
            Triple(add, addMultBase, total)
        }
    }

    /**
     * Finds the best living target under the crosshair for a given attack range.
     *
     * @param range  Max range to look for entities (blocks).
     * @param partialTick interpolation fraction.
     * @return The best living target, or null if none was found.
     */
    @Suppress("MaxLineLength", "UnusedParameter")
    @JvmOverloads
    fun getSpearCrosshairTarget(
        range: Double = player.entityInteractionRange() + 2.0,
        partialTick: Float = 0f
    ): LivingEntity? {
        val player = player ?: return null
        val world = world ?: return null

        val eye = player.eyePosition
        val view = player.lookAngle
        val end = eye.add(view.scale(range))

        val box = AABB(player.eyePosition, player.eyePosition).inflate(range)
        val candidates = world.getEntities(player, box) { it is LivingEntity && it.shouldBeAttacked() }

        val hitResult = world.clip(
            ClipContext(eye, end, ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, player)
        )

        var best: LivingEntity? = null
        var bestScore = Double.MAX_VALUE

        for (entity in candidates.filterIsInstance<LivingEntity>()) {
            val entityBox = entity.boundingBox
            val hit = entityBox.clip(eye, end).orElse(null) ?: continue
            val dist = eye.distanceToSqr(hit)
            if (dist > range * range) continue
            if (hitResult.type != HitResult.Type.MISS && eye.distanceToSqr(hitResult.location) < dist) continue

            val score = dist + RotationUtil.crosshairAngleToEntity(entity) * 0.1
            if (score < bestScore) {
                bestScore = score
                best = entity
            }
        }

        return best
    }

    @JvmStatic
    fun findSpearSlotWithoutLunge(): Int {
        val player = player ?: return -1
        val inventory = player.inventory

        for (i in 0 until net.minecraft.world.entity.player.Inventory.getSelectionSize()) {
            val stack = inventory.getItem(i)
            if (stack.isSpear() && stack.getEnchantment(Enchantments.LUNGE) == 0) {
                return i
            }
        }

        return -1
    }

    @JvmStatic
    fun findSpearSlotWithLunge(): Int {
        val player = player ?: return -1
        val inventory = player.inventory

        for (i in 0 until net.minecraft.world.entity.player.Inventory.getSelectionSize()) {
            val stack = inventory.getItem(i)
            if (stack.isSpear() && stack.getEnchantment(Enchantments.LUNGE) > 0) {
                return i
            }
        }

        return -1
    }

    @JvmStatic
    fun Player.isHoldingSpear(): Boolean = !mainHandItem.isEmpty && mainHandItem.isSpear()

    private fun ItemStack.isSpear(): Boolean = !isEmpty && (item == Items.TRIDENT || item == Items.MACE)
}

private fun Player.entityInteractionRange(): Double = attributeValue(Attributes.ENTITY_INTERACTION_RANGE).toDouble()

private fun Entity.attributeValue(attribute: Holder<Attribute>): Double =
    ((this as? LivingEntity)?.getAttribute(attribute))?.value ?: attribute.value().defaultValue
