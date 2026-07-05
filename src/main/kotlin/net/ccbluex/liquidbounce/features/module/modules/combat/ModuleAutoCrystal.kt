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

import net.ccbluex.liquidbounce.event.events.GameTickEvent
import net.ccbluex.liquidbounce.event.events.WorldRenderEvent
import net.ccbluex.liquidbounce.event.handler
import net.ccbluex.liquidbounce.features.misc.FriendManager
import net.ccbluex.liquidbounce.features.module.ClientModule
import net.ccbluex.liquidbounce.features.module.ModuleCategories
import net.ccbluex.liquidbounce.features.module.modules.misc.antibot.ModuleAntiBot
import net.ccbluex.liquidbounce.render.drawBox
import net.ccbluex.liquidbounce.render.engine.type.Color4b
import net.ccbluex.liquidbounce.render.renderEnvironmentForWorld
import net.ccbluex.liquidbounce.render.withPositionRelativeToCamera
import net.ccbluex.liquidbounce.utils.aiming.RotationManager
import net.ccbluex.liquidbounce.utils.aiming.RotationsValueGroup
import net.ccbluex.liquidbounce.utils.aiming.data.Rotation
import net.ccbluex.liquidbounce.utils.combat.attackEntity
import net.ccbluex.liquidbounce.utils.block.SwingMode
import net.ccbluex.liquidbounce.utils.entity.getDamageFromExplosion
import net.ccbluex.liquidbounce.utils.entity.lastRenderPos
import net.ccbluex.liquidbounce.utils.kotlin.Priority
import net.ccbluex.liquidbounce.utils.render.TargetRenderer
import net.minecraft.core.BlockPos
import net.minecraft.core.Direction
import net.minecraft.world.InteractionHand
import net.minecraft.world.entity.Entity
import net.minecraft.world.entity.boss.enderdragon.EndCrystal
import net.minecraft.world.entity.player.Player
import net.minecraft.world.item.Items
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.phys.AABB
import net.minecraft.world.phys.BlockHitResult
import net.minecraft.world.phys.HitResult
import net.minecraft.world.phys.Vec3
import kotlin.math.ceil
import kotlin.math.sqrt

/**
 * AutoCrystal module
 *
 * Full automatic end-crystal combat: places crystals, detonates them, places
 * obsidian, undermines target supports.
 *
 * Ported from the wyvern client (CrystalAura). Named AutoCrystal to avoid
 * clashing with LiquidBounce's own [net.ccbluex.liquidbounce.features.module.modules.combat.crystalaura.ModuleCrystalAura].
 */
@Suppress("TooManyFunctions", "MagicNumber", "ComplexCondition")
object ModuleAutoCrystal : ClientModule("AutoCrystal", ModuleCategories.COMBAT) {

    private val autoPlace by boolean("Place", true)
    private val autoBreak by boolean("Break", true)
    private val autoObsidian by boolean("PlaceObsidian", true)
    private val undermine by boolean("Undermine", true)
    private val throughWalls by boolean("ThroughWalls", true)
    private val antiFriend by boolean("AntiFriend", true)
    private val noPlayer by boolean("NoSelfDamage", true)
    private val onlyAirborne by boolean("OnlyAirborne", false)
    private val highlight by boolean("Highlight", true)
    private val range by float("Range", 4.5f, 1.0f..6.0f)
    private val placeDelay by int("PlaceDelay", 0, 0..20)
    private val breakDelay by int("BreakDelay", 0, 0..20)
    private val minDamage by float("MinDamage", 4.0f, 0.0f..36.0f)
    private val maxSelfDamage by float("MaxSelfDamage", 10.0f, 0.0f..36.0f)

    private val rotations = tree(RotationsValueGroup(this))

    private var currentTarget: Player? = null
    private val targetRenderer = tree(TargetRenderer(this) { currentTarget })

    /**
     * Public hooks consumed by [net.ccbluex.liquidbounce.features.module.modules.world.speedmine.ModuleSpeedMine]
     * for its GRIM rebreak / undermine-await coupling. [target] exposes the current combat target,
     * [awaitingDrop] tracks block positions SpeedMine just broke (so crystal logic can avoid them),
     * and [bilateralLock] mirrors the original client's hotbar arbitration flag.
     */
    val target: Player? get() = currentTarget

    @JvmField
    val awaitingDrop = java.util.concurrent.ConcurrentHashMap<BlockPos, Long>()

    @JvmField
    val bilateralLock = java.util.concurrent.atomic.AtomicBoolean(false)

    // Tick on which [aimAt] last issued a rotation. Used so KillAura can yield its
    // rotation to AutoCrystal (which aims at a higher priority) while we are active.
    private var lastAimTick = Int.MIN_VALUE

    /**
     * True while AutoCrystal is actively steering the player's rotation (it aimed this tick
     * or the previous one). KillAura checks this to suppress its own rotations so the two
     * don't fight — AutoCrystal already uses a higher [Priority] in [RotationManager].
     */
    val isRotating: Boolean
        get() = running && (mc.player?.tickCount ?: Int.MAX_VALUE) - lastAimTick <= 1

    private var targetCrystal: EndCrystal? = null
    private var targetPos: BlockPos? = null
    private var breakTimer = 0
    private var placeTimer = 0

    private var lastPlacedPos: BlockPos? = null
    private var lastPlaceTime = 0L
    private var oldSlot = -1
    private var crystalSlotSwapped = false

    private var renderPlacePos: BlockPos? = null
    private var renderCrystal: EndCrystal? = null
    private var renderUnderminePos: BlockPos? = null

    override fun onEnabled() {
        oldSlot = player.inventory.selectedSlot
        super.onEnabled()
    }

    override fun onDisabled() {
        currentTarget = null
        targetCrystal = null
        targetPos = null
        lastPlacedPos = null
        renderPlacePos = null
        renderCrystal = null
        renderUnderminePos = null
        breakTimer = 0
        placeTimer = 0
        restoreSlot()
        oldSlot = -1
        crystalSlotSwapped = false
        super.onDisabled()
    }

    @Suppress("unused", "CognitiveComplexMethod", "LongMethod", "NestedBlockDepth", "ReturnCount")
    private val tickHandler = handler<GameTickEvent> {
        val target = findTarget()
        currentTarget = target
        if (target == null) {
            renderPlacePos = null
            renderCrystal = null
            renderUnderminePos = null
            return@handler
        }

        var brokeThisTick = false

        if (autoBreak) {
            targetCrystal = findBestCrystal(target)
            renderCrystal = targetCrystal

            val crystal = targetCrystal
            if (crystal != null) {
                val canBreak = !onlyAirborne || !target.onGround()

                if (canBreak) {
                    aimAt(crystal.boundingBox.center)

                    if (breakTimer >= breakDelay) {
                        attackCrystal(crystal)
                        breakTimer = 0
                        brokeThisTick = true
                    } else {
                        breakTimer++
                    }
                }
            }
        }

        if (autoPlace) {
            targetPos = findBestPlacePos(target)
            renderPlacePos = targetPos

            if (undermine && targetPos == null && targetCrystal == null) {
                val minePos = findUnderminePos(target)
                renderUnderminePos = minePos
                if (minePos != null) {
                    mineBlock(minePos)
                }
            } else {
                renderUnderminePos = null
            }

            if (targetPos == null && autoObsidian && targetCrystal == null) {
                val obsidianPos = findBestObsidianPos(target)
                if (obsidianPos != null) {
                    val obsidianSlot = findHotbarSlot(Items.OBSIDIAN)
                    if (obsidianSlot != -1) {
                        aimAt(obsidianPos.center.add(0.0, 0.5, 0.0))

                        if (placeTimer >= placeDelay) {
                            placeBlock(obsidianPos, obsidianSlot)
                            placeTimer = 0
                        } else {
                            placeTimer++
                        }
                        return@handler
                    }
                }
            }

            val placePos = targetPos
            if (placePos != null && (targetCrystal == null || brokeThisTick)) {
                if (lastPlacedPos == placePos && System.currentTimeMillis() - lastPlaceTime < 50) {
                    return@handler
                }

                if (!hasCrystalInHand()) {
                    switchToCrystal()
                }

                if (hasCrystalInHand()) {
                    aimAt(placePos.center.add(0.0, 1.0, 0.0))

                    if (placeTimer >= placeDelay) {
                        placeCrystal(placePos)
                        restoreSlot()
                        lastPlacedPos = placePos
                        lastPlaceTime = System.currentTimeMillis()
                        placeTimer = 0
                    } else {
                        placeTimer++
                    }
                }
            } else {
                restoreSlot()
            }
        }
    }

    @Suppress("unused")
    private val renderHandler = handler<WorldRenderEvent> { event ->
        if (!highlight) {
            return@handler
        }

        renderEnvironmentForWorld(event.matrixStack) {
            renderPlacePos?.let { pos ->
                withPositionRelativeToCamera(Vec3.atLowerCornerOf(pos)) {
                    drawBox(AABB(0.0, 0.0, 0.0, 1.0, 1.0, 1.0), Color4b(0, 255, 0, 96), null)
                }
            }

            renderCrystal?.takeIf { it.isAlive }?.let { crystal ->
                val tickDelta = event.partialTicks
                val renderPos = crystal.lastRenderPos().lerp(crystal.position(), tickDelta.toDouble())
                withPositionRelativeToCamera(renderPos) {
                    drawBox(AABB(-0.5, 0.0, -0.5, 0.5, 1.0, 0.5), Color4b(255, 0, 0, 96), null)
                }
            }

            renderUnderminePos?.let { pos ->
                withPositionRelativeToCamera(Vec3.atLowerCornerOf(pos)) {
                    drawBox(AABB(0.0, 0.0, 0.0, 1.0, 1.0, 1.0), Color4b(255, 165, 0, 96), null)
                }
            }
        }
    }

    private fun findTarget(): Player? {
        var closest: Player? = null
        var closestDist = Double.MAX_VALUE

        for (p in world.players()) {
            if (p === player) continue
            if (p.isDeadOrDying || p.health <= 0) continue
            if (FriendManager.isFriend(p)) continue
            if (ModuleAntiBot.isBot(p)) continue

            val dist = player.distanceTo(p)
            if (dist > range + 2) continue

            if (dist < closestDist) {
                closestDist = dist.toDouble()
                closest = p
            }
        }

        return closest
    }

    private fun findBestCrystal(target: Player): EndCrystal? {
        var bestCrystal: EndCrystal? = null
        var bestScore = Float.NEGATIVE_INFINITY

        for (entity in world.entitiesForRendering()) {
            if (entity !is EndCrystal) continue
            if (!entity.isAlive) continue

            val distance = player.distanceTo(entity)
            if (distance > range) continue

            val targetDamage = calculateDamage(entity.position(), target)
            if (targetDamage < minDamage) continue

            if (antiFriend && wouldHurtFriend(entity.position())) continue

            if (noPlayer) {
                val selfDamage = calculateDamage(entity.position(), player)
                val health = player.health + player.absorptionAmount

                if (selfDamage >= health - 2.0f) continue
                if (selfDamage > maxSelfDamage) continue

                val score = targetDamage - selfDamage * 0.5f
                if (score > bestScore) {
                    bestScore = score
                    bestCrystal = entity
                }
            } else {
                if (targetDamage > bestScore) {
                    bestScore = targetDamage
                    bestCrystal = entity
                }
            }
        }

        return bestCrystal
    }

    private fun findBestPlacePos(target: Player): BlockPos? {
        val playerPos = player.blockPosition()
        var bestPos: BlockPos? = null
        var bestScore = Float.NEGATIVE_INFINITY

        val r = ceil(range).toInt()

        for (x in -r..r) {
            for (y in -3..3) {
                for (z in -r..r) {
                    val pos = playerPos.offset(x, y, z)

                    if (!canPlaceCrystal(pos)) continue

                    val distToPlayer = player.position().distanceTo(pos.center)
                    if (distToPlayer > range) continue

                    val crystalPos = Vec3(pos.x + 0.5, pos.y + 1.0, pos.z + 0.5)

                    val score = scorePlacement(crystalPos, target) ?: continue
                    if (score > bestScore) {
                        bestScore = score
                        bestPos = pos
                    }
                }
            }
        }

        return bestPos
    }

    private fun findBestObsidianPos(target: Player): BlockPos? {
        val playerPos = player.blockPosition()
        var bestPos: BlockPos? = null
        var bestScore = Float.NEGATIVE_INFINITY

        val r = ceil(range).toInt()

        for (x in -r..r) {
            for (y in -3..3) {
                for (z in -r..r) {
                    val pos = playerPos.offset(x, y, z)

                    if (player.position().distanceTo(pos.center) > range) continue
                    if (!world.getBlockState(pos).canBeReplaced()) continue
                    if (!world.getBlockState(pos.above()).isAir) continue
                    if (!world.getBlockState(pos.above(2)).isAir) continue

                    var hasNeighbor = false
                    for (d in Direction.values()) {
                        if (!world.getBlockState(pos.relative(d)).canBeReplaced()) {
                            hasNeighbor = true
                            break
                        }
                    }
                    if (!hasNeighbor) continue

                    val box = AABB(pos.above()).inflate(0.0, 1.0, 0.0)
                    var blocked = false
                    for (entity in world.getEntities(null as Entity?, box)) {
                        if (entity is EndCrystal) continue
                        blocked = true
                        break
                    }
                    if (blocked) continue

                    val crystalPos = Vec3(pos.x + 0.5, pos.y + 1.0, pos.z + 0.5)
                    val score = scorePlacement(crystalPos, target) ?: continue
                    if (score > bestScore) {
                        bestScore = score
                        bestPos = pos
                    }
                }
            }
        }

        return bestPos
    }

    private fun findUnderminePos(target: Player): BlockPos? {
        val playerPos = player.blockPosition()
        var bestPos: BlockPos? = null
        var bestScore = Float.NEGATIVE_INFINITY

        val r = ceil(range).toInt()

        for (x in -r..r) {
            for (y in -3..2) {
                for (z in -r..r) {
                    val pos = playerPos.offset(x, y, z)

                    if (player.position().distanceTo(pos.center) > range) continue

                    val state = world.getBlockState(pos)
                    if (state.isAir) continue
                    if (state.`is`(Blocks.OBSIDIAN)) continue
                    if (state.`is`(Blocks.BEDROCK)) continue
                    if (state.getDestroySpeed(world, pos) < 0) continue

                    val below = pos.below()
                    var useful = false

                    if (world.getBlockState(below).`is`(Blocks.OBSIDIAN) ||
                        world.getBlockState(below).`is`(Blocks.BEDROCK)
                    ) {
                        val above = pos.above()
                        if (world.getBlockState(above).isAir || pos == below.above(2)) {
                            useful = true
                        }
                    }

                    if (!useful && world.getBlockState(below).canBeReplaced()) {
                        useful = world.getBlockState(pos.above()).isAir
                    }

                    val twoBelow = pos.below(2)
                    if (!useful && (world.getBlockState(twoBelow).`is`(Blocks.OBSIDIAN) ||
                            world.getBlockState(twoBelow).`is`(Blocks.BEDROCK))
                    ) {
                        if (world.getBlockState(pos.below()).isAir) {
                            useful = true
                        }
                    }

                    if (!useful) continue

                    val obsBase = if (world.getBlockState(below).`is`(Blocks.OBSIDIAN) ||
                        world.getBlockState(below).`is`(Blocks.BEDROCK)
                    ) below else pos
                    val crystalPos = Vec3(obsBase.x + 0.5, obsBase.y + 1.0, obsBase.z + 0.5)

                    val score = scorePlacement(crystalPos, target) ?: continue
                    if (score > bestScore) {
                        bestScore = score
                        bestPos = pos
                    }
                }
            }
        }

        return bestPos
    }

    /**
     * Shared scoring used by all place candidates. Returns null if the candidate
     * is filtered out (low damage, hurts a friend, or unsafe self damage).
     */
    private fun scorePlacement(crystalPos: Vec3, target: Player): Float? {
        val targetDamage = calculateDamage(crystalPos, target)
        if (targetDamage < minDamage) return null

        if (antiFriend && wouldHurtFriend(crystalPos)) return null

        if (noPlayer) {
            val selfDamage = calculateDamage(crystalPos, player)
            val health = player.health + player.absorptionAmount

            if (selfDamage >= health - 2.0f) return null
            if (selfDamage > maxSelfDamage) return null

            return targetDamage - selfDamage * 0.5f
        }

        return targetDamage
    }

    private fun mineBlock(pos: BlockPos) {
        aimAt(pos.center)

        network.send(
            net.minecraft.network.protocol.game.ServerboundPlayerActionPacket(
                net.minecraft.network.protocol.game.ServerboundPlayerActionPacket.Action.START_DESTROY_BLOCK,
                pos, Direction.UP
            )
        )
        network.send(
            net.minecraft.network.protocol.game.ServerboundPlayerActionPacket(
                net.minecraft.network.protocol.game.ServerboundPlayerActionPacket.Action.STOP_DESTROY_BLOCK,
                pos, Direction.UP
            )
        )
        player.swing(InteractionHand.MAIN_HAND)
    }

    /**
     * Vanilla-accurate end-crystal damage (exposure raycast + armor/resistance/protection)
     * via LiquidBounce's [getDamageFromExplosion]. Crystal explosion power is 6.
     */
    private fun calculateDamage(crystalPos: Vec3, target: Player): Float =
        target.getDamageFromExplosion(crystalPos, power = 6f)

    private fun wouldHurtFriend(crystalPos: Vec3): Boolean {
        for (p in world.players()) {
            if (p === player) continue
            if (!FriendManager.isFriend(p)) continue

            val friendDamage = calculateDamage(crystalPos, p)
            if (friendDamage > 4.0f) return true
        }
        return false
    }

    private fun canPlaceCrystal(pos: BlockPos): Boolean {
        val state = world.getBlockState(pos)
        if (!state.`is`(Blocks.OBSIDIAN) && !state.`is`(Blocks.BEDROCK)) {
            return false
        }

        if (!world.getBlockState(pos.above()).isAir) return false
        if (!world.getBlockState(pos.above(2)).isAir) return false

        val box = AABB(pos.above()).inflate(0.0, 1.0, 0.0)
        for (entity in world.getEntities(null as Entity?, box)) {
            if (entity is EndCrystal) continue
            return false
        }

        return true
    }

    private fun placeCrystal(pos: BlockPos) {
        val offhand = player.offhandItem.`is`(Items.END_CRYSTAL)
        val mainhand = player.mainHandItem.`is`(Items.END_CRYSTAL)
        if (!offhand && !mainhand) return

        val hand = if (offhand) InteractionHand.OFF_HAND else InteractionHand.MAIN_HAND

        val hitVec = Vec3(pos.x + 0.5, pos.y + 1.0, pos.z + 0.5)
        val hitResult = BlockHitResult(hitVec, Direction.UP, pos, false)

        interaction.useItemOn(player, hand, hitResult)
        player.swing(hand)
    }

    private fun placeBlock(pos: BlockPos, slot: Int) {
        var neighbor: BlockPos? = null
        var side: Direction? = null

        for (d in Direction.values()) {
            val p = pos.relative(d)
            if (!world.getBlockState(p).canBeReplaced()) {
                neighbor = p
                side = d.opposite
                break
            }
        }

        if (neighbor == null || side == null) return

        val prevSlot = player.inventory.selectedSlot
        player.inventory.selectedSlot = slot

        val hitVec = Vec3.atCenterOf(neighbor).add(
            side.stepX * 0.5,
            side.stepY * 0.5,
            side.stepZ * 0.5
        )

        aimAt(hitVec)

        val hit = BlockHitResult(hitVec, side, neighbor, false)
        interaction.useItemOn(player, InteractionHand.MAIN_HAND, hit)
        player.swing(InteractionHand.MAIN_HAND)

        player.inventory.selectedSlot = prevSlot
    }

    private fun attackCrystal(crystal: EndCrystal) {
        if (throughWalls) {
            // Packet-based attack ignores reach/wall checks (the wyvern "through walls" path)
            attackEntity(crystal, SwingMode.HIDE_BOTH)
        } else {
            interaction.attack(player, crystal)
        }
        player.swing(InteractionHand.MAIN_HAND)
    }

    private fun hasCrystalInHand(): Boolean =
        player.offhandItem.`is`(Items.END_CRYSTAL) || player.mainHandItem.`is`(Items.END_CRYSTAL)

    private fun switchToCrystal() {
        if (player.offhandItem.`is`(Items.END_CRYSTAL)) return

        for (i in 0..<9) {
            if (player.inventory.getItem(i).`is`(Items.END_CRYSTAL)) {
                if (!crystalSlotSwapped) {
                    oldSlot = player.inventory.selectedSlot
                    crystalSlotSwapped = true
                }
                player.inventory.selectedSlot = i
                return
            }
        }
    }

    private fun restoreSlot() {
        if (crystalSlotSwapped && oldSlot != -1) {
            player.inventory.selectedSlot = oldSlot
            crystalSlotSwapped = false
        }
    }

    private fun findHotbarSlot(item: net.minecraft.world.item.Item): Int {
        for (i in 0..<9) {
            if (player.inventory.getItem(i).item == item) {
                return i
            }
        }
        return -1
    }

    private fun aimAt(vec: Vec3) {
        lastAimTick = mc.player?.tickCount ?: lastAimTick
        RotationManager.setRotationTarget(
            Rotation.lookingAt(point = vec, from = player.eyePosition),
            valueGroup = rotations,
            priority = Priority.IMPORTANT_FOR_PLAYER_LIFE,
            provider = this
        )
    }

}
