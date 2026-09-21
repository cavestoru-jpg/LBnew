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
package net.ccbluex.liquidbounce.features.module.modules.render.hud3

import net.ccbluex.liquidbounce.event.EventListener
import net.ccbluex.liquidbounce.event.events.OverlayRenderEvent
import net.ccbluex.liquidbounce.features.module.modules.render.hudtest.HudTestItemIcons
import net.ccbluex.liquidbounce.utils.client.mc
import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.world.entity.EquipmentSlot
import net.minecraft.world.item.ItemStack
import kotlin.math.roundToInt

/**
 * The armour pill — `<3:485>`, an 89x26 fill box at (318, 225) of the design frame.
 *
 * Four 16 px item cells with a gap of 5 (`<3:425>`), and under each one a 2 px durability bar
 * flush with the pill's bottom edge (`<3:434>` .. `<3:437>`, at y = 24 of a 26 px card).
 *
 * The bars are the design's own progress construction: a linear gradient whose two stops sit at
 * the **same** position, i.e. a hard step from the solid hue to the same hue at 15 %. So
 * [Hud3Shapes.progressBar] reproduces it exactly, with no gradient involved.
 *
 * The hue is read as durability rather than decoration — the file's three filled samples are
 * green at 65 %, amber at 45 % and red at 25 %, which is consistent with nothing else. That is an
 * INFERENCE about intent, not something the file states; the thresholds are named below.
 *
 * The bar sits in the card's rounded bottom corners, which the design handles with `clipsContent`.
 * The outermost bars are therefore inset to the card's own boundary ([bottomEdgeInset]); without
 * it the first bar pokes a couple of pixels out of the corner, which reads as a rendering fault
 * rather than as the design.
 */
internal class Hud3Armor(parent: EventListener) :
    Hud3Panel(parent, "Armor", Hud3Anchor.TOP_LEFT, 318f, 225f) {

    private val showDurability by boolean("Durability", true)
    private val hideWhenEmpty by boolean("HideWhenEmpty", true)

    override fun render(event: OverlayRenderEvent, dt: Float) {
        val ctx = event.context
        val density = frameDensity
        val player = mc.player

        val stacks = if (player == null) {
            emptyList()
        } else {
            SLOT_ORDER.map { player.getItemBySlot(it) }
        }
        val present = stacks.isNotEmpty() && (!hideWhenEmpty || stacks.any { !it.isEmpty })
        if (!present) {
            fade(false, dt)
            return
        }
        val alpha = fade(true, dt)
        if (alpha <= 0.004f) {
            return
        }

        val cells = stacks.size
        val width = Hud3Theme.PAD * 2f + cells * Hud3Theme.ITEM_16 + (cells - 1) * Hud3Theme.GAP
        val frame = frame(width, Hud3Theme.ROW_26, alpha)

        ctx.pushFrame(frame)
        ctx.hud3Pill(0f, 0f, width, Hud3Theme.ROW_26, alpha, density, ModuleHud3.glass(ctx))

        if (showDurability) {
            drawBars(ctx, stacks, width, density, alpha)
        }
        ctx.popFrame()

        // Item sprites are drawn outside the pose, in gui space, like every other textured quad
        // whose texels have to stay square.
        val deviceSize = (Hud3Theme.ITEM_16 * frame.density * frame.grow).roundToInt().coerceAtLeast(8)
        val cellY = (Hud3Theme.ROW_26 - Hud3Theme.ITEM_16) * 0.5f
        for ((index, stack) in stacks.withIndex()) {
            if (stack.isEmpty) {
                continue
            }
            HudTestItemIcons.draw(
                ctx, stack,
                frame.guiX(Hud3Theme.PAD + index * (Hud3Theme.ITEM_16 + Hud3Theme.GAP)),
                frame.guiY(cellY),
                deviceSize,
            )
        }
    }

    /**
     * The durability bars, one per occupied cell, along the card's bottom edge. The outermost ones
     * are clipped to the card's rounded corners; see [bottomEdgeInset].
     */
    @Suppress("LongParameterList")
    private fun drawBars(
        ctx: GuiGraphicsExtractor,
        stacks: List<ItemStack>,
        width: Float,
        density: Float,
        alpha: Float,
    ) {
        val barY = Hud3Theme.ROW_26 - Hud3Theme.BAR_HEIGHT
        val inset = bottomEdgeInset(Hud3Theme.RADIUS, Hud3Theme.BAR_HEIGHT)
        ctx.hud3Shapes(0f, barY, width, Hud3Theme.ROW_26, density) {
            for ((index, stack) in stacks.withIndex()) {
                if (stack.isEmpty) {
                    continue
                }
                val rawX = Hud3Theme.PAD + index * (Hud3Theme.ITEM_16 + Hud3Theme.GAP)
                val left = maxOf(rawX, inset)
                val right = minOf(rawX + Hud3Theme.ITEM_16, width - inset)
                if (right > left) {
                    progressBar(
                        left, barY, right - left, Hud3Theme.BAR_HEIGHT,
                        Hud3Theme.BAR_HEIGHT * 0.5f, durabilityOf(stack), colorOf(stack, alpha),
                    )
                }
            }
        }
    }

    /** Remaining durability as a `0..1` share; an item that cannot be damaged reads as full. */
    private fun durabilityOf(stack: ItemStack): Float {
        if (!stack.isDamageableItem || stack.maxDamage <= 0) {
            return 1f
        }
        return ((stack.maxDamage - stack.damageValue).toFloat() / stack.maxDamage).coerceIn(0f, 1f)
    }

    /**
     * Bar hue by remaining durability.
     *
     * An **undamaged** item gets the flat neutral bar the design's fourth cell carries (`<3:437>`:
     * `#F7F3F3` at 45 %, full width), and only a damaged one is coloured. That reading is what
     * reconciles all four of the file's samples at once — 100 % neutral, 65 % green, 45 % amber,
     * 25 % red — where "neutral means no durability at all" would leave the helmet unexplained,
     * since armour is always damageable.
     */
    private fun colorOf(stack: ItemStack, alpha: Float): Int {
        if (!stack.isDamageableItem || stack.maxDamage <= 0 || stack.damageValue <= 0) {
            return scaled(Hud3Theme.TEXT_DIM, alpha)
        }
        val fraction = durabilityOf(stack)
        val hue = when {
            fraction >= HEALTHY -> Hud3Theme.OK
            fraction >= WORN -> Hud3Theme.WARN
            else -> Hud3Theme.FAIL
        }
        return scaled(hue, alpha)
    }

    private companion object {
        /**
         * Boots first, helmet last — read off the design's own render, where the four cells are
         * boots, leggings, chestplate, helmet from left to right. Not the vanilla HUD's order.
         */
        val SLOT_ORDER = listOf(
            EquipmentSlot.FEET,
            EquipmentSlot.LEGS,
            EquipmentSlot.CHEST,
            EquipmentSlot.HEAD,
        )

        /** Above this share of durability the bar is green; the file's green sample is 0.65. */
        const val HEALTHY = 0.5f

        /** Above this it is amber; the file's amber sample is 0.45 and its red one 0.25. */
        const val WORN = 0.3f
    }
}
