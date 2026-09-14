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
package net.ccbluex.liquidbounce.features.module.modules.combat.totem

import net.ccbluex.liquidbounce.config.types.group.ValueGroup
import net.ccbluex.liquidbounce.event.events.ScheduleInventoryActionEvent
import net.ccbluex.liquidbounce.utils.client.Chronometer
import net.ccbluex.liquidbounce.utils.inventory.HotbarItemSlot
import net.ccbluex.liquidbounce.utils.inventory.InventoryAction
import net.ccbluex.liquidbounce.utils.inventory.InventoryConstraints
import net.ccbluex.liquidbounce.utils.inventory.ItemSlot
import net.ccbluex.liquidbounce.utils.inventory.Slots
import net.ccbluex.liquidbounce.utils.item.getEnchantmentCount
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.Items

/**
 * Shared hotbar staging for the two totem features that need a totem in the HOTBAR rather than
 * straight in the offhand: [ModuleMainHandTotem], which then holds that slot in the main hand, and
 * `ModuleAutoTotem`'s `Route = MainHand`, which then presses the vanilla offhand swap on it.
 *
 * One group for both, mounted in `GlobalManager` next to
 * [net.ccbluex.liquidbounce.utils.inventory.HandSwapGate], for the same reason that one is global:
 * two features that both move items into one hotbar slot must agree on WHICH slot and on what
 * happens to the item they displace, or they spend the fight undoing each other. Each feature keeps
 * its own triggers and thresholds; only the slot policy and the refill live here.
 *
 * Design notes:
 * - **The anchor is sticky.** The first slot staging picks is remembered in [anchor] and reused for
 *   every later refill, so a fight does not walk the totem across the whole hotbar. It is dropped
 *   only by [reset] (feature disabled, world change, death) or when the displaced item is put back.
 * - **The displaced item is remembered by IDENTITY first** ([findDisplaced]), exactly like
 *   `ModuleAutoTotem.findSlotOf`: `ItemStack` does not override `equals`, and a client-side swap
 *   moves the very same instance, so identity is the only thing that names the precise stack we
 *   pushed out. The component fallback covers a `ClientboundContainerSetContentPacket` resync, which
 *   rebuilds every stack in the menu and breaks identity for good.
 * - **A SWAP is its own inverse**, so putting the displaced item back is the same click again — but
 *   only while both ends still hold what they held. The totem is the end that changes (it gets
 *   spent), so the restore is re-derived from where the displaced stack actually IS now instead of
 *   being replayed blind the way `AnchoredHotbarSwapController` does it.
 * - **Every click goes through the caller's own Constraints tree.** [ensureStaged] and
 *   [releaseDisplaced] take an [InventoryConstraints] rather than owning one, so a staging click
 *   made for AutoTotem is paced and gated by AutoTotem's settings and a click made for
 *   MainHandTotem by its own. That keeps AutoTotem's "every click goes through its Constraints
 *   tree" invariant intact even on the new route.
 * - **[isStaging] is the anti-ghost window** for the staging click itself. The staging SWAP targets
 *   a hotbar slot, so unless that slot happens to be the held one it does NOT arm `HandSwapGate`
 *   (`HandSwapGate.handSwapReason` only knows the offhand button and the held slot) — and it is
 *   still a container click carrying a state id, so an aura that consumes a slot inside its round
 *   trip makes the server answer it with a full resync and the staged totem becomes a ghost. The
 *   owning feature ORs this into whatever flag the auras stand down on.
 */
object TotemStaging : ValueGroup("TotemStaging") {

    /** Minimum spacing between two staging clicks of ours, matching `ModuleAutoTotem`'s pacing. */
    private const val ACTION_DELAY_MS = 300L

    /**
     * Dead man's switch for [isStaging]: how long a staging click may stay unsent before the window
     * lifts by itself. Same reasoning and same value as `ModuleAutoTotem.PENDING_SWAP_MS` — a chain
     * can still be dropped after we scheduled it (`HandSwapGate` defers it, the cycle aborts on
     * `requiresUpdate`), and a flag that stands the auras down must never be able to stick.
     */
    private const val PENDING_STAGE_MS = 500L

    /** Prefer an empty hotbar slot; fall back to [fallbackSlot] only when the hotbar is full. */
    private val autoFreeSlot by boolean("AutoFreeSlot", true)

    /** The slot used when [autoFreeSlot] is off, or when it is on and no hotbar slot is empty. */
    private val fallbackSlot by int("FallbackSlot", 9, 1..9)

    /** Put whatever the totem displaced back into the anchor once the feature is done with it. */
    private val restoreDisplaced by boolean("RestoreDisplaced", true)

    /** The hotbar slot staging settled on, sticky for the whole engagement. */
    private var anchor: HotbarItemSlot? = null

    /** The stack the staged totem pushed out of [anchor], or null when it displaced nothing. */
    private var displaced: ItemStack? = null

    /** Pacing for our own clicks. */
    private val pace = Chronometer()

    /** Wall clock of the last staging click handed to `InventoryManager`, or 0 while none is owed. */
    @Volatile
    private var scheduledMs = 0L

    /**
     * Whether a staging click of ours may still be in flight — see the class KDoc.
     *
     * Bounded by [PENDING_STAGE_MS] so a chain the Constraints tree keeps refusing cannot hold the
     * auras down forever.
     */
    val isStaging: Boolean
        get() {
            val scheduled = scheduledMs
            return scheduled != 0L && System.currentTimeMillis() - scheduled < PENDING_STAGE_MS
        }

    /** The hotbar slot that holds a staged totem right now, or null when none does. */
    val stagedSlot: HotbarItemSlot?
        get() {
            anchor?.takeIf { it.itemStack.isTotem() }?.let { return it }
            return Slots.Hotbar.findSlot { it.isTotem() }
        }

    /** What [ensureStaged] managed to do this cycle. */
    enum class StageState {
        /** A totem sits in [stagedSlot] right now and can be used this very tick. */
        READY,

        /** A click was scheduled, or pacing is not up yet — ask again next cycle. */
        WORKING,

        /** No totem left anywhere, or no hotbar slot may be used. Nothing more to try. */
        UNAVAILABLE,
    }

    /**
     * Makes sure a totem sits in a hotbar slot, scheduling one SWAP out of the main inventory when
     * it does not.
     *
     * This is also the refill: it is written to be called every scheduling cycle, so the tick after
     * a staged totem is spent the next one is already on its way in. Nothing here looks at health or
     * danger — that is the caller's job.
     *
     * @param preferPlain spend unenchanted totems first, mirroring `ModuleAutoTotem.saveEnchanted`.
     *   The enchanted-stack IDENTITY bookkeeping that module does for its offhand route is not
     *   reproduced here; this is the cheaper "plain first, enchanted only if that is all there is".
     */
    fun ensureStaged(
        event: ScheduleInventoryActionEvent,
        constraints: InventoryConstraints,
        preferPlain: Boolean = true,
    ): StageState {
        // Adopt whatever is already there. A totem the player parked in the hotbar by hand is a
        // perfectly good staged totem, and claiming it displaces nothing.
        stagedSlot?.let {
            if (anchor == null) {
                anchor = it
            }
            return StageState.READY
        }

        val source = findSource(preferPlain) ?: return StageState.UNAVAILABLE
        val destination = anchor ?: pickAnchor() ?: return StageState.UNAVAILABLE

        if (!pace.hasAtLeastElapsed(ACTION_DELAY_MS)) {
            return StageState.WORKING
        }

        // Only a real item is worth putting back. An empty slot displaces nothing, and a totem in
        // the anchor cannot happen here — stagedSlot would have returned READY above.
        val occupant = destination.itemStack
        if (displaced == null && !occupant.isEmpty) {
            displaced = occupant
        }

        val action = InventoryAction.Click.performSwap(from = source, to = destination)
        event.schedule(constraints, action)

        anchor = destination
        pace.reset()
        armStageWindow(action, constraints)

        return StageState.WORKING
    }

    /**
     * Puts the displaced item back into the anchor and forgets the anchor.
     *
     * @return true once there is nothing left owed — either the item is home, or there was never
     *   anything to put back, or the stack is gone for good (spent, dropped, moved by hand). False
     *   means a click was scheduled or is being paced and the caller should ask again.
     */
    fun releaseDisplaced(event: ScheduleInventoryActionEvent, constraints: InventoryConstraints): Boolean {
        val saved = displaced
        val slot = anchor

        if (!restoreDisplaced || saved == null || slot == null) {
            reset()
            return true
        }

        // Already home.
        if (slot.itemStack === saved) {
            reset()
            return true
        }

        // Only a stack sitting in the main inventory is worth moving: anywhere else in the hotbar it
        // is already reachable, and chasing it would just shuffle the bar.
        val source = findDisplaced(saved)
        if (source == null) {
            reset()
            return true
        }

        if (!pace.hasAtLeastElapsed(ACTION_DELAY_MS)) {
            return false
        }

        val action = InventoryAction.Click.performSwap(from = source, to = slot)
        event.schedule(constraints, action)

        pace.reset()
        armStageWindow(action, constraints)
        reset(keepWindow = true)

        return true
    }

    /** Drops all staging state. For disable / world change / death paths. */
    fun reset() = reset(keepWindow = false)

    private fun reset(keepWindow: Boolean) {
        anchor = null
        displaced = null

        if (!keepWindow) {
            scheduledMs = 0L
            pace.reset(0)
        }
    }

    /**
     * Opens the [isStaging] window for the click just scheduled.
     *
     * [InventoryAction.canPerformAction] is the same test `InventoryManager` filters the schedule
     * with (`InventoryManager.kt:126-127`), read here in the same cycle and so against the same
     * world: a chain the Constraints tree refuses never reaches the manager at all, so no click is
     * coming and nothing may be stood down for it.
     */
    private fun armStageWindow(action: InventoryAction, constraints: InventoryConstraints) {
        if (!action.canPerformAction(constraints)) {
            return
        }

        scheduledMs = System.currentTimeMillis()
    }

    /**
     * The hotbar slot to stage into.
     *
     * An empty slot first, so the common case costs the player nothing. [fallbackSlot] is the
     * deliberate eviction when the bar is full — its occupant is remembered in [displaced] and put
     * back by [releaseDisplaced].
     */
    private fun pickAnchor(): HotbarItemSlot? {
        if (autoFreeSlot) {
            Slots.Hotbar.findSlot { it.isEmpty }?.let { return it }
        }

        return Slots.Hotbar[fallbackSlot - 1]
    }

    /** A totem in the main inventory to stage. The hotbar is not searched — [stagedSlot] did that. */
    private fun findSource(preferPlain: Boolean): ItemSlot? {
        if (preferPlain) {
            Slots.Inventory.findSlot { it.isPlainTotem() }?.let { return it }
        }

        return Slots.Inventory.findSlot { it.isTotem() }
    }

    /**
     * Where the displaced stack ended up. Identity first, then components — see the class KDoc on
     * why both are needed.
     */
    private fun findDisplaced(stack: ItemStack): ItemSlot? =
        Slots.Inventory.find { it.itemStack === stack }
            ?: Slots.Inventory.find { !it.itemStack.isEmpty && ItemStack.matches(it.itemStack, stack) }

    private fun ItemStack.isTotem() = this.`is`(Items.TOTEM_OF_UNDYING)

    private fun ItemStack.isPlainTotem() = isTotem() && getEnchantmentCount() == 0

}
