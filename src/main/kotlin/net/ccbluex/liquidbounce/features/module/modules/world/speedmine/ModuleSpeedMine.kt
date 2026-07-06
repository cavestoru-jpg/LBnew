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
package net.ccbluex.liquidbounce.features.module.modules.world.speedmine

import net.ccbluex.liquidbounce.config.types.list.Tagged
import net.ccbluex.liquidbounce.event.events.BlockAttackEvent
import net.ccbluex.liquidbounce.event.events.BlockShapeEvent
import net.ccbluex.liquidbounce.event.events.GameTickEvent
import net.ccbluex.liquidbounce.event.events.PacketEvent
import net.ccbluex.liquidbounce.event.events.TransferOrigin
import net.ccbluex.liquidbounce.event.events.WorldChangeEvent
import net.ccbluex.liquidbounce.event.events.WorldRenderEvent
import net.ccbluex.liquidbounce.event.handler
import net.ccbluex.liquidbounce.features.module.ClientModule
import net.ccbluex.liquidbounce.features.module.ModuleCategories
import net.ccbluex.liquidbounce.features.module.modules.combat.ModuleAutoCrystal
import net.ccbluex.liquidbounce.features.module.modules.render.ModuleFreeCam
import net.ccbluex.liquidbounce.render.drawBox
import net.ccbluex.liquidbounce.render.engine.type.Color4b
import net.ccbluex.liquidbounce.render.renderEnvironmentForWorld
import net.ccbluex.liquidbounce.render.withPositionRelativeToCamera
import net.ccbluex.liquidbounce.utils.aiming.RotationManager
import net.ccbluex.liquidbounce.utils.aiming.RotationsValueGroup
import net.ccbluex.liquidbounce.utils.aiming.data.Rotation
import net.ccbluex.liquidbounce.utils.block.SwingMode
import net.ccbluex.liquidbounce.utils.block.doPlacement
import net.ccbluex.liquidbounce.utils.client.RestrictedSingleUseAction
import net.ccbluex.liquidbounce.utils.client.SilentHotbar
import net.ccbluex.liquidbounce.utils.collection.blockSortedSetOf
import net.ccbluex.liquidbounce.utils.inventory.HotbarItemSlot
import net.ccbluex.liquidbounce.utils.inventory.InventoryAction
import net.ccbluex.liquidbounce.utils.inventory.InventoryItemSlot
import net.ccbluex.liquidbounce.utils.inventory.ItemSlot
import net.ccbluex.liquidbounce.utils.inventory.Slots
import net.ccbluex.liquidbounce.utils.inventory.findBestToolToMineBlock
import net.ccbluex.liquidbounce.utils.item.getEnchantment
import net.ccbluex.liquidbounce.utils.kotlin.Priority
import net.ccbluex.liquidbounce.utils.network.sendHeldItemChange
import net.ccbluex.liquidbounce.utils.raytracing.raytraceBlock
import net.minecraft.core.BlockPos
import net.minecraft.core.Direction
import net.minecraft.network.protocol.game.ClientboundBlockUpdatePacket
import net.minecraft.network.protocol.game.ServerboundPlayerActionPacket
import net.minecraft.network.protocol.game.ServerboundSetCarriedItemPacket
import net.minecraft.network.protocol.game.ServerboundSwingPacket
import net.minecraft.world.InteractionHand
import net.minecraft.world.effect.MobEffects
import net.minecraft.world.entity.ai.attributes.Attributes
import net.minecraft.world.item.BlockItem
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.enchantment.Enchantments
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.level.block.state.BlockState
import net.minecraft.world.phys.AABB
import net.minecraft.world.phys.BlockHitResult
import net.minecraft.world.phys.Vec3
import net.minecraft.world.phys.shapes.Shapes
import java.util.LinkedList
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.pow

/**
 * SpeedMine module
 *
 * Breaks the block you are mining faster than vanilla allows. Ported from the hellhit client's
 * `SpeedMine`, rebuilt on LiquidBounce's API with full support for double-mine, Grim/NCP air
 * rebreak, replace, on-eating bypass and ignore-block exposure for other modules.
 */
@Suppress("TooManyFunctions", "LargeClass")
object ModuleSpeedMine : ClientModule("SpeedMine", ModuleCategories.WORLD) {

    private val defaultPlaceBlocks = blockSortedSetOf(
        Blocks.COBWEB, Blocks.LADDER, Blocks.VINE, Blocks.GLOW_LICHEN, Blocks.OAK_BUTTON, Blocks.STONE_BUTTON
    )

    private val mode by enumChoice("Mode", Mode.PACKET)

    // Packet-mode behavior
    private val timing by enumChoice("Timing", Timing.SEQUENTIAL)
    private val rebreak by enumChoice("Rebreak", Rebreak.OFF)
    private val awaitAutoCrystal by boolean("AwaitAutoCrystal", true)
    private val instantAsync by boolean("InstantAsync", true)
    private val doubleMine by boolean("DoubleMine", false)
    private val doubleMinePacketOrder by enumChoice("DoubleMinePacketOrder", DoubleMinePacketOrder.NEW)
    private val startMode by enumChoice("StartMode", StartMode.ABORT)
    private val factor by float("Factor", 1f, 0.5f..3f)
    private val rotate by boolean("Rotate", true)
    private val await by boolean("Await", true)
    private val phase by boolean("Phase", true)
    private val resetOnSwitch by boolean("ResetOnSwitch", true)
    private val retryDelay by int("RetryDelay", 500, 0..2000, "ms")
    private val pauseEat by enumChoice("OnEating", OnEating.NONE)

    // Tool switching
    private val switchTool by boolean("SwitchTool", true)
    private val inventoryTool by boolean("InventoryTool", true)
    private val switchMode by enumChoice("SwitchMode", SwitchMode.Silent)
    private val swapTiming by enumChoice("SwapTiming", SwapTiming.ONCE)
    private val swapDelay by boolean("SwapDelay", false)
    private val durabilityThreshold by int("DurabilityThreshold", 4, 0..20)
    private val autoCrystalIntegration by boolean("AutoCrystalIntegration", true)

    // Block replacement
    private val replace by boolean("Replace", false)
    private val replaceBlocks by blocks("ReplaceBlocks", defaultPlaceBlocks)

    // Damage mode
    private val speed by float("Speed", 0.5f, 0f..1f)

    // Render
    private val render by boolean("Render", true)
    private val renderMode by enumChoice("RenderMode", RenderMode.SHRINK)
    private val startColor by color("StartColor", Color4b(255, 0, 0, 120))
    private val endColor by color("EndColor", Color4b(47, 255, 0, 120))

    private val rotations = tree(RotationsValueGroup(this))

    /** Currently tracked mining actions. Up to two when [doubleMine] is enabled. */
    private val actions = LinkedList<MineAction>()
    private var swappedTool: InventoryItemSlot? = null

    /** Last block the player actually clicked, used by double-mine eviction logic. */
    private var lastClickedBlock: BlockPos? = null

    /** Last block successfully broken (for getIgnoreBlocks fallback). */
    private var lastBreakedBlock: BlockPos? = null
    private var lastBreakTime = 0L

    /** Prevents other code from swapping the hotbar while a break is in-flight. */
    var hotBarLock = AtomicBoolean(false)

    /** Positions recently sent a break for (await/phase): pos -> time. */
    private val unconfirmedBreaks = ConcurrentHashMap<BlockPos, Long>()

    /** Block positions explicitly asked to stop mining. */
    private val stopRequests = mutableSetOf<BlockPos>()

    /** Tick-deferred tasks: (ticks remaining, action). Replaces hellhit's TaskScheduler. */
    private val scheduled = mutableListOf<Pair<Int, () -> Unit>>()

    /** Lock for the tick-deferred [scheduled] list, which is written from the packet handler thread. */
    private val scheduledLock = Any()

    override fun onDisabled() = reset(ResetReason.TOGGLE)

    override fun onEnabled() = reset(ResetReason.TOGGLE)

    private fun reset(reason: ResetReason = ResetReason.TOGGLE) {
        actions.forEach { it.reset(reason) }
        actions.clear()
        lastBreakedBlock = null
        lastClickedBlock = null
        hotBarLock.set(false)
        swappedTool = null
        synchronized(scheduledLock) {
            scheduled.clear()
        }
        unconfirmedBreaks.clear()
        SilentHotbar.resetSlot(this)
    }

    private fun schedule(delay: Int, task: () -> Unit) {
        synchronized(scheduledLock) {
            scheduled.add(delay.coerceAtLeast(0) to task)
        }
    }

    private fun processScheduled() {
        val run = ArrayList<() -> Unit>()
        synchronized(scheduledLock) {
            val it = scheduled.listIterator()
            while (it.hasNext()) {
                val (delay, task) = it.next()
                if (delay <= 0) {
                    run.add(task)
                    it.remove()
                } else {
                    it.set((delay - 1) to task)
                }
            }
        }
        run.forEach { it() }
    }

    @Suppress("unused")
    private val worldChangeHandler = handler<WorldChangeEvent> { reset(ResetReason.TOGGLE) }

    @Suppress("unused", "ReturnCount")
    private val tickHandler = handler<GameTickEvent> {
        processScheduled()

        val iterator = unconfirmedBreaks.iterator()
        while (iterator.hasNext()) {
            val next = iterator.next()
            if (System.currentTimeMillis() - next.value > 500 || world.isEmptyBlock(next.key)) {
                iterator.remove()
            }
        }

        if (player.abilities.instabuild) {
            return@handler
        }

        // Damage mode: push the vanilla progress (FastBreak-style)
        if (mode == Mode.DAMAGE) {
            interaction.destroyDelay = 0
            if (interaction.destroyProgress > 0f && interaction.destroyProgress < speed) {
                interaction.destroyProgress = speed
            }
            return@handler
        }

        // Eating handling
        if (player.isUsingItem && pauseEat == OnEating.PAUSE) {
            return@handler
        }
        if (player.isUsingItem && pauseEat == OnEating.RESET) {
            reset(ResetReason.EATING)
            return@handler
        }

        stopRequests.forEach { requested ->
            actions.removeIf { it.pos == requested }
        }
        stopRequests.clear()

        actions.removeIf { it.update() }
    }

    @Suppress("unused")
    private val attackHandler = handler<BlockAttackEvent> { event ->
        if (mode != Mode.PACKET || player.abilities.instabuild || !canBreak(event.pos)) {
            return@handler
        }
        event.cancelEvent()

        val direction = (mc.hitResult as? BlockHitResult)?.direction ?: player.direction
        startMine(event.pos, direction)
    }

    @Suppress("unused")
    private val receivePacketHandler = handler<PacketEvent> { event ->
        if (event.origin != TransferOrigin.INCOMING) return@handler
        val packet = event.packet
        if (packet is ClientboundBlockUpdatePacket && rebreak == Rebreak.GRIM && instantAsync) {
            if (packet.blockState.block == Blocks.OBSIDIAN) {
                for (action in actions) {
                    if (action.isInstantRemining() && action.pos == packet.pos &&
                        (!cev(packet.pos) || !awaitAutoCrystal)
                    ) {
                        action.update(async = true)
                    }
                }
            }
        }
    }

    @Suppress("unused")
    private val sendPacketHandler = handler<PacketEvent> { event ->
        if (event.origin == TransferOrigin.OUTGOING &&
            event.packet is ServerboundSetCarriedItemPacket &&
            resetOnSwitch && switchMode != SwitchMode.Silent && rebreak != Rebreak.GRIM
        ) {
            // Only reset if the server has actually been told a different hotbar slot.
            // Silent hotbar changes do not send this packet; they are filtered elsewhere.
            schedule(0) { actions.forEach { it.reset(ResetReason.SWITCH) } }
        }
    }

    @Suppress("unused")
    private val shapeHandler = handler<BlockShapeEvent> { event ->
        if (canPhase() && unconfirmedBreaks.containsKey(event.pos)) {
            event.shape = Shapes.empty()
        }
    }

    fun canPhase() = running && phase && mode == Mode.PACKET &&
        unconfirmedBreaks.any { System.currentTimeMillis() - it.value < 200 }

    fun alreadyActing(blockPos: BlockPos) = actions.any { it.pos == blockPos }

    fun startMine(pos: BlockPos, direction: Direction?) {
        if (!canBreak(pos) || player.abilities.instabuild || mode == Mode.DAMAGE) return

        if (!alreadyActing(pos)) {
            if (!doubleMine) {
                if (actions.isNotEmpty()) {
                    actions.removeFirst().cancel()
                }
            }

            if (doubleMine && actions.size >= 2) {
                actions.first { it.pos == lastClickedBlock }.let {
                    it.cancel()
                    actions.remove(it)
                }
            }

            lastClickedBlock = pos

            if (actions.size >= 2) {
                throw IllegalStateException("Already mining!")
            } else {
                actions.add(MineAction(pos, direction))
            }
            player.swing(InteractionHand.MAIN_HAND)
        }
    }

    fun getIgnoreBlocks(targetAfter: Boolean = true): List<BlockPos> {
        if (actions.isEmpty()) {
            return emptyList()
        }
        if (actions.size == 1 && validMineIgnore(actions.first())) {
            return listOf(actions.first().pos)
        }
        if (actions.size == 2) {
            val last = actions.first { it.pos == lastClickedBlock }
            if (validMineIgnore(last)) {
                return listOf(actions.first().pos, last.pos)
            }
        }
        val recentlyBroken = System.currentTimeMillis() - lastBreakTime < 200 && lastBreakedBlock != null
        if (recentlyBroken && targetAfter) {
            return listOf(lastBreakedBlock!!)
        }
        return emptyList()
    }

    private fun validMineIgnore(action: MineAction) =
        action.progress < 1f &&
            action.progress + (action.progress - action.prevProgress) * 2.5f >= 1f &&
            !world.isEmptyBlock(action.pos)

    private fun cev(bp: BlockPos): Boolean {
        val target = ModuleAutoCrystal.target
        return ModuleAutoCrystal.running && target != null && bp.y > target.y + 1
    }

    private fun stopMining(pos: BlockPos) {
        stopRequests.add(pos)
    }

    // --- Helpers --------------------------------------------------------------------------------

    private fun canBreak(pos: BlockPos): Boolean {
        val state = world.getBlockState(pos)
        if (state.isAir || state.block.defaultDestroyTime() == -1f) {
            return false
        }
        return player.eyePosition.distanceTo(Vec3.atCenterOf(pos)) <= player.blockInteractionRange() + 0.5 ||
            (doubleMine && pos != lastClickedBlock)
    }

    private fun faceOf(pos: BlockPos): Direction {
        val state = world.getBlockState(pos)
        return raytraceBlock(
            range = player.blockInteractionRange() + 1.0,
            rotation = RotationManager.serverRotation,
            pos = pos,
            state = state,
        )?.direction ?: player.direction
    }

    private fun toolSlot(pos: BlockPos): ItemSlot? {
        if (!switchTool) {
            return null
        }
        val state = world.getBlockState(pos)
        if (state.isAir) {
            return null
        }
        val pool = if (inventoryTool) Slots.HotbarAndInventory else Slots.Hotbar
        return pool.findBestToolToMineBlock(state, ignoreDurability = true)
            ?.takeIf { it.itemStack.maxDamage - it.itemStack.damageValue > durabilityThreshold }
    }

    private fun strengthOf(pos: BlockPos, state: BlockState, tool: ItemStack?, onGround: Boolean): Float {
        val hardness = state.getDestroySpeed(world, pos)
        if (hardness < 0f) {
            return 0f
        }
        val item = tool ?: player.mainHandItem
        val suitable = if (!state.requiresCorrectToolForDrops() || item.isCorrectToolForDrops(state)) 30f else 100f
        return digSpeed(state, tool, onGround) / hardness / suitable
    }

    private fun digSpeed(state: BlockState, tool: ItemStack?, onGround: Boolean): Float {
        var speedValue = 1f
        if (tool != null && !tool.isEmpty) {
            speedValue *= tool.getDestroySpeed(state)
        }
        if (speedValue > 1f && tool != null && !tool.isEmpty) {
            val efficiency = tool.getEnchantment(Enchantments.EFFICIENCY)
            if (efficiency > 0) {
                speedValue += (efficiency.toDouble().pow(2.0) + 1).toFloat()
            }
        }
        player.getEffect(MobEffects.HASTE)?.let { speedValue *= 1f + (it.amplifier + 1) * 0.2f }
        player.getEffect(MobEffects.MINING_FATIGUE)?.let { speedValue *= 0.3f.pow(it.amplifier + 1) }
        if (player.isUnderWater) {
            speedValue *= player.getAttribute(Attributes.SUBMERGED_MINING_SPEED)?.value?.toFloat() ?: 0.2f
        }
        if (!onGround && !ModuleFreeCam.running) {
            speedValue /= 5f
        }
        return (if (speedValue < 0f) 0f else speedValue) * factor
    }

    /**
     * @param from Original slot index for [SwitchMode.Alternative] swap-back.
     *        -1 means "use the tool slot itself".
     */
    private fun switchTo(tool: ItemSlot?, from: Int = -1) {
        when (tool) {
            is HotbarItemSlot -> tool.hotbarIndex?.let { idx ->
                when (switchMode) {
                    SwitchMode.Silent -> SilentHotbar.selectSlotSilently(this, idx, 2)
                    else -> player.inventory.selectedSlot = idx
                }
            }

            is InventoryItemSlot -> {
                swappedTool = tool
                val sourceSlot = if (from != -1) {
                    // Alternative mode may ask to swap the original inventory slot back,
                    // not necessarily the currently best tool.
                    InventoryItemSlot(from)
                } else {
                    tool
                }
                InventoryAction.Click.performSwap(
                    from = sourceSlot,
                    to = HotbarItemSlot(player.inventory.selectedSlot),
                ).performAction()
            }

            else -> {}
        }
        ModuleAutoCrystal.bilateralLock.set(false)
        hotBarLock.set(false)
    }

    private fun switchBack(prevSlot: Int) {
        val swapped = swappedTool
        if (swapped != null) {
            InventoryAction.Click.performSwap(
                from = swapped,
                to = HotbarItemSlot(player.inventory.selectedSlot),
            ).performAction()
            swappedTool = null
        } else if (switchMode != SwitchMode.Silent && prevSlot in 0..8) {
            player.inventory.selectedSlot = prevSlot
        }
    }

    private fun sequenced(supplier: (Int) -> ServerboundPlayerActionPacket) {
        interaction.startPrediction(world) { sequence -> supplier(sequence) }
    }

    private fun send(packet: ServerboundPlayerActionPacket) = network.send(packet)

    private fun sendSwing() = network.send(ServerboundSwingPacket(InteractionHand.MAIN_HAND))

    private fun timingPriority(): Priority = when (timing) {
        Timing.VANILLA -> Priority.IMPORTANT_FOR_USAGE_1
        Timing.SEQUENTIAL -> Priority.IMPORTANT_FOR_USAGE_2
        Timing.GRIM -> Priority.IMPORTANT_FOR_USAGE_3
    }

    private fun replaceBlock(pos: BlockPos): Boolean {
        if (hotBarLock.get()) {
            return false
        }

        val slot = Slots.Hotbar.findSlot { stack ->
            val item = stack.item
            item is BlockItem && replaceBlocks.contains(item.block)
        } ?: return false
        if (slot.hotbarIndex == null) {
            return false
        }

        // Find a neighboring block we can click on to place into `pos`.
        val placeRange = player.blockInteractionRange() + 0.5
        val eye = player.eyePosition
        var bestHit: BlockHitResult? = null
        for (dir in Direction.values()) {
            val neighbor = pos.relative(dir)
            if (world.isEmptyBlock(neighbor)) continue
            val clickPoint = Vec3.atCenterOf(neighbor)
            if (clickPoint.distanceTo(eye) > placeRange) continue
            val hit = raytraceBlock(
                range = placeRange,
                rotation = Rotation.lookingAt(point = clickPoint, from = eye),
                pos = neighbor,
                state = world.getBlockState(neighbor),
            )
            if (hit != null && hit.blockPos.relative(hit.direction) == pos) {
                bestHit = hit
                break
            }
        }
        bestHit ?: return false

        val slotIdx = slot.hotbarIndex ?: return false
        val prevSlot = player.inventory.selectedSlot
        val prevServersideSlot = SilentHotbar.serversideSlot
        SilentHotbar.selectSlotSilently(this, slotIdx, 2)
        network.sendHeldItemChange(slotIdx)
        player.inventory.selectedSlot = slotIdx
        doPlacement(bestHit, swingMode = SwingMode.HIDE_CLIENT)
        SilentHotbar.resetSlot(this)
        if (prevServersideSlot != slotIdx) {
            network.sendHeldItemChange(prevServersideSlot)
        }
        player.inventory.selectedSlot = prevSlot
        return true
    }

    // --- Render ---------------------------------------------------------------------------------

    @Suppress("unused")
    private val renderHandler = handler<WorldRenderEvent> { event ->
        if (!render || mode != Mode.PACKET) {
            return@handler
        }

        actions.forEach { current ->
            if (world.isEmptyBlock(current.pos)) {
                return@forEach
            }

            val f = (current.prevProgress + (current.progress - current.prevProgress) * event.partialTicks)
                .coerceIn(0f, 1f)
            val x = current.pos.x.toDouble()
            val y = current.pos.y.toDouble()
            val z = current.pos.z.toDouble()
            val inset = (1.0 - f) * 0.5
            val box = when (renderMode) {
                RenderMode.BLOCK -> AABB(current.pos)
                RenderMode.GROW -> AABB(x, y, z, x + 1, y + f, z + 1)
                RenderMode.SHRINK -> AABB(
                    x + inset, y + inset, z + inset,
                    x + 1 - inset, y + 1 - inset, z + 1 - inset,
                )
            }
            val face = startColor.interpolateTo(endColor, f.toDouble())
            val outline = startColor.alpha(255).interpolateTo(endColor.alpha(255), f.toDouble())

            renderEnvironmentForWorld(event.matrixStack) {
                withPositionRelativeToCamera {
                    drawBox(box, face, outline)
                }
            }
        }
    }
    // --- Mine action ----------------------------------------------------------------------------

    class MineAction(val pos: BlockPos, direction: Direction?) {
        var progress = 0f
            private set
        var prevProgress = 0f
            private set

        private val groundStates = ArrayDeque<Boolean>()
        var mineBreaks = 0
        private var lastStartAt = 0L
        private var lastResendAt = 0L

        private val mine = ModuleSpeedMine

        init {
            start(direction)
        }

        private fun start(direction: Direction?) {
            val startDirection = direction ?: mine.player.direction
            val prevSlot = mine.player.inventory.selectedSlot
            val pickSlot = mine.toolSlot(pos)

            if (mine.swapTiming == SwapTiming.ALWAYS && mine.switchTool) {
                if (pickSlot == null) return
                mine.switchTo(pickSlot, -1)
            }

            sendStartSequence(startDirection)

            if (mine.swapTiming == SwapTiming.ALWAYS && mine.switchTool) {
                mine.hotBarLock.set(true)
                if (mine.swapDelay) {
                    mine.schedule(1) {
                        mine.switchBack(prevSlot)
                        mine.hotBarLock.set(false)
                    }
                } else {
                    mine.switchBack(prevSlot)
                    mine.hotBarLock.set(false)
                }
            }

            progress = 0f
            prevProgress = 0f
            lastStartAt = System.currentTimeMillis()
        }

        private fun sendStartSequence(startDirection: Direction) {
            if (mine.doubleMine) {
                sendDoubleMineStart(startDirection)
            } else {
                mine.sequenced { seq ->
                    ServerboundPlayerActionPacket(
                        ServerboundPlayerActionPacket.Action.START_DESTROY_BLOCK, pos, startDirection, seq
                    )
                }
                when (mine.startMode) {
                    StartMode.ABORT -> mine.schedule(1) {
                        mine.send(
                            ServerboundPlayerActionPacket(
                                ServerboundPlayerActionPacket.Action.ABORT_DESTROY_BLOCK, pos, Direction.DOWN
                            )
                        )
                    }
                    StartMode.STOP -> mine.schedule(1) {
                        mine.sequenced { seq ->
                            ServerboundPlayerActionPacket(
                                ServerboundPlayerActionPacket.Action.STOP_DESTROY_BLOCK, pos, startDirection, seq
                            )
                        }
                    }
                    StartMode.NONE -> {}
                }
            }
        }

        private fun sendDoubleMineStart(startDirection: Direction) {
            if (mine.doubleMinePacketOrder == DoubleMinePacketOrder.NEW) {
                mine.sequenced { seq ->
                    ServerboundPlayerActionPacket(
                        ServerboundPlayerActionPacket.Action.START_DESTROY_BLOCK, pos, startDirection, seq
                    )
                }
                mine.send(
                    ServerboundPlayerActionPacket(
                        ServerboundPlayerActionPacket.Action.ABORT_DESTROY_BLOCK,
                        pos.offset(0, 500, 0),
                        Direction.DOWN
                    )
                )
            } else {
                mine.sequenced { seq ->
                    ServerboundPlayerActionPacket(
                        ServerboundPlayerActionPacket.Action.STOP_DESTROY_BLOCK, pos, startDirection, seq
                    )
                }
                mine.sequenced { seq ->
                    ServerboundPlayerActionPacket(
                        ServerboundPlayerActionPacket.Action.START_DESTROY_BLOCK, pos, startDirection, seq
                    )
                }
            }

            mine.sequenced { seq ->
                ServerboundPlayerActionPacket(
                    ServerboundPlayerActionPacket.Action.STOP_DESTROY_BLOCK, pos, startDirection, seq
                )
            }
        }

        private fun shouldResend(now: Long): Boolean =
            progress == 0f && prevProgress == -1f && mine.mode == Mode.PACKET &&
                now - lastResendAt > mine.retryDelay &&
                !(mineBreaks > 0 && mine.rebreak == Rebreak.GRIM &&
                    (pos == mine.lastClickedBlock || mine.actions.size <= 1))

        /** Advances mining; returns true when the action should be removed. */
        @Suppress("ReturnCount", "CognitiveComplexMethod", "LongMethod")
        fun update(async: Boolean = false): Boolean {
            val dir = mine.faceOf(pos)
            val firstActive = mine.actions.firstOrNull { !mine.world.isEmptyBlock(it.pos) }
            val instantRemining = isInstantRemining()
            val tool = mine.toolSlot(pos)

            if (mineBreaks > 0 && mine.doubleMine && pos != mine.lastClickedBlock) {
                cancel()
                return true
            }

            if (!mine.canBreak(pos)) {
                cancel()
                return true
            }

            if (mine.world.isEmptyBlock(pos)) {
                progress = 0f
                prevProgress = -1f
                groundStates.add(mine.player.onGround())
                return pos != mine.lastClickedBlock && mine.actions.size > 1
            }

            val now = System.currentTimeMillis()
            if (shouldResend(now)) {
                if (groundStates.isEmpty() || mine.rebreak != Rebreak.NCP_AIR) {
                    start(dir)
                    mine.player.swing(InteractionHand.MAIN_HAND)
                    lastResendAt = now
                } else {
                    val state = mine.world.getBlockState(pos)
                    groundStates.forEach {
                        prevProgress = progress
                        progress += mine.strengthOf(pos, state, tool?.itemStack, it)
                    }
                }
                return false
            }

            if (tool == null) {
                return false
            }

            if (mine.player.isUsingItem && mine.pauseEat == OnEating.GRIM) {
                prevProgress = progress
                progress += mine.strengthOf(pos, mine.world.getBlockState(pos), tool.itemStack, mine.player.onGround())
                return false
            }

            if (progress >= 1 || instantRemining) {
                val activeCount = mine.actions.count { !mine.world.isEmptyBlock(it.pos) }
                val isBlockedDoubleMine = firstActive != null && firstActive == this && activeCount == 2
                if (!isBlockedDoubleMine) {
                    val state = mine.world.getBlockState(pos)
                    val canBreakNow = !state.isAir && !state.liquid() &&
                        (!mine.unconfirmedBreaks.containsKey(pos) || !mine.await)
                    if (canBreakNow) {
                        val doBreak = { if (!async) breakBlock(tool, mine.player.inventory.selectedSlot, dir) }

                        if (mine.rotate) {
                            val rotation = Rotation.lookingAt(
                                point = Vec3.atCenterOf(pos).add(0.0, 0.5, 0.0),
                                from = mine.player.eyePosition
                            )
                            RotationManager.setRotationTarget(
                                rotation,
                                considerInventory = false,
                                valueGroup = mine.rotations,
                                priority = mine.timingPriority(),
                                provider = ModuleSpeedMine,
                                whenReached = RestrictedSingleUseAction({ true }, doBreak),
                            )
                        }

                        if (async || !mine.rotate) {
                            doBreak()
                        }
                    }
                }
            } else {
                prevProgress = progress
                progress += mine.strengthOf(pos, mine.world.getBlockState(pos), tool.itemStack, mine.player.onGround())
            }
            return false
        }

        fun isInstantRemining() = mineBreaks > 0 && mine.rebreak == Rebreak.GRIM &&
            (!mine.cev(pos) || !mine.awaitAutoCrystal || mine.unconfirmedBreaks.containsKey(pos)) &&
            (pos == mine.lastClickedBlock || mine.actions.size <= 1)

        private fun breakBlock(tool: ItemSlot, prevSlot: Int, dir: Direction) {
            mine.switchTo(tool, -1)
            mine.hotBarLock.set(true)

            mine.sequenced { seq ->
                ServerboundPlayerActionPacket(
                    ServerboundPlayerActionPacket.Action.STOP_DESTROY_BLOCK, pos, dir, seq
                )
            }

            if (mine.rebreak == Rebreak.NCP_AIR) {
                mine.send(
                    ServerboundPlayerActionPacket(
                        ServerboundPlayerActionPacket.Action.ABORT_DESTROY_BLOCK, pos, Direction.DOWN
                    )
                )
                mine.sequenced { seq ->
                    ServerboundPlayerActionPacket(
                        ServerboundPlayerActionPacket.Action.STOP_DESTROY_BLOCK, pos, dir, seq
                    )
                }
                mine.sequenced { seq ->
                    ServerboundPlayerActionPacket(
                        ServerboundPlayerActionPacket.Action.START_DESTROY_BLOCK, pos, dir, seq
                    )
                }
            }

            if (mine.autoCrystalIntegration) {
                ModuleAutoCrystal.awaitingDrop[pos] = System.currentTimeMillis()
            }

            groundStates.clear()
            mine.sendSwing()

            val delay = if ((mine.doubleMine && mineBreaks < 1) || mine.swapDelay) 1 else 0
            if (delay != 0) {
                mine.schedule(delay) { mine.switchBack(prevSlot) }
            } else {
                mine.switchBack(prevSlot)
            }

            mine.lastBreakTime = System.currentTimeMillis()
            mine.lastBreakedBlock = pos

            mineBreaks++
            mine.unconfirmedBreaks[pos] = System.currentTimeMillis()

            prevProgress = 0f
            progress = prevProgress

            if (mine.replace && !mine.hotBarLock.get() && !mine.doubleMine) {
                if (mine.replaceBlock(pos)) {
                    mine.stopMining(pos)
                }
            }
        }

        /** Reset progress and re-open the break (used by reset-on-switch). */
        fun reset(reason: ResetReason) {
            groundStates.clear()
            val dir = mine.faceOf(pos)

            if (reason == ResetReason.SWITCH && mine.rebreak == Rebreak.NCP_AIR && mine.world.isEmptyBlock(pos)) {
                progress = 0f
                prevProgress = progress
                mine.sequenced { seq ->
                    ServerboundPlayerActionPacket(
                        ServerboundPlayerActionPacket.Action.START_DESTROY_BLOCK, pos, dir, seq
                    )
                }
                return
            }

            if (progress == 0f && prevProgress == 0f) return

            progress = 0f
            prevProgress = progress
            mine.send(
                ServerboundPlayerActionPacket(
                    ServerboundPlayerActionPacket.Action.ABORT_DESTROY_BLOCK, pos, Direction.DOWN
                )
            )
            start(dir)
        }

        fun cancel() {
            groundStates.clear()
            if (progress != 0f || prevProgress != 0f) {
                mine.send(
                    ServerboundPlayerActionPacket(
                        ServerboundPlayerActionPacket.Action.ABORT_DESTROY_BLOCK, pos, Direction.DOWN
                    )
                )
            }
        }
    }

    enum class Mode(override val tag: String) : Tagged {
        PACKET("Packet"),
        DAMAGE("Damage"),
    }

    enum class Timing(override val tag: String) : Tagged {
        VANILLA("Vanilla"),
        SEQUENTIAL("Sequential"),
        GRIM("Grim"),
    }

    enum class Rebreak(override val tag: String) : Tagged {
        OFF("Off"),
        INSTANT("Instant"),
        GRIM("Grim"),
        NCP_AIR("NCPAir"),
    }

    enum class StartMode(override val tag: String) : Tagged {
        ABORT("Abort"),
        STOP("Stop"),
        NONE("None"),
    }

    enum class SwitchMode(override val tag: String) : Tagged {
        Silent("Silent"),
        Normal("Normal"),
        Alternative("Alternative"),
    }

    enum class SwapTiming(override val tag: String) : Tagged {
        ONCE("Once"),
        ALWAYS("Always"),
    }

    enum class OnEating(override val tag: String) : Tagged {
        PAUSE("Pause"),
        GRIM("Grim"),
        RESET("Reset"),
        NONE("None"),
    }

    enum class RenderMode(override val tag: String) : Tagged {
        BLOCK("Block"),
        GROW("Grow"),
        SHRINK("Shrink"),
    }

    enum class DoubleMinePacketOrder(override val tag: String) : Tagged {
        OLD("Old"),
        NEW("New"),
    }

    enum class ResetReason {
        SWITCH,
        TOGGLE,
        EATING,
    }
}
