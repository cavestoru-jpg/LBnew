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
package net.ccbluex.liquidbounce.features.module.modules.combat.crystal.place

import net.ccbluex.liquidbounce.config.types.group.ValueGroup
import net.ccbluex.liquidbounce.features.module.ClientModule
import net.ccbluex.liquidbounce.features.module.ModuleCategory
import net.ccbluex.liquidbounce.features.module.modules.player.ModuleBlink
import net.ccbluex.liquidbounce.utils.aiming.RotationManager
import net.ccbluex.liquidbounce.utils.aiming.RotationTarget
import net.ccbluex.liquidbounce.utils.aiming.features.MovementCorrection
import net.ccbluex.liquidbounce.utils.client.RestrictedSingleUseAction
import net.ccbluex.liquidbounce.utils.inventory.InventoryManager
import net.ccbluex.liquidbounce.utils.inventory.Slots
import net.ccbluex.liquidbounce.utils.kotlin.Priority
import net.minecraft.core.BlockPos
import net.minecraft.world.item.Item
import net.minecraft.world.level.block.Block

/**
 * Base of catlean's eight block-placing modules (`su.catlean._0`): AutoBasePlace, Surround,
 * HoleFiller, SourceFiller, Blocker, AutoWeb, AutoSweetBerries, AntiPhase.
 *
 * Everything a placing module shares lives here — the reach pair, the interaction modes, the pause
 * conditions, the per-tick budget — so a subclass only has to answer two questions: which blocks it
 * places ([blocks]) and which positions it wants filled. [place] does the rest.
 *
 * The budget is worth spelling out, because it is where [PlaceTiming] earns its keep:
 * [blocksPerAction] is how many positions may be filled per action and [delayPerAction] how many
 * ticks to wait afterwards, but under [PlaceTiming.VANILLA] the loop stops after the FIRST success
 * regardless. That is the difference between building a surround the way a player would and
 * building it the way only a client can.
 */
abstract class CatleanPlaceModule(
    name: String,
    category: ModuleCategory
) : ClientModule(name, category) {

    private val timing by enumChoice("Timing", PlaceTiming.VANILLA)
    private val blocksPerAction by int("BlocksPerAction", 6, 2..20)
    private val delayPerAction by int("DelayPerAction", 0, 0..10)

    /**
     * Whether the aim is moved onto the placement.
     *
     * Off means the click is sent at whatever the player happens to be looking at, which every
     * server-side check that compares the two will notice. It exists because on servers that do not
     * check, not moving the aim is strictly better.
     */
    protected val rotate by boolean("Rotate", true)

    /**
     * Send the placement's rotation as its own packet around the click instead of steering the real
     * aim into it.
     *
     * Only meaningful together with [PlaceTiming.INSTANT]: the point is to put the right rotation on
     * the wire for the tick the click lands in, which is only possible when the click is in this
     * tick to begin with.
     */
    protected val grimSilent by boolean("GrimSilent", false)

    protected val placeMode by enumChoice("PlaceMode", PlaceMode.NORMAL)
    protected val interact by enumChoice("Interact", InteractMode.STRICT)
    protected val switchMode by enumChoice("Switch", PlaceSwitchMode.SILENT)

    protected val range by float("Range", 4.0f, 2.0f..10.0f)
    protected val wallRange by float("WallRange", 4.0f, 2.0f..10.0f)

    private val pause = tree(Pause)

    private object Pause : ValueGroup("Pause") {
        val mining by boolean("Mining", false)
        val eating by boolean("Eating", false)
        val inventory by boolean("Inventory", false)
        val blink by boolean("Blink", false)
    }

    private val render by enumChoice("Render", PlaceRender.BOTH)

    /** Ticks still owed to [delayPerAction] before the next action may run. */
    private var actionDelay = 0

    private companion object {
        /** How far the aim may be dragged off before the plan is abandoned. */
        const val RESET_THRESHOLD = 2.0f
    }

    /** Which blocks this module places. The first one found in the hotbar wins. */
    protected abstract val blocks: List<Block>

    /**
     * Conditions under which the module stands down, all of them opt-in.
     *
     * They are settings rather than rules because each is a trade the user owns: pausing while
     * mining keeps a dig from being interrupted but loses the placement; not pausing does the
     * reverse.
     */
    protected fun isPaused(): Boolean = when {
        Pause.mining && mc.hitResult != null && interaction.isDestroying -> true
        Pause.eating && player.isUsingItem -> true
        Pause.inventory && InventoryManager.isInventoryOpenServerSide -> true
        Pause.blink && ModuleBlink.running -> true
        else -> false
    }

    /**
     * Fill [positions], in order, as far as the budget allows. Returns whether anything was placed.
     *
     * `calcGhost` lets the caller declare positions it is about to fill so they count as solid
     * support for the ones after them — that is what makes a multi-block structure placeable in one
     * pass instead of one acknowledgement at a time.
     */
    @Suppress("ReturnCount")
    protected fun place(
        positions: List<BlockPos>,
        blockList: List<Block> = blocks,
        ignore: IgnoreMode = IgnoreMode.ALL,
        calcGhost: List<BlockPos> = emptyList()
    ): Boolean {
        if (actionDelay > 0) {
            actionDelay--
            return false
        }

        if (positions.isEmpty() || isPaused()) {
            return false
        }

        val items: Set<Item> = blockList.mapTo(HashSet()) { it.asItem() }
        val slot = Slots.Hotbar.findSlot(items)?.hotbarIndex ?: return false

        var budget = blocksPerAction
        var placedAny = false

        for (pos in positions) {
            if (budget <= 0) {
                break
            }

            if (!placeOne(pos, slot, ignore, calcGhost)) {
                continue
            }

            placedAny = true

            // Vanilla pacing is one placement per tick, so the budget never comes into play.
            if (timing != PlaceTiming.INSTANT) {
                break
            }

            budget--
            actionDelay = delayPerAction
        }

        return placedAny
    }

    private fun placeOne(
        pos: BlockPos,
        slot: Int,
        ignore: IgnoreMode,
        calcGhost: List<BlockPos>
    ): Boolean {
        val placement = CatleanBlockPlacer.findPlacement(
            pos = pos,
            slot = slot,
            interact = interact,
            mode = placeMode,
            ignore = ignore,
            range = range,
            wallRange = wallRange,
            switchMode = switchMode,
            calcGhost = calcGhost
        ) ?: return false

        if (!rotate) {
            return placement.action() == CatleanBlockPlacer.PlacementOutcome.PLACED
        }

        // Instant snaps and clicks in the same tick. Vanilla hands the aim to the rotation manager
        // and lets it click only once the aim has ARRIVED — the original relies on the next pass
        // finding the same placement, which fires the click a tick early whenever the turn is
        // longer than one tick. `whenReached` is the fork's way of saying the same thing exactly.
        val instant = timing == PlaceTiming.INSTANT

        RotationManager.setRotationTarget(
            RotationTarget(
                rotation = placement.rotation,
                ticksUntilReset = 1,
                resetThreshold = RESET_THRESHOLD,
                considerInventory = Pause.inventory,
                movementCorrection = MovementCorrection.SILENT,
                whenReached = if (instant) {
                    null
                } else {
                    RestrictedSingleUseAction({ running }, { placement.action() })
                }
            ),
            Priority.IMPORTANT_FOR_USAGE_2,
            this
        )

        if (!instant) {
            // Reported as placed: the click is committed to `whenReached`, and reporting false
            // would make the caller retry the same position every tick until the aim lands.
            return true
        }

        return placement.action() == CatleanBlockPlacer.PlacementOutcome.PLACED
    }

    /** Whether the module draws anything over its positions. */
    protected val isRendering: Boolean
        get() = render != PlaceRender.NONE

    override fun onDisabled() {
        actionDelay = 0
        super.onDisabled()
    }

}
