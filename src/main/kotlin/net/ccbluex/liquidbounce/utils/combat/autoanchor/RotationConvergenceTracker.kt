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
package net.ccbluex.liquidbounce.utils.combat.autoanchor

import net.ccbluex.liquidbounce.utils.aiming.RotationManager
import net.ccbluex.liquidbounce.utils.client.mc
import net.minecraft.util.Mth
import kotlin.math.abs

/**
 * Port of echo's `RotationConvergenceTracker`: tracks the per-tick yaw/pitch delta
 * from the previous tick for the Grim DuplicateRotPlace bypass -- the check gates
 * on `deltaX > 2`, so as long as we only fire interactions on a tick where last
 * tick's delta was small (or non-duplicating while falling), we never trip it.
 *
 * LB routes every outgoing rotation through [RotationManager.serverRotation]
 * (silent or not) -- that is exactly what Grim sees, so only that rotation needs
 * tracking (echo tracks the visible and silent rotations separately).
 */
class RotationConvergenceTracker {
    private var prevYaw = 0f
    private var prevPitch = 0f
    private var lastDeltaYaw = Float.MAX_VALUE
    private var lastDeltaPitch = Float.MAX_VALUE
    private var lastInteractionPitchDelta = 0f
    private var primed = false
    private var hasInteractionPitchDelta = false

    fun reset() {
        primed = false
        hasInteractionPitchDelta = false
    }

    /** Must run at tick HEAD, before this tick's rotation is applied/sent. */
    fun update() {
        if (mc.player == null) {
            primed = false
            return
        }

        val current = RotationManager.serverRotation
        if (primed) {
            lastDeltaYaw = abs(Mth.wrapDegrees(current.yaw - prevYaw))
            lastDeltaPitch = abs(current.pitch - prevPitch)
        } else {
            // First sample of the session: no delta yet, force "not settled".
            lastDeltaYaw = Float.MAX_VALUE
            lastDeltaPitch = Float.MAX_VALUE
        }
        prevYaw = current.yaw
        prevPitch = current.pitch
        primed = true
    }

    /**
     * Grim's DuplicateRotPlace check keys off pitch delta only. A stable low pitch
     * delta is always fine; while falling the required pitch keeps changing, which
     * is allowed as long as it is not duplicating the previous interaction's
     * pitch delta.
     */
    fun isDuplicateRotPlaceSafe(threshold: Float): Boolean {
        if (!primed) return false
        if (lastDeltaPitch < threshold) return true
        return !hasInteractionPitchDelta || abs(lastDeltaPitch - lastInteractionPitchDelta) >= 0.001f
    }

    fun markInteraction() {
        if (!primed) return
        lastInteractionPitchDelta = lastDeltaPitch
        hasInteractionPitchDelta = true
    }
}
