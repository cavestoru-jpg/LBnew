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
import net.ccbluex.liquidbounce.features.module.modules.render.ModuleFreeCam
import net.ccbluex.liquidbounce.render.drawBox
import net.ccbluex.liquidbounce.render.engine.type.Color4b
import net.ccbluex.liquidbounce.render.renderEnvironmentForWorld
import net.ccbluex.liquidbounce.render.withPositionRelativeToCamera
import net.ccbluex.liquidbounce.features.module.modules.combat.ModuleAutoCrystal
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
import net.ccbluex.liquidbounce.utils.raytracing.raytraceBlock
import net.ccbluex.liquidbounce.utils.network.sendHeldItemChange
import net.minecraft.core.BlockPos
import net.minecraft.core.Direction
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
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.pow

/**
 * SpeedMine module
 *
 * Breaks the block you are mining faster than vanilla allows. Ported from the hellhit client's
 * `SpeedMine`, rebuilt on LiquidBounce's API with a clean single-target state machine.
 *
 * Most of the original options are here (timings, start/switch/swap behavior, await, phase,
 * on-eating, reset-on-switch, replace, render). The pieces that depended on integrations that
 * do not exist here — the AutoCrystal-coupled Grim/NCP rebreak variants and double-mine — were
 * left out in favor of a reliable Off/Instant rebreak.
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
    private val startMode by enumChoice("StartMode", StartMode.NONE)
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

    private var action: MineAction? = null
    private var swappedTool: InventoryItemSlot? = null

    /** Positions recently sent a break for (await/phase): pos -> time. */
    private val unconfirmedBreaks = ConcurrentHashMap<BlockPos, Long>()

    /** Tick-deferred tasks: (ticks remaining, action). Replaces hellhit's TaskScheduler. */
    private val scheduled = mutableListOf<Pair<Int, () -> Unit>>()

    /** Lock for the tick-deferred [scheduled] list, which is written from the packet handler thread. */
    private val scheduledLock = Any()

    override fun onDisabled() = reset()

    override fun onEnabled() = reset()

    private fun reset() {
        action?.abort()
        action = null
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
    private val worldChangeHandler = handler<WorldChangeEvent> { reset() }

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
        if (player.isUsingItem) {
            when (pauseEat) {
                OnEating.PAUSE -> return@handler
                OnEating.RESET -> {
                    action?.abort()
                    action = null
                    return@handler
                }
                else -> {}
            }
        }

        action?.let { current ->
            if (current.tick()) {
                action = null
            }
        }
    }

    @Suppress("unused")
    private val attackHandler = handler<BlockAttackEvent> { event ->
        if (mode != Mode.PACKET || player.abilities.instabuild || !canBreak(event.pos)) {
            return@handler
        }
        event.cancelEvent()

        if (action?.pos == event.pos) {
            return@handler
        }

        action?.abort()
        val direction = (mc.hitResult as? BlockHitResult)?.direction ?: player.direction
        action = MineAction(event.pos, direction)
        player.swing(InteractionHand.MAIN_HAND)
    }

    @Suppress("unused")
    private val packetHandler = handler<PacketEvent> { event ->
        if (event.origin == TransferOrigin.OUTGOING &&
            event.packet is ServerboundSetCarriedItemPacket &&
            resetOnSwitch && switchMode != SwitchMode.Silent
        ) {
            // Only reset if the server has actually been told a different hotbar slot.
            // Silent hotbar changes do not send this packet; they are filtered elsewhere.
            schedule(0) { action?.restart() }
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

    // --- Helpers --------------------------------------------------------------------------------

    private fun canBreak(pos: BlockPos): Boolean {
        val state = world.getBlockState(pos)
        if (state.isAir || state.block.defaultDestroyTime() == -1f) {
            return false
        }
        return player.eyePosition.distanceTo(Vec3.atCenterOf(pos)) <= player.blockInteractionRange() + 0.5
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

    private fun switchTo(tool: ItemSlot?) {
        when (tool) {
            is HotbarItemSlot -> tool.hotbarIndex?.let { idx ->
                when (switchMode) {
                    SwitchMode.Silent -> SilentHotbar.selectSlotSilently(this, idx, 2)
                    else -> player.inventory.selectedSlot = idx
                }
            }

            is InventoryItemSlot -> {
                swappedTool = tool
                InventoryAction.Click.performSwap(
                    from = tool,
                    to = HotbarItemSlot(player.inventory.selectedSlot),
                ).performAction()
            }

            else -> {}
        }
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

    private fun timingPriority(): Priority = when (timing) {
        Timing.VANILLA -> Priority.IMPORTANT_FOR_USAGE_1
        Timing.SEQUENTIAL -> Priority.IMPORTANT_FOR_USAGE_2
        Timing.GRIM -> Priority.IMPORTANT_FOR_USAGE_3
    }

    private fun replaceBlock(pos: BlockPos): Boolean {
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
            // Raytrace from the player to the neighbor block face; use the opposite
            // direction so the placed block ends up in `pos`.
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
        val current = action ?: return@handler
        if (world.isEmptyBlock(current.pos)) {
            return@handler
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

    // --- Mine action ----------------------------------------------------------------------------

    class MineAction(val pos: BlockPos, initialDirection: Direction) {
        var progress = 0f
            private set
        var prevProgress = 0f
            private set
        private var started = false
        private var brokenOnce = false
        private var lastStartAt = 0L

        init {
            sendStart(initialDirection)
        }

        private fun sendStart(dir: Direction) {
            val prevSlot = player.inventory.selectedSlot
            // SwapTiming.ALWAYS: hold the proper tool during the start packets, then swap back
            if (swapTiming == SwapTiming.ALWAYS && switchTool) {
                switchTo(toolSlot(pos))
            }

            sequenced { seq ->
                ServerboundPlayerActionPacket(
                    ServerboundPlayerActionPacket.Action.START_DESTROY_BLOCK, pos, dir, seq
                )
            }
            // Anticheat-specific opener after START (Abort / Stop / nothing)
            when (startMode) {
                StartMode.ABORT -> schedule(1) {
                    send(
                        ServerboundPlayerActionPacket(
                            ServerboundPlayerActionPacket.Action.ABORT_DESTROY_BLOCK, pos, Direction.DOWN
                        )
                    )
                }
                StartMode.STOP -> schedule(1) {
                    sequenced { seq ->
                        ServerboundPlayerActionPacket(
                            ServerboundPlayerActionPacket.Action.STOP_DESTROY_BLOCK, pos, dir, seq
                        )
                    }
                }
                StartMode.NONE -> {}
            }

            if (swapTiming == SwapTiming.ALWAYS && switchTool) {
                if (swapDelay) {
                    schedule(1) { switchBack(prevSlot) }
                } else {
                    switchBack(prevSlot)
                }
            }

            started = true
            progress = 0f
            prevProgress = 0f
            lastStartAt = System.currentTimeMillis()
        }

        /** Advances mining; returns true when finished and the action should be dropped. */
        @Suppress("ReturnCount")
        fun tick(): Boolean {
            if (world.isEmptyBlock(pos)) {
                if (rebreak != Rebreak.INSTANT) {
                    return true
                }
                started = false
                progress = 0f
                prevProgress = -1f
                return false
            }

            if (!canBreak(pos)) {
                return rebreak != Rebreak.INSTANT
            }

            // Instant re-break: block is back — break it now (START + STOP same tick)
            if (rebreak == Rebreak.INSTANT && brokenOnce) {
                finish(withStart = true)
                started = false
                progress = 0f
                prevProgress = -1f
                return false
            }

            if (!started) {
                sendStart(faceOf(pos))
                return false
            }

            // Re-send START periodically while stuck at 0 (server dropped the start)
            if (progress == 0f && System.currentTimeMillis() - lastStartAt > retryDelay) {
                sendStart(faceOf(pos))
                player.swing(InteractionHand.MAIN_HAND)
                return false
            }

            val state = world.getBlockState(pos)
            val tool = toolSlot(pos)

            prevProgress = progress
            progress += strengthOf(pos, state, tool?.itemStack, player.onGround())

            if (progress >= 1f) {
                // Await: don't fire again on a block still pending confirmation
                if (await && unconfirmedBreaks.containsKey(pos)) {
                    progress = 1f
                    prevProgress = 1f
                    return false
                }
                finish(withStart = false)
                brokenOnce = true
                started = false
                return rebreak != Rebreak.INSTANT
            }
            return false
        }

        private fun finish(withStart: Boolean) {
            val prevSlot = player.inventory.selectedSlot
            val dir = faceOf(pos)
            val tool = toolSlot(pos)

            val completeBreak = {
                switchTo(tool)
                sequenced { seq ->
                    ServerboundPlayerActionPacket(
                        ServerboundPlayerActionPacket.Action.STOP_DESTROY_BLOCK, pos, dir, seq
                    )
                }
                unconfirmedBreaks[pos] = System.currentTimeMillis()

                if (autoCrystalIntegration) {
                    ModuleAutoCrystal.awaitingDrop[pos] = System.currentTimeMillis()
                }

                if (replace && rebreak != Rebreak.INSTANT) {
                    replaceBlock(pos)
                }

                if (swapDelay) {
                    schedule(1) { switchBack(prevSlot) }
                } else {
                    switchBack(prevSlot)
                }
            }

            val send = {
                switchTo(tool)
                if (withStart) {
                    sequenced { seq ->
                        ServerboundPlayerActionPacket(
                            ServerboundPlayerActionPacket.Action.START_DESTROY_BLOCK, pos, dir, seq
                        )
                    }
                    // Grim/NCP flag same-tick START/STOP; defer the completion.
                    schedule(1) { completeBreak() }
                } else {
                    completeBreak()
                }
            }

            if (rotate) {
                val rotation = Rotation.lookingAt(point = Vec3.atCenterOf(pos), from = player.eyePosition)
                RotationManager.setRotationTarget(
                    rotation,
                    considerInventory = false,
                    valueGroup = rotations,
                    priority = timingPriority(),
                    provider = ModuleSpeedMine,
                    whenReached = RestrictedSingleUseAction({ true }) { send() },
                )
            } else {
                send()
            }
        }

        /** Reset progress and re-open the break (used by reset-on-switch). */
        fun restart() {
            if (world.isEmptyBlock(pos)) {
                return
            }
            send(
                ServerboundPlayerActionPacket(
                    ServerboundPlayerActionPacket.Action.ABORT_DESTROY_BLOCK, pos, Direction.DOWN
                )
            )
            sendStart(faceOf(pos))
        }

        fun abort() {
            send(
                ServerboundPlayerActionPacket(
                    ServerboundPlayerActionPacket.Action.ABORT_DESTROY_BLOCK, pos, Direction.DOWN
                )
            )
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
}
