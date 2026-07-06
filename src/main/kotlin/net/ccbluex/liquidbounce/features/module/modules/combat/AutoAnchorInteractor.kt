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

import net.ccbluex.liquidbounce.features.module.ClientModule
import net.ccbluex.liquidbounce.utils.aiming.RotationManager
import net.ccbluex.liquidbounce.utils.aiming.RotationsValueGroup
import net.ccbluex.liquidbounce.utils.aiming.data.Rotation
import net.ccbluex.liquidbounce.utils.block.SwingMode
import net.ccbluex.liquidbounce.utils.block.getState
import net.ccbluex.liquidbounce.utils.client.interaction
import net.ccbluex.liquidbounce.utils.client.player
import net.ccbluex.liquidbounce.utils.client.world
import net.ccbluex.liquidbounce.utils.entity.shouldSwingHand
import net.ccbluex.liquidbounce.utils.kotlin.Priority
import net.ccbluex.liquidbounce.utils.network.sendHeldItemChange
import net.ccbluex.liquidbounce.utils.raytracing.raytraceBlock
import net.minecraft.core.BlockPos
import net.minecraft.core.Direction
import net.minecraft.network.protocol.game.ServerboundUseItemOnPacket
import net.minecraft.world.InteractionHand
import net.minecraft.world.entity.player.Inventory
import net.minecraft.world.item.context.UseOnContext
import net.minecraft.world.phys.BlockHitResult
import net.minecraft.world.phys.HitResult
import net.minecraft.world.phys.Vec3

internal object AutoAnchorInteractor {

    private var lastUsedSlot = -1

    fun raytraceToAnchor(anchor: BlockPos, range: Float, wallsRange: Float): BlockHitResult? {
        val serverRotation = RotationManager.serverRotation ?: return null
        val state = anchor.getState() ?: return null
        return raytraceBlock(
            range.toDouble().coerceAtLeast(wallsRange.toDouble()),
            serverRotation,
            anchor,
            state
        )?.takeIf { it.type == HitResult.Type.BLOCK && it.blockPos == anchor }
    }

    fun isLookingAtAnchor(anchor: BlockPos, side: Direction, range: Float, wallsRange: Float): Boolean {
        val hit = raytraceToAnchor(anchor, range, wallsRange) ?: return false
        return hit.direction == side
    }

    fun buildBlockHit(anchor: BlockPos, side: Direction): BlockHitResult? {
        val targetPoint = anchor.center.add(0.0, 0.5, 0.0)
        return BlockHitResult(targetPoint, side, anchor, false)
    }

    fun buildPlacementHit(base: BlockPos, side: Direction): BlockHitResult? {
        val targetPoint = base.center.add(0.0, 0.5, 0.0)
        return BlockHitResult(targetPoint, side, base, false)
    }

    fun aimAt(vec: Vec3, rotations: RotationsValueGroup, provider: ClientModule) {
        RotationManager.setRotationTarget(
            Rotation.lookingAt(point = vec, from = player.eyePosition),
            valueGroup = rotations,
            priority = Priority.IMPORTANT_FOR_PLAYER_LIFE,
            provider = provider
        )
    }

    /**
     * Performs a block interaction from [slot] while suppressing the most common
     * Grim BadPacketsA duplicate held-item-change flag. If the desired slot is
     * already selected, we do NOT send a second [ServerboundSetCarriedItemPacket]
     * for the same slot; if we must switch, we switch and remember the slot so
     * the next tick won't accidentally re-send the same value.
     */
    fun clickBlockAvoidingDuplicateSlot(
        rayTraceResult: BlockHitResult,
        slot: Int,
        swingMode: SwingMode,
    ) {
        val hand = if (slot == Inventory.SLOT_OFFHAND) InteractionHand.OFF_HAND else InteractionHand.MAIN_HAND
        val prevHotbarSlot = player.inventory.selectedSlot

        if (hand == InteractionHand.MAIN_HAND && slot != prevHotbarSlot) {
            if (slot == lastUsedSlot) return
            player.inventory.selectedSlot = slot
            player.connection.sendHeldItemChange(slot)
            lastUsedSlot = slot
        } else {
            lastUsedSlot = prevHotbarSlot
        }

        interaction.startPrediction(world) { sequence ->
            ServerboundUseItemOnPacket(hand, rayTraceResult, sequence)
        }

        val itemUsageContext = UseOnContext(player, hand, rayTraceResult)
        val itemStack = player.inventory.getItem(slot)

        val actionResult = if (player.isCreative) {
            val count = itemStack.count
            val result = itemStack.useOn(itemUsageContext)
            itemStack.count = count
            result
        } else {
            itemStack.useOn(itemUsageContext)
        }

        if (actionResult.shouldSwingHand()) {
            swingMode.swing(hand)
        }

        if (hand == InteractionHand.MAIN_HAND && slot != prevHotbarSlot) {
            player.connection.sendHeldItemChange(prevHotbarSlot)
            lastUsedSlot = prevHotbarSlot
        }

        player.inventory.selectedSlot = prevHotbarSlot
    }

    /**
     * Sends a block-use packet (charge/detonate) from [slot] and always swings.
     * Unlike [clickBlockAvoidingDuplicateSlot], this does not predict the item's
     * client-side [useOn] behaviour, which is important for respawn-anchor charge
     * and detonation interactions.
     */
    fun interactBlock(rayTraceResult: BlockHitResult, slot: Int, swingMode: SwingMode) {
        val hand = if (slot == Inventory.SLOT_OFFHAND) InteractionHand.OFF_HAND else InteractionHand.MAIN_HAND
        val prevHotbarSlot = player.inventory.selectedSlot

        if (hand == InteractionHand.MAIN_HAND && slot != prevHotbarSlot) {
            if (slot == lastUsedSlot) return
            player.inventory.selectedSlot = slot
            player.connection.sendHeldItemChange(slot)
            lastUsedSlot = slot
        } else {
            lastUsedSlot = prevHotbarSlot
        }

        interaction.startPrediction(world) { sequence ->
            ServerboundUseItemOnPacket(hand, rayTraceResult, sequence)
        }
        swingMode.swing(hand)

        if (hand == InteractionHand.MAIN_HAND && slot != prevHotbarSlot) {
            player.connection.sendHeldItemChange(prevHotbarSlot)
            lastUsedSlot = prevHotbarSlot
        }

        player.inventory.selectedSlot = prevHotbarSlot
    }
}
