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
package net.ccbluex.liquidbounce.features.module.modules.combat.crystal.calc

import net.ccbluex.liquidbounce.utils.client.logger
import net.minecraft.core.BlockPos
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/**
 * Runs the crystal scan off the game thread (`AsyncCalc`).
 *
 * The scan is the only expensive thing the aura does, and it is expensive in a way that shows: a
 * cube of cells, each survivor costing two damage calculations' worth of ray casts. Doing it on the
 * render thread means the frame waits for it.
 *
 * Three rules make this safe rather than merely fast, and all three are load-bearing:
 *
 * 1. **One job at a time.** Queuing a job per tick while each takes longer than a tick builds a
 *    backlog that only grows, and every result out of it is staler than the last. If the worker is
 *    busy the tick simply reuses the previous answer.
 * 2. **No entity access.** [ConfigState] carries bounding boxes collected on the game thread. Block
 *    reads off-thread are survivable; iterating the live entity list while the game mutates it is
 *    not.
 * 3. **The caller re-validates.** Every result is at least a tick old, and the world moves. What
 *    comes back is a proposal, not a decision — see [ModuleAutoCrystal] for the re-check before
 *    anything is sent.
 *
 * A job that throws is dropped rather than propagated. Off the game thread a chunk can unload
 * underneath a ray, and the honest response to that is to lose one tick's answer.
 */
object CrystalCalcWorker {

    private val executor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "crystal-calc").apply { isDaemon = true }
    }

    private val busy = AtomicBoolean(false)
    private val latest = AtomicReference<Result?>(null)

    class Result(
        val placements: List<CalcResult>,
        val basePlacements: List<CalcResult>,
        val computedAt: Long
    )

    /**
     * The most recent finished scan, or null if none has finished yet.
     *
     * Deliberately not cleared when a new job starts: while one runs the previous answer is the best
     * information available, and dropping it would make the aura idle every other tick instead of
     * acting on something slightly stale.
     */
    val result: Result?
        get() = latest.get()?.takeIf { System.currentTimeMillis() - it.computedAt <= MAX_AGE_MS }

    /**
     * How old a scan may be before it is no better than none.
     *
     * Without this the last successful scan is used forever: jobs that keep throwing leave one
     * frozen answer in place, and a `computedAt` recorded on every result was never once read. Half a
     * second is already several ticks of a fight — past that the world it describes is gone.
     */
    private const val MAX_AGE_MS = 500L

    /**
     * Start a scan if the worker is free. Returns whether one was started.
     */
    fun submit(
        config: ConfigState,
        reserved: (BlockPos) -> Boolean,
        includeBasePlace: Boolean
    ): Boolean {
        if (!busy.compareAndSet(false, true)) {
            return false
        }

        executor.execute {
            try {
                val placements = CrystalCalc.scanPlacements(config, reserved, basePlace = false)
                val basePlacements = if (includeBasePlace) {
                    CrystalCalc.scanPlacements(config, reserved, basePlace = true)
                } else {
                    emptyList()
                }

                latest.set(Result(placements, basePlacements, System.currentTimeMillis()))
            } catch (@Suppress("TooGenericExceptionCaught") error: Throwable) {
                // The world can change under a worker mid-scan. Losing this tick's answer is the
                // correct outcome; taking the client down with it is not.
                logger.debug("Crystal calculation failed off-thread", error)
            } finally {
                busy.set(false)
            }
        }

        return true
    }

    fun clear() {
        latest.set(null)
    }

}
