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
package net.ccbluex.liquidbounce.features.module.modules.combat.crystal

import net.ccbluex.liquidbounce.event.events.RotationUpdateEvent
import net.ccbluex.liquidbounce.event.handler
import net.ccbluex.liquidbounce.features.module.ModuleCategories
import net.ccbluex.liquidbounce.features.module.modules.combat.crystal.calc.CalcResult
import net.ccbluex.liquidbounce.features.module.modules.combat.crystal.calc.CrystalCalc
import net.ccbluex.liquidbounce.features.module.modules.combat.crystal.calc.CrystalCalcWorker
import net.ccbluex.liquidbounce.features.module.modules.combat.crystal.place.CatleanBlockPlacer
import net.ccbluex.liquidbounce.features.module.modules.combat.crystal.place.CatleanPlaceModule
import net.ccbluex.liquidbounce.features.module.modules.combat.crystal.place.IgnoreMode
import net.ccbluex.liquidbounce.utils.client.Chronometer
import net.minecraft.core.BlockPos
import net.minecraft.core.Direction
import net.minecraft.world.level.block.Block
import net.minecraft.world.level.block.Blocks

/**
 * Puts a block down so a crystal has somewhere to stand (`su.catlean._c`).
 *
 * Rides on [ModuleAutoCrystal] rather than doing its own thinking, and that is the design, not a
 * shortcut: base-placing is only ever worth doing when it unlocks a BETTER crystal than the ones
 * already available, and only the aura's own calculation knows what those are worth.
 *
 * So the decision is a comparison of two full scans of the same world — one as it is, one with the
 * missing support declared solid — and the block goes down only when the second beats the first by
 * more than a point of damage. Everything in that sentence is load-bearing:
 *
 * - **Better than the current best**, or we are spending a block and a tick to place a crystal we
 *   could already have placed.
 * - **By more than one damage**, because the two scans differ by an assumption, and an advantage
 *   inside the noise of that assumption is not an advantage.
 * - **[onlyNoPositions]** tightens it further to "only when there is nothing at all", for players
 *   who would rather never spend obsidian on an improvement.
 */
object ModuleAutoBasePlace : CatleanPlaceModule("AutoBasePlace", ModuleCategories.COMBAT) {

    /**
     * Follow the base with a sponge on top.
     *
     * For water: an obsidian base under a target standing in water is useless while the water is
     * still there, and a sponge is the only thing that clears it in one action.
     */
    private val sponges by boolean("Sponges", false)
    private val spongeDelay by int("SpongeDelay", 10, 0..60)

    /** Only base-place when the aura has no position at all, rather than when it has a worse one. */
    private val onlyNoPositions by boolean("OnlyNoPositions", false)

    override val blocks: List<Block> = listOf(Blocks.OBSIDIAN)

    /** The base we last put down, so the sponge knows where to go. */
    private var lastBase: BlockPos? = null
    private val spongeClock = Chronometer()
    private val scanClock = Chronometer()

    @Suppress("unused")
    private val updateHandler = handler<RotationUpdateEvent> {
        if (!ModuleAutoCrystal.running) {
            return@handler
        }

        val target = ModuleAutoCrystal.target ?: return@handler

        // The aura's scan is reused rather than repeated — it is exactly "what is possible without a
        // base" — but only when it is THIS tick's. It is written inside the aura's placement path,
        // which is skipped whenever its delay has not elapsed or it has no crystal, so an old or
        // empty list is a real possibility and comparing against one places bases that improve on
        // nothing.
        if (!ModuleAutoCrystal.scannedThisTick) {
            placeSponge()
            return@handler
        }

        val withoutBase = best(ModuleAutoCrystal.lastScan)?.damageData?.targetDamage ?: 0.0f

        // A damage test, not a null test: the aura having SOME position is not the same as it having
        // a position worth anything.
        if (onlyNoPositions && withoutBase > 0.0f) {
            placeSponge()
            return@handler
        }

        // Under AsyncCalc the aura's worker already produced this list — it runs the base-place
        // variant too whenever this module is on — so there is nothing to compute here at all.
        val worker = CrystalCalcWorker.result

        val withBase = if (worker != null && ModuleAutoCrystal.asyncCalcEnabled) {
            best(needingABase(worker.basePlacements))
        } else {
            // The base-place scan is the expensive one — with the support requirement relaxed, far
            // more cells survive to the damage calculation — so synchronously it does not run every
            // tick. A base is worth placing for a whole exchange, not for a single tick, and this is
            // nowhere near often enough to miss one.
            if (!scanClock.hasElapsed(SCAN_INTERVAL_MS)) {
                placeSponge()
                return@handler
            }
            scanClock.reset()

            val config = ModuleAutoCrystal.snapshotFor(target)
            best(
                needingABase(
                    CrystalCalc.scanPlacements(config, ModuleAutoCrystal::isReserved, basePlace = true)
                )
            )
        } ?: run {
            placeSponge()
            return@handler
        }

        if (!isWorthIt(withBase, withoutBase)) {
            placeSponge()
            return@handler
        }

        // The calculation reports the SUPPORT cell, which is exactly the cell we have to fill —
        // the crystal will stand on top of it.
        val basePos = withBase.placePos ?: return@handler

        // OnlyCrystals rather than All: the cell we are filling is directly under where a crystal is
        // about to go, and on a busy floor there is routinely one standing in the way of the block
        // that would let us place a better one.
        if (place(listOf(basePos), ignore = IgnoreMode.ONLY_CRYSTALS)) {
            lastBase = basePos
            spongeClock.reset()
        }
    }

    /**
     * Only the results that actually need a block put down.
     *
     * The base-place scan returns BOTH kinds: cells that already have obsidian come back with a hit
     * result, cells that do not come back as a bare position. Ranking the mixed list routinely picked
     * a cell that was already supported, whose "base" could then never be placed because the block
     * is not replaceable — so the module chose a position and did nothing with it.
     */
    private fun needingABase(results: List<CalcResult>): List<CalcResult> =
        results.filter { it.placeHit == null }

    /** Whether a placement here is geometrically possible and not already in flight. */
    private fun canPlaceAt(pos: BlockPos): Boolean =
        CatleanBlockPlacer.canPlaceAt(pos, interact, IgnoreMode.ONLY_CRYSTALS, range, wallRange)

    private fun best(results: List<CalcResult>): CalcResult? =
        results.maxWithOrNull(
            compareBy<CalcResult> { it.damageData.lethal }.thenBy { it.damageData.targetDamage }
        )

    /**
     * Whether the base earns its place.
     *
     * With nothing to compare against any position is an improvement. Otherwise it has to be a
     * clear one — see the class docs for why the margin is not zero.
     */
    private fun isWorthIt(withBase: CalcResult, withoutBase: Float): Boolean {
        val gained = withBase.damageData.targetDamage

        // Three comparisons, not two. The one that was missing is against what the aura is ALREADY
        // committed to placing: without it the module spends obsidian to unlock a crystal no better
        // than the one about to go down anyway.
        if (gained <= ModuleAutoCrystal.committedDamage) {
            return false
        }

        // With nothing else to beat, the base still has to be worth the block: the margin applies
        // against zero exactly as it applies against a real alternative.
        return gained - withoutBase > MIN_IMPROVEMENT
    }

    /**
     * Drop a sponge on the base we just placed, if it is standing in water.
     *
     * Deliberately a separate action on its own delay rather than part of the placement: they are
     * two blocks and two clicks, and trying to do both in one tick is what the delay exists to
     * prevent.
     */
    private fun placeSponge() {
        if (!sponges) {
            return
        }

        val base = lastBase ?: return
        if (!spongeClock.hasElapsed(spongeDelay.toLong() * MS_PER_TICK)) {
            return
        }

        val above = base.above()
        val state = world.getBlockState(above)

        // The cell above is only the TEST — is there water where the crystal has to go. Air means
        // nothing to soak up; a cell that cannot be replaced means the sponge would not fit anyway.
        if (state.isAir || !state.canBeReplaced()) {
            return
        }

        // One sponge is enough for the whole pocket, so a neighbour that already has one means the
        // job is done.
        if (SIDES.any { world.getBlockState(base.relative(it)).block === Blocks.SPONGE }) {
            return
        }

        // Beside the base, never above it — above it is where the crystal has to stand. Any cell a
        // placement can reach will do: requiring WATER in the cell itself, as this did, refuses the
        // ordinary case of water above the base and air beside it. A sponge drains everything within
        // seven blocks of wherever it lands, so it does not need to be standing in the water.
        val spot = SIDES.map(base::relative).firstOrNull { canPlaceAt(it) } ?: return

        // NONE rather than the default: a sponge has no business attacking a crystal to make room,
        // and the default would send it through the crystal-clearing path to place a block that is
        // not even on the crystal's own cell.
        if (place(listOf(spot), blockList = SPONGE, ignore = IgnoreMode.NONE)) {
            spongeClock.reset()
        }
    }

    override fun onDisabled() {
        lastBase = null
        super.onDisabled()
    }

    private val SPONGE = listOf(Blocks.SPONGE)

    /** Every direction but UP: up is the crystal's cell and must stay clear. */
    private val SIDES = Direction.entries.filter { it != Direction.UP }

    /** Damage the base has to add before it is worth a block and a tick. */
    private const val MIN_IMPROVEMENT = 1.0f

    private const val MS_PER_TICK = 50L

    /** How often the base-place scan may run. Four ticks. */
    private const val SCAN_INTERVAL_MS = 200L

}
