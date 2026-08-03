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
import net.ccbluex.liquidbounce.utils.block.getState
import net.ccbluex.liquidbounce.utils.client.interaction
import net.ccbluex.liquidbounce.utils.client.mc
import net.ccbluex.liquidbounce.utils.client.player
import net.ccbluex.liquidbounce.utils.kotlin.Priority
import net.ccbluex.liquidbounce.utils.raytracing.raytraceBlock
import net.minecraft.core.BlockPos
import net.minecraft.core.Direction
import net.minecraft.world.InteractionHand
import net.minecraft.world.InteractionResult
import net.minecraft.world.entity.player.Inventory
import net.minecraft.world.phys.BlockHitResult
import net.minecraft.world.phys.HitResult
import net.minecraft.world.phys.Vec3

/**
 * Block interaction for [ModuleAutoAnchor], routed through the vanilla sequenced pipeline.
 *
 * The previous version hand-rolled the whole exchange — raw `ServerboundUseItemOnPacket`, manual
 * `sendHeldItemChange` pairs and a local `ItemStack.useOn` simulation — and produced a
 * swap → use → swap-back triple inside one tick-window, which is exactly what Grim PacketOrderE
 * flags, while never swinging at all (`HIDE_BOTH`), which no vanilla client does after a
 * successful use. It also carried a slot-dedupe latch (`lastUsedSlot`) that silently swallowed
 * the first interaction after the player scrolled the hotbar by hand.
 *
 * Now: `MultiPlayerGameMode.useItemOn` supplies the sequence id (`startPrediction`) and announces
 * the carried slot itself (`ensureHasSentCarriedItem` — no duplicate held-item packets, Grim
 * BadPacketsA), the swing follows vanilla exactly (only on a successful CLIENT-swing-source
 * result), and the hotbar is handed back at the START of the next tick, never in the same
 * tick-window as the use (Grim PacketOrderE). The intermediate restore value never even reaches
 * the wire when the next action re-swaps first — the carried-item packet is only sent on change.
 */
internal object AutoAnchorInteractor {

    /** Hotbar slot owed back to the player, restored at the next tick's head. */
    private var pendingRestoreSlot = -1

    /** Must run first in the module's tick handler, before any interaction claims the hotbar. */
    fun tickRestore() {
        if (pendingRestoreSlot in 0..8 && mc.player != null) {
            player.inventory.selectedSlot = pendingRestoreSlot
        }
        pendingRestoreSlot = -1
    }

    /** Immediate restore for module disable. */
    fun flushRestore() = tickRestore()

    fun raytraceToAnchor(anchor: BlockPos, range: Float, wallsRange: Float): BlockHitResult? {
        val serverRotation = RotationManager.serverRotation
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
     * Uses the item in [slot] (hotbar index, or [Inventory.SLOT_OFFHAND]) on the given block
     * face. Returns whether the interaction consumed the action.
     */
    fun useOnBlock(hit: BlockHitResult, slot: Int): Boolean {
        val hand = if (slot == Inventory.SLOT_OFFHAND) InteractionHand.OFF_HAND else InteractionHand.MAIN_HAND

        if (hand == InteractionHand.MAIN_HAND) {
            val previous = player.inventory.selectedSlot
            if (slot != previous) {
                if (pendingRestoreSlot == -1) {
                    pendingRestoreSlot = previous
                }
                player.inventory.selectedSlot = slot
            } else if (pendingRestoreSlot == slot) {
                // The action keeps using the slot we were about to hand back — the debt is paid.
                pendingRestoreSlot = -1
            }
        }

        val result = interaction.useItemOn(player, hand, hit)
        if (result is InteractionResult.Success && result.swingSource == InteractionResult.SwingSource.CLIENT) {
            player.swing(hand)
        }
        return result.consumesAction()
    }
}
