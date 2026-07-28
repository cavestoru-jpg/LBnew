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
package net.ccbluex.liquidbounce.features.module.modules.combat.autocrystal

import net.ccbluex.liquidbounce.features.module.modules.world.speedmine.ModuleSpeedMine
import net.ccbluex.liquidbounce.utils.aiming.RotationManager
import net.ccbluex.liquidbounce.utils.block.SwingMode
import net.ccbluex.liquidbounce.utils.raytracing.raytraceBlock
import net.minecraft.core.BlockPos
import net.minecraft.core.Direction
import net.minecraft.network.protocol.game.ServerboundPlayerActionPacket
import net.minecraft.world.InteractionHand
import kotlin.math.ceil

/**
 * Starts a vanilla-faithful dig on [pos] (Grim FastBreak / AirLiquidBreak / NoSwingBreak /
 * MultiBreak / RotationBreak). Insta-break blocks (fire, grass, torches) get a START only —
 * the server breaks them on START, so a STOP would be digging air (AirLiquidBreak). Slower
 * blocks are driven by the dig state machine in [continueDigging]: one swing per tick and a
 * STOP once the vanilla break time has elapsed. Only ONE dig runs at a time; a new target
 * while digging a different pos is skipped (MultiBreak).
 */
internal fun ModuleAutoCrystal.mineBlock(pos: BlockPos) {
    // Grim PacketOrderJ / MultiActionsF (experimental): one action per tick-window.
    if (experimentalChecks && actedThisTick) return
    // One dig at a time: while a dig is running, [continueDigging] drives it — a second
    // START (same or different pos) would flag Grim MultiBreak / FastBreak.
    if (diggingPos != null) return
    // Grim WrongBreak (STABLE): only ONE active dig pos across both modules — while
    // SpeedMine's dig is live, its pos was the last START on the wire, so our START and
    // later STOP would mismatch it (and vice versa). Unconditional, both modes.
    if (ModuleSpeedMine.activeDigPos != null) return
    // A STOP already went out in this tick-window; the next START waits for the window to
    // close (PacketOrderI spacing, handled by [continueDigging] running last).
    if (stopFiredThisTick) return
    // Grim FastBreak balance: STARTs must be >= 275 ms apart; use 300 ms for margin.
    if (System.currentTimeMillis() - lastMineStartMs < 300L) return
    // Grim FastBreak measures FINISH→START spacing (275 ms threshold, balance += 300-gap):
    // the next START must also wait >= 300 ms after the last STOP of EITHER module
    // (vanilla's 5-tick destroy delay ≈ 250 ms; the stable check, applies in both modes).
    if (System.currentTimeMillis() - maxOf(lastMineStopMs, ModuleSpeedMine.lastStopMs) < 300L) return

    val state = world.getBlockState(pos)
    val progress = state.getDestroyProgress(player, world, pos)
    if (progress <= 0.0f) return

    // Dig rotations run on either setting (with both off the user accepts RotationBreak
    // exposure, same as RotateBreak=false for attacks).
    val digRotations = rotatePlace || rotateBreak

    // Grim RotationBreak (experimental): another action already claimed this tick's single
    // aim, so the next flying would carry a rotation stepping toward the OTHER target and
    // Grim's post-flying raytrace of the START would miss the block — defer the dig.
    if (experimentalChecks && digRotations && lastAimVec != null && lastAimVec != pos.center) return

    // Settled-rotation gate (Grim RotationBreak) — see [attackCrystal].
    if (digRotations && !rotationSettledAt(pos.center)) {
        aimAt(pos.center)
        return
    }
    // Shares the action budget with place/attack, so a START never lands in their
    // tick-window (the limiter allows only one action per handler pass).
    if (!rateLimit()) return

    if (digRotations) {
        aimAt(pos.center)
    }

    // The packet-path swing bypasses the client swing cooldown, so the ANIMATION is always
    // on the wire before the START (Grim NoSwingBreak).
    SwingMode.HIDE_CLIENT.swing(InteractionHand.MAIN_HAND)
    val dir = faceOf(pos)
    interaction.startPrediction(world) { seq ->
        ServerboundPlayerActionPacket(
            ServerboundPlayerActionPacket.Action.START_DESTROY_BLOCK,
            pos, dir, seq
        )
    }
    val now = System.currentTimeMillis()
    lastMineStartMs = now
    // The START is this tick's one action (Grim PacketOrderJ / MultiActionsF,
    // experimental). continueDigging's per-tick swings/STOP do NOT touch this flag — the
    // STOP runs at the very end of the tick with nothing after it.
    actedThisTick = true

    if (progress >= 1.0f) {
        return // insta-break: NEVER a STOP (Grim AirLiquidBreak)
    }

    diggingPos = pos
    digStartMs = now
    digRequiredMs = (ceil(1.0 / progress) * 50 + 50).toLong() // vanilla ticks + small margin
}

/**
 * Per-tick dig continuation, run at the END of the tick handler (after the break/place
 * sections) so a STOP never lands in the same tick-window BEFORE an attack/place (Grim
 * PacketOrderI flags action-after-dig in one window; action-before-dig is clean).
 */
internal fun ModuleAutoCrystal.continueDigging() {
    val pos = diggingPos ?: return
    if (isPaused()) return // digging freezes while the module pauses (e.g. eating, vehicle)
    // Grim MultiInteractA / PacketOrderJ / MultiActionsF (experimental): freeze the dig
    // while KillAura has a live target — its attack lands in a tick-window the local
    // [actedThisTick] mutex cannot see. State is kept; the STOP goes out after KillAura
    // is done (a deferred STOP is safe for FastBreak).
    if (experimentalChecks && shouldYieldToKillAura()) return

    if (world.getBlockState(pos).isAir) {
        // Already gone (server-side break/explosion): a STOP would be digging air.
        diggingPos = null
        return
    }

    // Dig rotations run on either setting (with both off the user accepts RotationBreak
    // exposure, same as RotateBreak=false for attacks).
    val digRotations = rotatePlace || rotateBreak

    if (digRotations) {
        aimAt(pos.center) // keep the rotation alive while digging (Grim RotationBreak)
    }
    // ANIMATION on every dig tick (Grim NoSwingBreak) — also in deferral ticks: the swing
    // is harmless either way.
    SwingMode.HIDE_CLIENT.swing(InteractionHand.MAIN_HAND)

    if (System.currentTimeMillis() - digStartMs >= digRequiredMs) {
        if (experimentalChecks) {
            // Grim MultiActionsF (experimental): an attack/place already went out in this
            // tick-window — defer the STOP to the next tick (a late STOP never trips
            // FastBreak, which only punishes breaking too EARLY).
            if (actedThisTick) return
            // Grim MultiBreak / MultiActionsF (experimental): SpeedMine sent dig packets
            // within this tick-window — defer the STOP. Timestamp-based, because the two
            // modules' handler order is undefined (< 40 ms = same window).
            if (System.currentTimeMillis() - ModuleSpeedMine.lastBlockActionMs < 40L) return
            // Grim RotationBreak (experimental): another action claimed this tick's aim, or
            // the wire rotation has not settled on the dig pos yet — defer the STOP so
            // Grim's post-flying raytrace hits the block.
            if (digRotations &&
                ((lastAimVec != null && lastAimVec != pos.center) || !rotationSettledAt(pos.center))
            ) {
                return
            }
        }
        val dir = faceOf(pos)
        interaction.startPrediction(world) { seq ->
            ServerboundPlayerActionPacket(
                ServerboundPlayerActionPacket.Action.STOP_DESTROY_BLOCK,
                pos, dir, seq
            )
        }
        diggingPos = null
        stopFiredThisTick = true
        // Grim FastBreak measures FINISH→START spacing; [mineBlock] paces the next START
        // off this timestamp.
        lastMineStopMs = System.currentTimeMillis()
    }
}

internal fun ModuleAutoCrystal.faceOf(pos: BlockPos): Direction {
    val state = world.getBlockState(pos)
    return raytraceBlock(
        range = player.blockInteractionRange() + 1.0,
        rotation = RotationManager.serverRotation,
        pos = pos,
        state = state,
    )?.direction ?: player.direction
}
