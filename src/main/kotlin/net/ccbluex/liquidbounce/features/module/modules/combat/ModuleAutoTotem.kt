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
package net.ccbluex.liquidbounce.features.module.modules.combat

import net.ccbluex.liquidbounce.additions.realSelectedSlot
import net.ccbluex.liquidbounce.config.types.group.ToggleableValueGroup
import net.ccbluex.liquidbounce.config.types.list.Tagged
import net.ccbluex.liquidbounce.event.events.ScheduleInventoryActionEvent
import net.ccbluex.liquidbounce.event.handler
import net.ccbluex.liquidbounce.features.module.ClientModule
import net.ccbluex.liquidbounce.features.module.ModuleCategories
import net.ccbluex.liquidbounce.features.module.modules.render.ModuleDebug.debugParameter
import net.ccbluex.liquidbounce.utils.client.Chronometer
import net.ccbluex.liquidbounce.utils.client.SilentHotbar
import net.ccbluex.liquidbounce.utils.inventory.ArmorItemSlot
import net.ccbluex.liquidbounce.utils.inventory.HotbarItemSlot
import net.ccbluex.liquidbounce.utils.inventory.InventoryAction
import net.ccbluex.liquidbounce.utils.inventory.ItemSlot
import net.ccbluex.liquidbounce.utils.inventory.OffhandSyncTracker
import net.ccbluex.liquidbounce.utils.inventory.PlayerInventoryConstraints
import net.ccbluex.liquidbounce.utils.inventory.Slots
import net.ccbluex.liquidbounce.utils.item.getEnchantmentCount
import net.minecraft.core.component.DataComponents
import net.minecraft.world.entity.boss.enderdragon.EndCrystal
import net.minecraft.world.entity.item.PrimedTnt
import net.minecraft.world.entity.projectile.arrow.ThrownTrident
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.Items
import kotlin.math.min

/**
 * AutoTotem module
 *
 * Ported from SystemDLC (`system-source — копия`, client/module/combat/AutoTotem.java).
 * Brings a totem of undying into the configured hand when the player is in danger or on low
 * health, and optionally swaps the displaced item back once the danger passes.
 *
 * Semantics of the original, kept 1:1 (AutoTotem.java, helpers in client/util/):
 * - Triggers (`check8`/`check6`): end crystal within 6 blocks; primed TNT with fuse <= 80 within
 *   a radius (or anywhere); a hostile trident within 15 blocks moving towards the player; a fall
 *   of more than 10 blocks while airborne and not gliding; or effective health (plus absorption
 *   when GoldenHearts is on) at or below the threshold — with a separate threshold while an
 *   elytra is equipped in the chest slot.
 * - Hand choice («Рука»): Left = swap into the OFFHAND with a single SWAP click (button 40 —
 *   the vanilla F-swap slot); Right = bring the totem to the MAIN HAND, either by selecting its
 *   hotbar slot or by a SWAP click onto the current hotbar slot.
 * - Totem preference (`getInt2`): plain totems (no custom model data) first — unenchanted before
 *   enchanted when PreferUnenchanted is on — then the server-specific "sacrificial talisman"
 *   totems (custom model data float 1/2/3/4/8, the SystemDLC TrackedItem TALIC_* entries with
 *   flag2 = true); "valuable" talismans (floats 5/6/7) and unknown custom-model totems are never
 *   taken and never count as a held totem. Totems on a server item cooldown are skipped when
 *   SkipOnCooldown is on (they would not save the player).
 * - Gates (`check4`/`check9`): never while eating (optional); in offhand mode optionally never
 *   over a firework rocket in the offhand — unless falling more than 5 blocks with Fall enabled.
 * - Swap back (`check5`/`update11`): when danger is gone and health is above the threshold (or
 *   the firework rule kicks in), the displaced item is restored — the previous hotbar slot is
 *   re-selected, or the same SWAP click is repeated to return the item.
 * - Pacing: at least 400 ms between operations (`update14`), which fresh server truth about the
 *   offhand is allowed to outrank (see below).
 *
 * ANTI-GHOST (`AntiGhost`, NOT in the original — an addition of this fork). An offhand swap is a
 * container click, and a container click is predicted locally before it is sent, so the client can
 * render a totem the server does not have and will not pop. [OffhandSyncTracker] carries the
 * vanilla mechanics; this module reacts to it in three places:
 * - the offhand stops counting as a held totem while the tracker reports a suspected silent drop
 *   ([offhandGhosted]), which is the only case where re-clicking is the cure;
 * - a correction/full resync for the player's menu bypasses the 400 ms pacing, so the repair swap
 *   is not sitting out eight ticks after the truth arrives;
 * - `Rescue` silently selects a hotbar totem while the offhand is unconfirmed and health is at the
 *   threshold. A held-slot announce cannot desync, and MAIN_HAND is checked first for death
 *   protection, so this is the one totem path a ghost cannot eat ([armRescue] cites both). `Park`
 *   keeps a spare totem in a hotbar slot so the rescue always has one to select.
 *
 * OVERLAP: this fork also ships the upstream Offhand module (ModuleOffhand, Player category,
 * `player/offhand/ModuleOffhand.kt` — note its alias "AutoTotem"!), whose Totem mode manages
 * offhand totems with damage prediction. Both enabled at once schedule clicks through the same
 * InventoryManager: each one skips work while a totem it accepts is already in the offhand, but
 * with diverging item filters (e.g. PreferUnenchanted here, DEATH_PROTECTION component there) or
 * with both swap-back features armed they can alternate swaps against each other. Enable only one
 * of the two totem managers at a time.
 *
 * GRIM NOTES (design decisions, sanctioned APIs only):
 * - All container clicks go through [ScheduleInventoryActionEvent] +
 *   [InventoryAction.Click.performSwap] executed by InventoryManager — vanilla-shaped
 *   ServerboundContainerClickPacket SWAP actions with the manager's open/close tracking, click
 *   delays and constraint gating (the SystemDLC ActionQueue's movement-freeze, 1-tick click
 *   delay, close-screen resync and teleport/respawn abort are all owned by that manager and the
 *   user-facing Constraints tree here).
 * - The main-hand hotbar selection uses `player.inventory.selectedSlot = x` +
 *   `interaction.ensureHasSentCarriedItem()` — the vanilla carried-item tracker dedups the
 *   announce (no duplicate/raw SetCarriedItem packets — Grim BadPacketsA), exactly like the
 *   original's syncSelectedSlot reflection call. While another module enforces a slot through
 *   [SilentHotbar], the selection stands down instead of fighting the enforced announce.
 * - No packets are sent from the netty thread and no rotations are touched. The original's
 *   EntityStatus-35 (totem pop) listener only rescued a lost in-flight flag; this port has no
 *   such flag (the schedule is re-evaluated against the live inventory every tick), so the
 *   listener has no semantic equivalent and is intentionally not ported.
 */
object ModuleAutoTotem : ClientModule("AutoTotem", ModuleCategories.COMBAT) {

    /** Original pacing between operations: `update14`, 400 ms (AutoTotem.java:295). */
    private const val ACTION_DELAY_MS = 400L

    /** «Кристаллы»: crystal search radius (AutoTotem.java:359, 6.0). */
    private const val CRYSTAL_RANGE = 6.0

    /** «Трезубец»: trident search radius (AutoTotem.java:373, 15.0). */
    private const val TRIDENT_RANGE = 15.0

    /** «ТНТ»: maximum fuse for a TNT entity to count as active (AutoTotem.java:364, b0 = 80). */
    private const val TNT_MAX_FUSE = 80

    /**
     * Custom-model-data floats of the SystemDLC "sacrificial" talisman totems (TrackedItem
     * TALIC_MRAKA/VIHRYA/DEMONA/RAZDORA/TIRANA — flag2 = true). Values 5/6/7 are the "valuable"
     * talismans and are protected (TrackedItem.java:35-42).
     */
    private val SACRIFICIAL_CMD_FLOATS = intArrayOf(1, 2, 3, 4, 8)

    private val inventoryConstraints = tree(PlayerInventoryConstraints())

    /** «Рука» — which hand receives the totem. Default «Левая» (offhand). */
    private val hand by enumChoice("Hand", Hand.LEFT)

    /** «Не свапать при еде» — don't swap while the player is using (eating) an item. */
    private val noSwapWhileEating by boolean("NoSwapWhileEating", true)

    /** «Минимальное HP» — health at which a totem is taken (5.0, 0..20, step 0.5). */
    private val minHealth by float("MinHealth", 5f, 0f..20f, "HP")

    /** «Свап назад» — return the displaced item after the totem is no longer needed. */
    private val swapBack by boolean("SwapBack", true)

    /** «Без фейерверков» — don't swap when a firework rocket is in the offhand (offhand mode only). */
    private val withoutFireworks by boolean("WithoutFireworks", false)

    /** «Приоритет обычных» — take unenchanted totems first, enchanted ones last. */
    private val preferUnenchanted by boolean("PreferUnenchanted", false)

    /** «Не брать в кд» — skip totems on a server cooldown (they would not trigger on death). */
    private val skipOnCooldown by boolean("SkipOnCooldown", true)

    /** «Золотые сердца» — count absorption hearts into the health check. */
    private val goldenHearts by boolean("GoldenHearts", true)

    /** «Кристаллы» — take a totem when an end crystal is nearby. */
    private val crystals by boolean("Crystals", true)

    /** «Трезубец» — take a totem when a trident is flying at the player (15 blocks). */
    private val trident by boolean("Trident", true)

    /** «ТНТ» — take a totem when an active TNT is nearby. */
    private val tnt by boolean("Tnt", true)

    /** «Любая дистанция» — ignore the TNT search radius. */
    private val anyRange by boolean("AnyRange", false)

    /** «Радиус ТНТ» — active TNT search radius (6.0, 1..16, step 0.5). */
    private val tntRadius by float("TntRadius", 6f, 1f..16f, "blocks")

    /** «Падение» — take a totem while falling. */
    private val fall by boolean("Fall", false)

    /** «Элитра» — use a separate health threshold while an elytra is equipped. */
    private val elytra by boolean("Elytra", false)

    /** «HP c элитрой» — health threshold with an elytra (10.0, 0..20, step 0.5). */
    private val elytraHealth by float("ElytraHealth", 10f, 0f..20f, "HP")

    /**
     * «Анти-гост» — the ghost-totem guard. See [OffhandSyncTracker] for the vanilla mechanics; the
     * short version is that a container click is predicted locally and a server that ignores it
     * answers nothing, so a totem can be rendered in the offhand that will never pop.
     *
     * Not part of the SystemDLC original — an addition of this fork.
     */
    private object AntiGhost : ToggleableValueGroup(ModuleAutoTotem, "AntiGhost", true) {

        /** Silently hold a hotbar totem server-side while the offhand cannot be trusted. */
        val rescue by boolean("Rescue", true)

        /** How long one rescue selection is enforced before it is re-evaluated. */
        val rescueTicks by int("RescueTicks", 3, 1..20, "ticks")

        /** Keep a spare totem in [parkSlot] so the rescue always has one to select. */
        val park by boolean("Park", true)

        /** Hotbar slot (1..9) the spare totem is parked in. */
        val parkSlot by int("ParkSlot", 9, 1..9)

    }

    init {
        tree(AntiGhost)
    }

    private enum class Hand(override val tag: String) : Tagged {
        /** «Левая» — the offhand (rendered on the left with default settings). */
        LEFT("Left"),

        /** «Правая» — the main hand. */
        RIGHT("Right"),
    }

    /**
     * Yarn inventory order 0..35 (hotbar 0..8, then main inventory), the order every original
     * search loop walks (SphereItems.getIntByBoolean2 / getIntByItemBoolean, AutoTotem.getInt).
     */
    private val searchOrder = Slots.Hotbar + Slots.Inventory

    /** value235 — the slot the totem was taken from, clicked again to swap back. */
    private var swapBackSlot: ItemSlot? = null

    /** value236 — hotbar slot used for a main-hand SWAP click; -1 when the op was an offhand swap. */
    private var swapBackHotbar = -1

    /** value237 — previously selected hotbar slot to restore (main-hand hotbar-select path). */
    private var restoreHotbarSlot = -1

    /** value238 — unenchanted totem count in slots 0..35, recomputed every pass (`update12`). */
    private var unenchantedTotems = 0

    /** `time` — pacing chronometer; reset(0) mirrors the original's `time = 0` (act immediately). */
    private val pace = Chronometer()

    override fun onEnabled() = reset()

    override fun onDisabled() = reset()

    /** `update13` — full state reset (pending clicks die with the schedule, nothing to abort). */
    private fun reset() {
        swapBackSlot = null
        swapBackHotbar = -1
        restoreHotbarSlot = -1
        pace.reset(0)
        releaseRescue()
    }

    /**
     * The original brain: `update8` (client tick head) -> `update12` + `update14`
     * (AutoTotem.java:388-396, 294-308), re-hosted on the sanctioned scheduling event.
     */
    @Suppress("unused")
    private val scheduleHandler = handler<ScheduleInventoryActionEvent> { event ->
        if (player.isDeadOrDying) {
            reset()
            return@handler
        }

        unenchantedTotems = countUnenchantedTotems()

        // The rescue runs ahead of the pacing gate on purpose: a held-slot announce is not a
        // container click, spends no click budget and cannot be desynced away.
        armRescue()

        debugParameter("Totem Rescue") { SilentHotbar.isSlotModifiedBy(this) }
        debugParameter("Totem Offhand Ghosted") { offhandGhosted() }

        // Fresh server truth about the offhand outranks our own pacing: the correction that just
        // landed may be exactly the ghost we were waiting for.
        if (!OffhandSyncTracker.hadRecentServerTruth && !pace.hasAtLeastElapsed(ACTION_DELAY_MS)) {
            return@handler
        }

        if (shouldEquip() && !holdingValidTotem(ignoreRescue = true)) {
            val slot = findTotemSlot()
            if (slot != null) {
                equip(event, slot)
                return@handler
            }
        }

        if (swapBack && shouldSwapBack()) {
            performSwapBack(event)
            return@handler
        }

        parkSpareTotem(event)
    }

    // ------------------------------------------------------------------------------------------
    // Conditions
    // ------------------------------------------------------------------------------------------

    /** `check4` — should a totem be equipped right now. */
    private fun shouldEquip(): Boolean {
        if (fireworkBlocked()) return false
        if (noSwapWhileEating && player.isUsingItem) return false
        return dangerNearby() || healthBelowThreshold()
    }

    /** `check5` — should the displaced item be swapped back. */
    private fun shouldSwapBack(): Boolean {
        if (fireworkBlocked()) return true
        if (dangerNearby()) return false
        return !healthBelowThreshold()
    }

    /**
     * `check9` — offhand mode only: block the swap over a firework rocket, unless Fall is on and
     * the player is already falling more than 5 blocks.
     */
    private fun fireworkBlocked(): Boolean {
        if (hand == Hand.RIGHT) return false
        if (fall && player.fallDistance > 5.0) return false
        return withoutFireworks && player.offhandItem.`is`(Items.FIREWORK_ROCKET)
    }

    /**
     * `check6` — effective health at or below the threshold; the elytra threshold applies while
     * an elytra is EQUIPPED in the chest slot (SphereItems.check, inventory slot 38), not only
     * while gliding.
     */
    private fun healthBelowThreshold(): Boolean {
        val health = player.health + if (goldenHearts) player.absorptionAmount else 0f
        val threshold = if (elytra && ArmorItemSlot.CHEST.itemStack.`is`(Items.ELYTRA)) {
            elytraHealth
        } else {
            minHealth
        }
        return health <= threshold
    }

    /** `check8` — any configured danger source present. */
    private fun dangerNearby(): Boolean {
        if (crystals && hasCrystalNearby()) return true
        if (tnt && hasActiveTntNearby()) return true
        if (trident && hasIncomingTrident()) return true
        return fall && !player.onGround() && !player.isFallFlying && player.fallDistance > 10.0
    }

    /** PearlMath.getBoxByPlayerEntityDouble — bounding box inflated by at most 128 blocks. */
    private fun searchBox(range: Double) = player.boundingBox.inflate(min(range, 128.0))

    /** PearlMath.isWorldPlayerEntityDouble2 — any end crystal within [CRYSTAL_RANGE]. */
    private fun hasCrystalNearby(): Boolean =
        world.getEntitiesOfClass(EndCrystal::class.java, searchBox(CRYSTAL_RANGE)) { true }
            .any { player.distanceTo(it) <= CRYSTAL_RANGE }

    /** PearlMath.isIntWorldDoublePlayerEntity — primed TNT with fuse <= 80 within the radius. */
    private fun hasActiveTntNearby(): Boolean {
        val range = if (anyRange) Double.MAX_VALUE else tntRadius.toDouble()
        return world.getEntitiesOfClass(PrimedTnt::class.java, searchBox(range)) { it.fuse <= TNT_MAX_FUSE }
            .any { player.distanceTo(it) <= range }
    }

    /**
     * PearlMath.isWorldPlayerEntityDouble — a moving trident not owned by the player, within 15
     * blocks, that is practically at the player or heading towards them (velocity direction dot
     * to-player direction > 0.5).
     */
    private fun hasIncomingTrident(): Boolean {
        val tridents = world.getEntitiesOfClass(
            ThrownTrident::class.java,
            searchBox(TRIDENT_RANGE)
        ) { it.owner != player }

        for (thrownTrident in tridents) {
            if (player.distanceTo(thrownTrident) > TRIDENT_RANGE) continue

            val velocity = thrownTrident.deltaMovement
            if (velocity.lengthSqr() < 0.01) continue

            val toPlayer = player.position().subtract(thrownTrident.position())
            if (toPlayer.lengthSqr() < 1.0E-4) return true
            if (velocity.normalize().dot(toPlayer.normalize()) > 0.5) return true
        }

        return false
    }

    // ------------------------------------------------------------------------------------------
    // Totem classification (SphereItems)
    // ------------------------------------------------------------------------------------------

    /** SphereItems.isItemStack6 — a totem of undying. */
    private fun ItemStack.isTotem() = !isEmpty && this.`is`(Items.TOTEM_OF_UNDYING)

    /** SphereItems.isItemStack9 — carries any custom model data. */
    private fun ItemStack.hasCustomModelData(): Boolean {
        val cmd = get(DataComponents.CUSTOM_MODEL_DATA) ?: return false
        return cmd.floats().isNotEmpty() || cmd.strings().isNotEmpty() ||
            cmd.flags().isNotEmpty() || cmd.colors().isNotEmpty()
    }

    /** SphereItems.isItemStack5 — a plain (vanilla) totem without custom model data. */
    private fun ItemStack.isPlainTotem() = isTotem() && !hasCustomModelData()

    /** SphereItems.isItemStack2 — a "sacrificial" talisman totem, usable as death protection. */
    private fun ItemStack.isSacrificialTotem(): Boolean {
        if (!isTotem() || !hasCustomModelData()) return false
        val floats = get(DataComponents.CUSTOM_MODEL_DATA)?.floats() ?: return false
        if (floats.isEmpty()) return false
        return floats.first().toInt() in SACRIFICIAL_CMD_FLOATS
    }

    /** AutoTotem.isItemStack2 — blocked by an active server item cooldown. */
    private fun ItemStack.cooldownBlocked() = skipOnCooldown && player.cooldowns.isOnCooldown(this)

    /**
     * AutoTotem.isItemStack3 — does a held stack count as the totem we want: a totem off
     * cooldown; custom-model totems only when sacrificial; plain totems additionally pass the
     * PreferUnenchanted rule (an enchanted one satisfies only when no unenchanted totems remain).
     */
    private fun ItemStack.isHeldTotemSatisfying(): Boolean {
        if (!isTotem() || cooldownBlocked()) return false
        return if (!isPlainTotem()) {
            isSacrificialTotem()
        } else {
            !preferUnenchanted || getEnchantmentCount() == 0 || unenchantedTotems <= 0
        }
    }

    /**
     * `check3` — a totem the server would actually pop is held right now.
     *
     * Two deviations from the original, both about the ghost problem:
     * - the offhand does not count while [offhandGhosted] — trusting the client there is exactly
     *   the failure this guard exists for;
     * - with [ignoreRescue] the module looks past its own [armRescue] selection.
     *   `player.mainHandItem` follows `SilentHotbar.serversideSlot` (`MixinInventory.java:43-52`
     *   redirects the `Inventory.selected` read inside `getSelectedItem`), so a rescue in progress
     *   would otherwise talk the module out of ever repairing the offhand.
     */
    private fun holdingValidTotem(ignoreRescue: Boolean = false): Boolean {
        val mainHand = if (ignoreRescue && SilentHotbar.isSlotModifiedBy(this)) {
            HotbarItemSlot.mainHandSlots.getOrNull(player.inventory.realSelectedSlot)?.itemStack
                ?: ItemStack.EMPTY
        } else {
            player.mainHandItem
        }

        if (mainHand.isHeldTotemSatisfying()) {
            return true
        }

        if (offhandGhosted()) {
            return false
        }

        return player.offhandItem.isHeldTotemSatisfying()
    }

    /** `update12` — count of unenchanted totem stacks in slots 0..35. */
    private fun countUnenchantedTotems(): Int =
        searchOrder.count { it.itemStack.`is`(Items.TOTEM_OF_UNDYING) && it.itemStack.getEnchantmentCount() == 0 }

    /** SphereItems.getIntByBoolean2 — first plain totem, optionally unenchanted only. */
    private fun findPlainTotemSlot(unenchantedOnly: Boolean, exclude: ItemSlot?): ItemSlot? =
        searchOrder.find { slot ->
            slot !== exclude && slot.itemStack.isPlainTotem() &&
                (!unenchantedOnly || slot.itemStack.getEnchantmentCount() == 0)
        }

    /**
     * `getInt2` + `getInt` — plain totems first (unenchanted before enchanted when the priority
     * is on, SphereItems.getIntByBoolean); a plain totem on cooldown re-routes to the
     * sacrificial-talisman search, which itself skips cooldown-blocked stacks.
     */
    private fun findTotemSlot(exclude: ItemSlot?): ItemSlot? {
        var plain = findPlainTotemSlot(preferUnenchanted, exclude)
        if (plain == null && preferUnenchanted) {
            plain = findPlainTotemSlot(false, exclude)
        }
        if (plain != null && !plain.itemStack.cooldownBlocked()) {
            return plain
        }

        return searchOrder.find { slot ->
            slot !== exclude && slot.itemStack.isSacrificialTotem() && !slot.itemStack.cooldownBlocked()
        }
    }

    /**
     * The same search with the [AntiGhost] reserve held back: the parked totem is the last one this
     * hands out, because it is what [armRescue] selects when the offhand cannot be trusted.
     */
    private fun findTotemSlot(): ItemSlot? {
        val parked = parkedSlot()
        if (parked != null) {
            findTotemSlot(exclude = parked)?.let { return it }
        }

        return findTotemSlot(exclude = null)
    }

    // ------------------------------------------------------------------------------------------
    // Execution
    // ------------------------------------------------------------------------------------------

    /**
     * `setInt2` — equip the totem from [slot].
     * Offhand mode: one SWAP click with button 40 (SphereItems.onInt4 -> clickSlot(slot, 40, SWAP)),
     * recording the source slot for the swap back unless the offhand already held a plain totem
     * (`setInt`). Main-hand mode: select the hotbar slot, or SWAP the inventory slot onto the
     * currently selected hotbar slot.
     */
    private fun equip(event: ScheduleInventoryActionEvent, slot: ItemSlot) {
        if (hand == Hand.LEFT) {
            if (!player.offhandItem.isPlainTotem() && swapBackSlot == null) {
                swapBackSlot = slot
                swapBackHotbar = -1
            }

            event.schedule(
                inventoryConstraints,
                InventoryAction.Click.performSwap(from = slot, to = HotbarItemSlot.OFFHAND)
            )
            pace.reset()
            return
        }

        val selected = player.inventory.selectedSlot
        val hotbarIndex = (slot as? HotbarItemSlot)?.hotbarIndex
        if (hotbarIndex != null) {
            // Totem already sits in the hotbar: plainly select its slot (SphereItems.onInt +
            // syncSelectedSlot). Stand down while another module enforces a SilentHotbar slot —
            // the carried-item announce would carry the enforced slot, not ours.
            if (hotbarIndex != selected && !SilentHotbar.isSlotModified()) {
                if (restoreHotbarSlot == -1) {
                    restoreHotbarSlot = selected
                }
                player.inventory.selectedSlot = hotbarIndex
                interaction.ensureHasSentCarriedItem()
                pace.reset()
            }
        } else {
            if (swapBackSlot == null) {
                swapBackSlot = slot
                swapBackHotbar = selected
            }

            event.schedule(
                inventoryConstraints,
                InventoryAction.Click.performSwap(from = slot, to = HotbarItemSlot(selected))
            )
            pace.reset()
        }
    }

    /**
     * `update11` — restore order matches the original: a pending hotbar re-select first
     * (value237), then the recorded SWAP click repeated to return the displaced item
     * (value235/value236).
     */
    private fun performSwapBack(event: ScheduleInventoryActionEvent) {
        if (restoreHotbarSlot != -1) {
            if (SilentHotbar.isSlotModified()) {
                // Retry once the other module releases the slot.
                return
            }

            val restore = restoreHotbarSlot
            restoreHotbarSlot = -1
            if (restore != player.inventory.selectedSlot) {
                player.inventory.selectedSlot = restore
                interaction.ensureHasSentCarriedItem()
            }
            pace.reset()
            return
        }

        val slot = swapBackSlot ?: return
        val to = if (swapBackHotbar != -1) HotbarItemSlot(swapBackHotbar) else HotbarItemSlot.OFFHAND
        event.schedule(
            inventoryConstraints,
            InventoryAction.Click.performSwap(from = slot, to = to)
        )
        swapBackSlot = null
        swapBackHotbar = -1
        pace.reset()
    }

    // ------------------------------------------------------------------------------------------
    // AntiGhost (mechanics and citations: OffhandSyncTracker)
    // ------------------------------------------------------------------------------------------

    /**
     * The desync-proof totem.
     *
     * `handleSetCarriedItem` applies a hotbar selection unconditionally
     * (`ServerGamePacketListenerImpl.java:1445-1452`): no container id, no state id, no local
     * prediction, so it cannot ghost. And `checkTotemDeathProtection` walks
     * `InteractionHand.values()`, which puts MAIN_HAND before OFF_HAND
     * (`LivingEntity.java:1371-1379`). So while the offhand cannot be trusted, silently holding a
     * hotbar totem server-side is a totem that WILL pop.
     *
     * The cost is deliberate and named: for [AntiGhost.rescueTicks] ticks the server sees the totem
     * as our main-hand item, so an attack landed in that window carries the totem's damage instead
     * of the weapon's, and modules that read `SilentHotbar.serversideSlot` (CrystalAura, AutoAnchor)
     * see no usable item and stand down. That is why [rescueWarranted] is health-based rather than
     * danger-based: [dangerNearby] is true almost permanently in crystal PvP, and arming on it would
     * hold the hotbar selection hostage for the whole fight.
     */
    private fun armRescue() {
        val slot = rescueSlot()
        if (slot == null) {
            releaseRescue()
            return
        }

        SilentHotbar.selectSlotSilently(this, slot, AntiGhost.rescueTicks)
        // Announce it now rather than waiting for MultiPlayerGameMode.tick's own call
        // (`MultiPlayerGameMode.java:298` -> `:311-317`, redirected to the silent slot by
        // `MixinMultiPlayerGameMode.hookCustomSelectedSlot`).
        interaction.ensureHasSentCarriedItem()
    }

    /** Hands the hotbar selection back; a no-op while somebody else owns it. */
    private fun releaseRescue() = SilentHotbar.resetSlot(this)

    /** The hotbar totem the rescue selects: the parked reserve first, then any other. */
    private fun rescueSlot(): HotbarItemSlot? {
        if (!AntiGhost.enabled || !AntiGhost.rescue || hand != Hand.LEFT) {
            return null
        }

        if (!OffhandSyncTracker.isUnconfirmed || !rescueWarranted()) {
            return null
        }

        parkedSlot()?.takeIf { it.itemStack.isHeldTotemSatisfying() }?.let { return it }
        return HotbarItemSlot.mainHandSlots.find { it.itemStack.isHeldTotemSatisfying() }
    }

    /** The narrow window the rescue is for — see [armRescue] for why it is not [dangerNearby]. */
    private fun rescueWarranted(): Boolean = offhandGhosted() || healthBelowThreshold()

    /**
     * The client's offhand is known to be a lie: the click hit one of the three silent-drop
     * branches of `handleContainerClick`, nothing will correct it, and a fresh click is the cure.
     */
    private fun offhandGhosted(): Boolean =
        AntiGhost.enabled && hand == Hand.LEFT && OffhandSyncTracker.isSuspectedDrop

    /**
     * The hotbar slot the spare totem lives in, or `null` when parking is off. [findTotemSlot]
     * holds it back so a single offhand swap cannot eat the reserve the rescue depends on.
     */
    private fun parkedSlot(): HotbarItemSlot? =
        if (AntiGhost.enabled && AntiGhost.park && hand == Hand.LEFT) {
            HotbarItemSlot.mainHandSlots.getOrNull(AntiGhost.parkSlot - 1)
        } else {
            null
        }

    /**
     * Keeps one totem in [AntiGhost.parkSlot] so [rescueSlot] always has something to select.
     * Deliberately conservative: it only ever fills a slot that is EMPTY (it never displaces what
     * the user put there), it stands down as soon as any hotbar slot already holds a usable totem,
     * it only pulls from the main inventory, and it runs only while nothing else is going on — so
     * the reserve is built in calm and verified long before it is needed.
     */
    private fun parkSpareTotem(event: ScheduleInventoryActionEvent) {
        val target = parkedSlot() ?: return
        if (!target.itemStack.isEmpty || swapBackSlot != null || restoreHotbarSlot != -1) {
            return
        }

        if (OffhandSyncTracker.isUnconfirmed || dangerNearby() || healthBelowThreshold()) {
            return
        }

        // A usable totem already sits in the hotbar; the rescue can take that one, no click needed.
        if (HotbarItemSlot.mainHandSlots.any { it.itemStack.isHeldTotemSatisfying() }) {
            return
        }

        val source = Slots.Inventory.find { slot ->
            val stack = slot.itemStack
            (stack.isPlainTotem() || stack.isSacrificialTotem()) && !stack.cooldownBlocked()
        } ?: return

        event.schedule(
            inventoryConstraints,
            InventoryAction.Click.performSwap(from = source, to = target)
        )
        pace.reset()
    }

}
