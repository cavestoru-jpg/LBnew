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

package net.ccbluex.liquidbounce.features.module.modules.combat.testcrystalaura

import net.ccbluex.liquidbounce.event.events.InputHandleEvent
import net.ccbluex.liquidbounce.event.events.PacketEvent
import net.ccbluex.liquidbounce.event.events.RotationUpdateEvent
import net.ccbluex.liquidbounce.event.events.TransferOrigin
import net.ccbluex.liquidbounce.event.events.WorldChangeEvent
import net.ccbluex.liquidbounce.event.events.WorldEntityRemoveEvent
import net.ccbluex.liquidbounce.event.events.WorldRenderEvent
import net.ccbluex.liquidbounce.event.handler
import net.ccbluex.liquidbounce.features.module.ClientModule
import net.ccbluex.liquidbounce.features.module.ModuleCategories
import net.ccbluex.liquidbounce.features.module.modules.combat.testcrystalaura.aim.AuraRotation
import net.ccbluex.liquidbounce.features.module.modules.combat.testcrystalaura.base.BasePlaceSearch
import net.ccbluex.liquidbounce.features.module.modules.combat.testcrystalaura.base.BasePlan
import net.ccbluex.liquidbounce.features.module.modules.combat.testcrystalaura.calc.DamageCalculator
import net.ccbluex.liquidbounce.features.module.modules.combat.testcrystalaura.debug.AuraDebug
import net.ccbluex.liquidbounce.features.module.modules.combat.testcrystalaura.exec.ActionExecutor
import net.ccbluex.liquidbounce.features.module.modules.combat.testcrystalaura.exec.TickPlan
import net.ccbluex.liquidbounce.features.module.modules.combat.testcrystalaura.exec.TickPlanner
import net.ccbluex.liquidbounce.features.module.modules.combat.testcrystalaura.net.PacketIntake
import net.ccbluex.liquidbounce.features.module.modules.combat.testcrystalaura.render.AuraRenderer
import net.ccbluex.liquidbounce.features.module.modules.combat.testcrystalaura.scan.BreakCandidate
import net.ccbluex.liquidbounce.features.module.modules.combat.testcrystalaura.scan.BreakSearch
import net.ccbluex.liquidbounce.features.module.modules.combat.testcrystalaura.scan.PlaceCandidate
import net.ccbluex.liquidbounce.features.module.modules.combat.testcrystalaura.scan.PlaceSearch
import net.ccbluex.liquidbounce.features.module.modules.combat.testcrystalaura.state.CrystalLedger
import net.ccbluex.liquidbounce.features.module.modules.combat.testcrystalaura.world.WorldView
import net.ccbluex.liquidbounce.utils.aiming.data.Rotation
import net.ccbluex.liquidbounce.utils.client.Chronometer
import net.ccbluex.liquidbounce.utils.client.SilentHotbar
import net.ccbluex.liquidbounce.utils.combat.TargetPriority
import net.ccbluex.liquidbounce.utils.combat.TargetTracker
import net.ccbluex.liquidbounce.utils.entity.ping
import net.ccbluex.liquidbounce.utils.inventory.HotbarItemSlot
import net.ccbluex.liquidbounce.utils.inventory.Slots
import net.minecraft.client.multiplayer.ClientLevel
import net.minecraft.network.protocol.Packet
import net.minecraft.network.protocol.game.ServerboundAttackPacket
import net.minecraft.network.protocol.game.ServerboundPlayerActionPacket
import net.minecraft.network.protocol.game.ServerboundUseItemOnPacket
import net.minecraft.network.protocol.game.ServerboundUseItemPacket
import net.minecraft.world.entity.Entity
import net.minecraft.world.entity.boss.enderdragon.EndCrystal
import net.minecraft.world.item.Items
import java.lang.ref.WeakReference
import java.util.Locale

/**
 * TestCrystalAura - places end crystals next to a target and attacks them, driven by an exact client-side replica
 * of the 26.1.2 explosion damage model (original module; not derived from the existing crystal modules).
 *
 * ### Design
 * One PLAN step per client tick and one EXECUTE step per client tick, at the two positions vanilla itself decides
 * and clicks:
 * - PLAN at tick HEAD (`RotationUpdateEvent`, fired by `RotationManager`'s `GameTickEvent` handler right before
 *   `RotationManager.update()`, `RotationManager.kt:317-322`; `GameTickEvent` is the HEAD of `Minecraft.tick`,
 *   `MixinMinecraft.java:291`): drain the packets queued by the netty thread into the [CrystalLedger], capture
 *   a [WorldView], run `BreakSearch` / `PlaceSearch` / `BasePlaceSearch`, let the [TickPlanner] decide against the
 *   rotation on the wire, switch the hotbar slot when a use runs this tick, and file the rotation request.
 * - EXECUTE at the RETURN of `Minecraft.handleKeybinds` (`InputHandleEvent`, `MixinMinecraft.java:333`), where
 *   vanilla has just processed the player's own clicks (`Minecraft.java:2050-2056`): the [ActionExecutor]
 *   re-verifies and sends. Between the two, `gameMode.tick()` has emitted
 *   the carried-item change for the slot chosen in PLAN (`MultiPlayerGameMode.tick`, `MultiPlayerGameMode.java:
 *   297-298` → `ensureHasSentCarriedItem`, `:311-317`, which reads `SilentHotbar.serversideSlot` through
 *   `MixinMultiPlayerGameMode.hookCustomSelectedSlot`), exactly where a real slot change appears on the wire.
 *   `SilentHotbar`'s own expiry handler runs at priority 1001, before `RotationManager`'s 1000
 *   (`EventHookRegistry`: descending priority), so a slot selected in PLAN is never reset in the same tick.
 * - After EXECUTE the tick continues with `level.tickEntities()` → `LocalPlayer.tick` → ONE movement packet
 *   carrying the rotation `RotationManager.update()` computed in PLAN, then `ServerboundClientTickEndPacket`
 *   (`Minecraft.java:1823-1927`). Actions are therefore always judged against the rotation the server already has
 *   (`RotationManager.actualServerRotation`, "the wire"); a rotation requested in PLAN reaches the server one tick
 *   before the action that needs it.
 *
 * ### Packet sequences produced (one tick each; `[SCI]` SetCarriedItem, `[ATK]` Attack, `[SW]` Swing,
 * `[UIO]` UseItemOn, `[UI]` UseItem, `[MOVE]` MovePlayer, `[TE]` ClientTickEnd; `m` / `o` = main / off hand)
 * - attack:                            `[ATK][SW][MOVE][TE]`
 * - place, crystal already held:       `[UIO][SW][MOVE][TE]`
 * - place after a slot switch:         `[SCI][UIO][SW][MOVE][TE]` (SCI from `gameMode.tick()`)
 * - place from the offhand:            `[UIO m][UIO o][SW o][MOVE][TE]`, with a plain item in the main hand
 *                                      `[UIO m][UI m][UIO o][SW o][MOVE][TE]` (`Minecraft.startUseItem:1743-1800`)
 * - attack + place in one tick:        `[SCI]?[ATK][SW][UIO][SW][MOVE][TE]` - the ONE known multi-action: a real
 *                                      client produces it only with both buttons clicked in the same tick, in this
 *                                      order (`Minecraft.handleKeybinds`, attack clicks before use clicks)
 * - IdPredict phantom attack:          `[ATK id][SW][MOVE][TE]` for an id whose spawn packet is still in flight
 * - base placement (obsidian):         `[SCI]?[UIO][SW][MOVE][TE]`
 * - silent swap back:                  `[SCI back][MOVE][TE]` on the first tick without a use (SwapBack = 0), sent
 *                                      by `gameMode.tick()` after `SilentHotbar` expired the selection
 * - the rotation request lands in the `[MOVE]` of the PLAN tick; every placement / attack that needed it is sent in
 *   the following tick, so no tick carries a rotation change and an action that depends on it.
 *
 * ### Manual swing (recorded decision)
 * When the client-side `EndCrystalItem.useOn` fails only because a crystal we attacked this tick (or expect to be
 * chain-removed) still exists client-side, the `UseItemOn` packet has already gone out and the server places the
 * crystal; the hand is then swung manually so the sequence equals a legit client whose removal packet had arrived
 * (`ActionExecutor`).
 *
 * ### Bookkeeping
 * Incoming packets are queued on the netty thread ([PacketIntake]) and drained in PLAN, right after the ledger
 * advanced its clock so the drained packets carry the current tick; entity removals are also taken from
 * `WorldEntityRemoveEvent`. All state belongs to exactly one [ClientLevel]: PLAN compares `mc.level` by identity
 * against a weakly held reference and resets on a mismatch ([guardLevel]) - the `WorldChangeEvent` handler alone
 * cannot carry that, it is `running`-gated and misses both the disconnect and the login. Timeouts: attacks retry
 * after `RetryTicks` (0 = ping + 2 ticks), pending placements expire after ping + 1 ticks, predictions extrapolate
 * targets by `Predict` (AUTO: place `round(1.5 * ping) + 1`, break `round(0.5 * ping)` ticks).
 *
 * ### When PLAN idles or EXECUTE holds back
 * - A screen or overlay makes vanilla skip `handleKeybinds` entirely (`Minecraft.java:1863-1869`) and with it the
 *   EXECUTE step, so nothing planned could ever be clicked: PLAN drops the plan, gives the silent slot back and
 *   requests no rotation while one is open.
 * - `InputHandleEvent` fires at the RETURN of `handleKeybinds`, i.e. after vanilla ran its own attack loop, use
 *   loop and `continueAttack` (`Minecraft.java:2041-2073`). When the player used an item or dug a block in the same
 *   tick, appending our click behind theirs would produce an order no vanilla client emits, so the offending action
 *   is suppressed for that tick ([executeTick]).
 */
@Suppress("TooManyFunctions")
object ModuleTestCrystalAura : ClientModule("TestCrystalAura", ModuleCategories.COMBAT) {

    val place = tree(PlaceSettings())
    val brk = tree(BreakSettings())
    val rotation = tree(RotationSettings())
    val basePlace = tree(BasePlaceSettings(this))

    /** Maximum distance of a tracked target (registered here, read by the tracker). */
    private val targetRange = float("TargetRange", 10f, 1f..16f)
    val targetTracker = tree(TargetTracker(TargetPriority.HEALTH, range = targetRange))

    val render = tree(RenderSettings())
    val debug by boolean("Debug", false)

    /** LookThrough filters for the pick rays (`PlaceSettings.lookThrough`). */
    private val ignoreNone: (Entity) -> Boolean = { false }
    private val ignoreCrystals: (Entity) -> Boolean = { it is EndCrystal }
    private val ignoreAll: (Entity) -> Boolean = { true }

    private val intake = PacketIntake()
    private val ledger = CrystalLedger()
    private val breakChrono = Chronometer(0)
    private val placeChrono = Chronometer(0)
    private val planner = TickPlanner(place, brk, rotation, basePlace)
    private val executor = ActionExecutor(place, brk, basePlace)

    /** Client ticks since the last reset (the ledger's clock). */
    private var tick = 0

    /** Plan of the current tick, consumed by [executeTick]; [shown] keeps the last plan for rendering. */
    private var plan: TickPlan? = null
    private var shown: TickPlan? = null
    private var lastView: WorldView? = null
    private var breakSearch: BreakSearch? = null
    private var rayIgnore: (Entity) -> Boolean = ignoreNone

    /** Ticks of the most recent attacks (ring buffer) for [tag]. */
    private val attackTicks = IntArray(ATTACK_RING) { Int.MIN_VALUE }
    private var attackCursor = 0

    /** The level the current state belongs to; weak, so a level we saw is never kept alive by us ([guardLevel]). */
    private var levelRef: WeakReference<ClientLevel>? = null

    /** Foreign click packets seen in this tick, reset in PLAN and read in EXECUTE ([observeOutgoing]). */
    private var foreignUseSeen = false
    private var foreignDigSeen = false

    /**
     * Every `ServerboundAttackPacket` seen at the HEAD of `Connection.send` (`MixinConnection.java:52-54`), ours
     * included; [executeTick] brackets `ActionExecutor.execute` with it.
     */
    private var attackPackets = 0

    /** Hotbar slot to give back after a [SwitchMode.NORMAL] switch, and the slot we forced ([restoreNormalSlot]). */
    private var restoreSlot: Int? = null
    private var forcedSlot: Int? = null

    /** Crystals still present client-side but gone (or about to be) server-side; only those may be placed over. */
    private val columnIgnore: (Entity) -> Boolean = { entity ->
        entity is EndCrystal && (ledger.isAttacked(entity.id) || ledger.isExpectedRemoved(entity.id))
    }

    /** Attacks in the last [TAG_WINDOW_TICKS] ticks, i.e. per second. */
    override val tag: String?
        get() = if (running) String.format(Locale.ROOT, "%.1f/s", recentAttacks().toFloat()) else null

    @Suppress("unused")
    private val packetHandler = handler<PacketEvent> { event ->
        if (event.origin == TransferOrigin.INCOMING) {
            intake.offer(event.packet)
        } else {
            observeOutgoing(event.packet)
        }
    }

    @Suppress("unused")
    private val entityRemoveHandler = handler<WorldEntityRemoveEvent> { event ->
        ledger.onRemoved(event.entity.id)
    }

    @Suppress("unused")
    private val worldChangeHandler = handler<WorldChangeEvent> {
        resetState()
    }

    @Suppress("unused")
    private val planHandler = handler<RotationUpdateEvent> {
        planTick()
    }

    @Suppress("unused")
    private val executeHandler = handler<InputHandleEvent> {
        executeTick()
    }

    @Suppress("unused")
    private val renderHandler = handler<WorldRenderEvent> { event ->
        val current = shown
        AuraRenderer.render(event, current?.placePos, current?.basePos, current?.attackBox, render)
    }

    override fun onEnabled() {
        resetState()
        super.onEnabled()
    }

    override fun onDisabled() {
        resetState()
        SilentHotbar.resetSlot(this)
        super.onDisabled()
    }

    /** The PLAN step (class KDoc). */
    private fun planTick() {
        guardLevel()
        tick++
        val pingTicks = Math.round(player.ping / MS_PER_TICK).toInt()
        val attackTimeout = if (brk.retryTicks > 0) brk.retryTicks else pingTicks + ATTACK_TIMEOUT_EXTRA
        // The ledger stamps everything with its own clock, so it has to advance BEFORE the drain, or the drained
        // packets are dated one tick early and every timeout they touch is one tick short (`PacketIntake.drainInto`).
        ledger.onTickStart(tick, attackTimeout, pingTicks + PLACE_TIMEOUT_EXTRA)
        intake.drainInto(ledger, player.id)
        foreignUseSeen = false
        foreignDigSeen = false

        if (mc.screen != null || mc.overlay != null) {
            pauseForScreen()
            return
        }

        val view = captureView(pingTicks)
        lastView = view
        if (view.targets.isEmpty()) {
            plan = null
            shown = null
            restoreNormalSlot()
            return
        }

        val ignore = rayIgnoreFor(place.lookThrough)
        rayIgnore = ignore
        val searches = searchTick(view)
        val decided = planner.decide(
            view = view,
            ledger = ledger,
            breakBest = searches.breakBest,
            placeBest = searches.placeBest,
            basePlan = searches.basePlan,
            wire = searches.wire,
            canAttack = breakChrono.hasAtLeastElapsed(brk.delay.toLong()),
            canUse = placeChrono.hasAtLeastElapsed(place.delay.toLong()),
            crystalSlot = crystalSlot(),
            obsidianSlot = Slots.Hotbar.findSlot(Items.OBSIDIAN),
            rayIgnore = ignore,
        )
        plan = decided
        shown = decided
        selectSlot(decided)
        requestRotation(decided, searches.breakBest)
        debugPlan(decided)
    }

    /**
     * `WorldView.capture` with the prediction and latency inputs of this tick. `AssumeResistance` is a 1-based
     * setting (0 = assume none) while the capture takes an amplifier, so it is passed one lower: 0 becomes `-1`
     * ("no effect"), 1 becomes amplifier 0 (Resistance I).
     */
    private fun captureView(pingTicks: Int): WorldView = WorldView.capture(
        tick = tick,
        targets = targetTracker.targets(),
        ledger = ledger,
        placePredictTicks = placePredictTicks(pingTicks),
        breakPredictTicks = breakPredictTicks(pingTicks),
        latencyTicks = pingTicks,
        assumeResistance = place.assumeResistance - 1,
    )

    /**
     * Resets everything when `mc.level` is no longer the level the state was built on. The `WorldChangeEvent`
     * handler cannot carry this alone: it is `running`-gated (`EventManager.kt:347` ->
     * `ClientModule.kt:80-81` -> `inGame`, which needs both a level and a player), while `WorldChangeEvent` is
     * fired at the HEAD of `updateLevelInEngines` (`MixinMinecraft.java:407-410`) - which `Minecraft.disconnect`
     * reaches only after nulling `level` (`Minecraft.java:2235` before `:2251`) and which
     * `ClientPacketListener.handleLogin` reaches through `setLevel` before assigning the player
     * (`ClientPacketListener.java:527` before `:529`). Both times `inGame` is false and the handler is skipped, so
     * stale `CrystalLedger` ids would leak into a server whose entity ids restart at 0.
     */
    private fun guardLevel() {
        val level = mc.level
        if (levelRef?.get() !== level) {
            resetState()
            levelRef = level?.let(::WeakReference)
        }
    }

    /**
     * A screen or overlay makes vanilla skip `handleKeybinds` (`Minecraft.java:1863-1869`) and with it EXECUTE, so
     * a plan made now could never be clicked. Drop it and give the hand back instead of rotating the player
     * server-side and holding a slot for a whole inventory session.
     */
    private fun pauseForScreen() {
        plan = null
        shown = null
        restoreNormalSlot()
        SilentHotbar.resetSlot(this)
    }

    /**
     * The end crystal slot. A HOTBAR slot beats the offhand: with any other item in the main hand vanilla's hand
     * loop consumes the use with that item first, so `ActionExecutor` rejects the offhand placement outright, while
     * a hotbar crystal is one `SetCarriedItem` away. `Slots.OffhandWithHotbar` cannot express that - `OFFHAND` is
     * the first enum constant (`utils/inventory/ItemSlot.kt:165-174`) and `findSlot` takes the first match
     * (`utils/inventory/Slots.kt:62-64`). With [SwitchMode.NONE] no switch may happen, so only the slot the server
     * already holds - or the offhand, which needs none - can actually be used.
     */
    private fun crystalSlot(): HotbarItemSlot? {
        val hotbar = Slots.Hotbar.findSlot(Items.END_CRYSTAL)
        val offhand = HotbarItemSlot.OFFHAND.takeIf { it.itemStack.`is`(Items.END_CRYSTAL) }
        if (place.switchMode != SwitchMode.NONE) {
            return hotbar ?: offhand
        }

        val held = hotbar?.takeIf { it.hotbarIndex == SilentHotbar.serversideSlot }
        return held ?: offhand ?: hotbar
    }

    /**
     * Records the click packets of this tick. No self-filter is needed: the module's own sends all happen in
     * [executeTick], which reads the flags before it sends anything, and PLAN clears them again at the head of the
     * next tick. Attacks are counted rather than flagged - [executeTick] brackets `ActionExecutor.execute` with the
     * counter to tell a real attack from one another module cancelled through `AttackEntityEvent`.
     */
    private fun observeOutgoing(packet: Packet<*>) {
        when (packet) {
            is ServerboundUseItemOnPacket, is ServerboundUseItemPacket -> foreignUseSeen = true
            is ServerboundAttackPacket -> attackPackets++
            is ServerboundPlayerActionPacket -> if (isDigAction(packet.action)) foreignDigSeen = true
            else -> {}
        }
    }

    /**
     * Only the three dig actions belong to vanilla's attack loop. `SWAP_ITEM_WITH_OFFHAND` and `DROP_ITEM` /
     * `DROP_ALL_ITEMS` are sent BEFORE the click loops (`Minecraft.java:2015-2025`) and `RELEASE_USE_ITEM` comes
     * from `releaseUsingItem`, so none of them says anything about the order of the clicks
     * (`ServerboundPlayerActionPacket.java:69-77`).
     */
    private fun isDigAction(action: ServerboundPlayerActionPacket.Action): Boolean = when (action) {
        ServerboundPlayerActionPacket.Action.START_DESTROY_BLOCK,
        ServerboundPlayerActionPacket.Action.STOP_DESTROY_BLOCK,
        ServerboundPlayerActionPacket.Action.ABORT_DESTROY_BLOCK -> true
        else -> false
    }

    private fun placePredictTicks(pingTicks: Int): Int = when (place.predict) {
        PredictMode.OFF -> 0
        PredictMode.AUTO -> Math.round(PLACE_PREDICT_FACTOR * pingTicks).toInt() + 1
        PredictMode.FIXED -> place.predictTicks
    }

    private fun breakPredictTicks(pingTicks: Int): Int = when (place.predict) {
        PredictMode.OFF -> 0
        PredictMode.AUTO -> Math.round(BREAK_PREDICT_FACTOR * pingTicks).toInt()
        PredictMode.FIXED -> place.predictTicks
    }

    /** Runs the three searches; the column filter goes to the placement searches, the LookThrough filter to rays. */
    private fun searchTick(view: WorldView): Searches {
        val calc = DamageCalculator(brk.iFrames == IFrameMode.RESPECT)
        val breaks = BreakSearch(view, calc, place, brk, ledger)
        breakSearch = breaks
        val breakBest = breaks.best()
        val placeSearch = PlaceSearch(view, calc, place, ledger, columnIgnore)
        val placeBest = placeSearch.best()
        val wire = AuraRotation.wire
        val basePlan = if (basePlace.running) {
            val slack = AuraRotation.slackDegrees(rotation)
            BasePlaceSearch(view, placeSearch, basePlace, columnIgnore, wire, slack).best(placeBest)
        } else {
            null
        }
        return Searches(breakBest, placeBest, basePlan, wire)
    }

    /**
     * Brings the item of a use that runs THIS tick into the hand now, so `gameMode.tick()` emits the single
     * `SetCarriedItem` at its vanilla position (class KDoc). The offhand needs no switch. When no use is planned
     * any more, a [SwitchMode.NORMAL] switch is handed back ([restoreNormalSlot]).
     */
    private fun selectSlot(plan: TickPlan) {
        if (!plan.useNow) {
            restoreNormalSlot()
            return
        }
        val index = plan.slot?.hotbarIndex ?: return

        when (place.switchMode) {
            SwitchMode.SILENT -> SilentHotbar.selectSlotSilently(this, index, place.swapBack)
            SwitchMode.NORMAL -> normalSwitch(index)
            SwitchMode.NONE -> {}
        }
    }

    /**
     * The vanilla-visible switch: remembers the slot the player had before the FIRST switch (a later switch keeps
     * that original) and writes the field only when it differs.
     */
    private fun normalSwitch(index: Int) {
        val inventory = player.inventory
        val selected = inventory.selectedSlot
        dropRestoreIfPlayerMoved(selected)
        if (selected == index) return

        if (restoreSlot == null) {
            restoreSlot = selected
        }
        inventory.selectedSlot = index
        forcedSlot = index
    }

    /**
     * Gives a [SwitchMode.NORMAL] switch back. Nothing anywhere else restores `Inventory.selected`, so without this
     * the module would leave the player on the crystal slot for good.
     */
    private fun restoreNormalSlot() {
        val inventory = mc.player?.inventory ?: return
        val selected = inventory.selectedSlot
        dropRestoreIfPlayerMoved(selected)
        val target = restoreSlot ?: return

        restoreSlot = null
        forcedSlot = null
        if (selected != target) {
            inventory.selectedSlot = target
        }
    }

    /** Never fight the player: once their own selection left the slot we forced, the pending restore is void. */
    private fun dropRestoreIfPlayerMoved(selected: Int) {
        if (restoreSlot != null && selected != forcedSlot) {
            restoreSlot = null
            forcedSlot = null
        }
    }

    /**
     * Requests the plan's look point (with the victim as the reset-detection entity, see `AuraRotation`), or keeps
     * the current wire rotation alive while a cycle is in progress, or lets the rotation return otherwise.
     */
    private fun requestRotation(plan: TickPlan, breakBest: BreakCandidate?) {
        val look = plan.look
        if (look != null) {
            val entity = plan.place?.target?.entity ?: plan.attack?.target?.entity
            AuraRotation.request(this, look.rotation, entity, rotation)
        } else if (plan.executableNow || ledger.pendingPlacement() != null || breakBest != null) {
            AuraRotation.hold(this, rotation)
        }
    }

    private fun debugPlan(plan: TickPlan) {
        AuraDebug.log(this, debug) { plan.describe() }
        if (!debug) return

        plan.attack?.let { AuraDebug.crossCheck(this, true, it.center, it.target, it.damage, forBreak = true) }
        plan.place?.let { AuraDebug.crossCheck(this, true, it.center, it.target, it.damage, forBreak = false) }
    }

    /** The EXECUTE step (class KDoc); a plan is executed at most once. */
    private fun executeTick() {
        val current = plan ?: return
        plan = null
        val view = lastView
        val breaks = breakSearch
        if (!current.executableNow || view == null || breaks == null) return

        // Vanilla emits all attacks, then all uses, then `continueAttack` (`Minecraft.java:2041-2073`), and we are
        // behind all of them. So an attack may not follow a foreign use or dig, and a use may not follow a dig.
        val allowAttack = !foreignUseSeen && !foreignDigSeen
        val allowUse = !foreignDigSeen
        val attacksBefore = attackPackets
        val report = executor.execute(current, view, ledger, breaks, rayIgnore, allowAttack, allowUse)
        // `attackEntity` silently sends nothing when another module cancels `AttackEntityEvent`
        // (`utils/combat/CombatExtensions.kt:255-258`), yet the report still claims the attack; only the packet
        // counter can tell. The ledger's own mark needs no undo - it self-heals through the attack timeout.
        val cancelled = report.attacked && attackPackets == attacksBefore
        if (report.attacked && !cancelled) {
            breakChrono.reset()
            recordAttack()
        }
        if (report.placed || report.basePlaced) {
            placeChrono.reset()
        }
        AuraDebug.log(this, debug) {
            if (cancelled) "$report | attack cancelled by another module (AttackEntityEvent)" else report.toString()
        }
    }

    private fun recordAttack() {
        attackTicks[attackCursor] = tick
        attackCursor = (attackCursor + 1) % ATTACK_RING
    }

    private fun recentAttacks(): Int {
        var count = 0
        for (stamp in attackTicks) {
            if (tick - stamp in 0 until TAG_WINDOW_TICKS) count++
        }
        return count
    }

    /**
     * Forgets everything, hands a [SwitchMode.NORMAL] switch back and clears [AuraRotation]'s cached entity. The
     * chronometers are set to 0 (not "now") so the first action after a reset is immediate
     * (`Chronometer.reset(lastUpdate)`, `Chronometer.kt:35-37`).
     */
    private fun resetState() {
        restoreNormalSlot()
        ledger.reset()
        intake.reset()
        plan = null
        shown = null
        lastView = null
        breakSearch = null
        rayIgnore = ignoreNone
        tick = 0
        attackTicks.fill(Int.MIN_VALUE)
        attackCursor = 0
        foreignUseSeen = false
        foreignDigSeen = false
        breakChrono.reset(0)
        placeChrono.reset(0)
        AuraRotation.reset()
        AuraDebug.reset()
    }

    private fun rayIgnoreFor(mode: LookThrough): (Entity) -> Boolean = when (mode) {
        LookThrough.OFF -> ignoreNone
        LookThrough.CRYSTALS -> ignoreCrystals
        LookThrough.ALL -> ignoreAll
    }

    /** Results of one tick's searches plus the wire rotation they were made against. */
    private class Searches(
        val breakBest: BreakCandidate?,
        val placeBest: PlaceCandidate?,
        val basePlan: BasePlan?,
        val wire: Rotation,
    )

    private const val MS_PER_TICK = 50.0
    private const val ATTACK_TIMEOUT_EXTRA = 2
    private const val PLACE_TIMEOUT_EXTRA = 1
    private const val PLACE_PREDICT_FACTOR = 1.5
    private const val BREAK_PREDICT_FACTOR = 0.5
    private const val TAG_WINDOW_TICKS = 20
    private const val ATTACK_RING = 32
}
