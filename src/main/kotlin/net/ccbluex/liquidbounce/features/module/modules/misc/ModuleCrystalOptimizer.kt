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
package net.ccbluex.liquidbounce.features.module.modules.misc

import net.ccbluex.liquidbounce.config.types.list.Tagged
import net.ccbluex.liquidbounce.event.events.GameTickEvent
import net.ccbluex.liquidbounce.event.events.PlayerInteractEntityEvent
import net.ccbluex.liquidbounce.event.events.WorldRenderEvent
import net.ccbluex.liquidbounce.event.handler
import net.ccbluex.liquidbounce.features.module.ClientModule
import net.ccbluex.liquidbounce.features.module.ModuleCategories
import net.ccbluex.liquidbounce.render.drawBox
import net.ccbluex.liquidbounce.render.engine.type.Color4b
import net.ccbluex.liquidbounce.render.renderEnvironmentForWorld
import net.ccbluex.liquidbounce.render.withPositionRelativeToCamera
import net.ccbluex.liquidbounce.utils.aiming.RotationManager
import net.ccbluex.liquidbounce.utils.aiming.RotationsValueGroup
import net.ccbluex.liquidbounce.utils.aiming.data.Rotation
import net.ccbluex.liquidbounce.utils.block.SwingMode
import net.ccbluex.liquidbounce.utils.combat.attackEntity
import net.ccbluex.liquidbounce.utils.kotlin.Priority
import net.ccbluex.liquidbounce.utils.raytracing.isLookingAtEntity
import net.minecraft.core.BlockPos
import net.minecraft.world.InteractionHand
import net.minecraft.world.entity.boss.enderdragon.EndCrystal
import net.minecraft.world.item.Items
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.phys.AABB
import net.minecraft.world.phys.BlockHitResult
import net.minecraft.world.phys.HitResult
import net.minecraft.world.phys.Vec3
import net.minecraft.world.phys.shapes.CollisionContext

/**
 * CrystalOptimizer module
 *
 * Spams end crystals and detonates them while the use key is held down.
 *
 * Ported from the wyvern client (CrystalOptimizer).
 */
object ModuleCrystalOptimizer : ClientModule("CrystalOptimizer", ModuleCategories.MISC) {

    private val breakDelay by int("BreakDelay", 0, 0..10)
    private val placeDelay by int("PlaceDelay", 0, 0..10)
    private val maxBreakPerTick by int("MaxBreakPerTick", 2, 1..5)
    private val wallBypass by boolean("WallBypass", true)

    /**
     * How a spawned crystal is allowed to be detonated:
     *
     * - [ExplodeMode.RAYTRACE]: the crystal only explodes when the player's ACTUAL crosshair
     *   ray (real client rotation - exactly what the server already receives) intersects the
     *   crystal hitbox. [throughBlocks] optionally drops the line-of-sight requirement.
     * - [ExplodeMode.ROTATE]: silently rotates ([rotations]) to the point of the crystal
     *   hitbox nearest to the eyes and only attacks once the SERVER-side rotation ray
     *   actually intersects the hitbox.
     *
     * GRIM-SAFETY: in both modes the attack only fires when the rotation the server knows
     * about (client rotation in Raytrace, [RotationManager.serverRotation] in Rotate) hits
     * the crystal hitbox within vanilla entity interaction range - consistent with Grim's
     * hitbox/reach analysis. Rotations go through [RotationManager] (wrap/modulo and
     * movement correction handled centrally); the attack itself uses the sanctioned
     * [attackEntity] util, so the packet order stays the vanilla attack -> MAIN_HAND swing
     * (also with the crystal in the offhand - PacketOrderB, see the break loop). No
     * extra packets are sent and the placement path is untouched.
     */
    private val explodeMode by enumChoice("ExplodeMode", ExplodeMode.RAYTRACE)

    /** Raytrace mode only: also explode crystals the crosshair reaches through blocks. */
    private val throughBlocks by boolean("ThroughBlocks", false)

    /** Rotate mode only: how the silent rotation to the crystal hitbox behaves. */
    private val rotations = tree(RotationsValueGroup(this))

    private val obsidianEsp by boolean("ObsidianESP", true)
    private val espRange by int("ESPRange", 10, 5..30)

    @Suppress("unused")
    private enum class ExplodeMode(override val tag: String) : Tagged {
        RAYTRACE("Raytrace"),
        ROTATE("Rotate"),
    }

    private var breakTimer = 0
    private var placeTimer = 0

    override fun onEnabled() {
        breakTimer = 0
        placeTimer = 0
        super.onEnabled()
    }

    @Suppress("unused")
    private val tickHandler = handler<GameTickEvent> {
        if (!mc.options.keyUse.isDown) {
            return@handler
        }

        val isMainHand = player.mainHandItem.item == Items.END_CRYSTAL
        val isOffHand = player.offhandItem.item == Items.END_CRYSTAL
        if (!isMainHand && !isOffHand) {
            return@handler
        }

        var hitResult: BlockHitResult? = null

        if (wallBypass) {
            // No farther than the block interaction range: Grim's RotationPlace (LIVE) casts its rays exactly that long
            // (`RotationPlace.java:120-129`, `BLOCK_INTERACTION_RANGE`) and FarPlace (LIVE) caps there too; the fixed
            // 5.0 this used to pass clicked obsidian up to half a block beyond both.
            hitResult = customRayTrace(player.blockInteractionRange())
        }

        if (hitResult == null) {
            val standardHit = mc.hitResult
            if (standardHit is BlockHitResult && standardHit.type == HitResult.Type.BLOCK) {
                hitResult = standardHit
            }
        }

        if (hitResult == null) {
            return@handler
        }

        val blockPos = hitResult.blockPos
        val block = world.getBlockState(blockPos).block
        if (block != Blocks.OBSIDIAN && block != Blocks.BEDROCK) {
            return@handler
        }

        val maxBreaks = maxBreakPerTick

        val crystalPos = blockPos.above()
        val crystalBox = AABB(crystalPos).inflate(0.5)

        if (breakTimer >= breakDelay) {
            val crystals = world.getEntitiesOfClass(EndCrystal::class.java, crystalBox) { it.isAlive }
            crystals.sortBy { it.distanceToSqr(player) }

            var broken = 0

            for (crystal in crystals) {
                if (!canExplode(crystal)) {
                    continue
                }

                // The attack swing is the MAIN hand whatever hand holds the crystal, as in vanilla
                // (`Minecraft.startAttack`, `Minecraft.java:1730` on 26.1.2, `:1677-1679` on 1.21.11), and
                // [attackEntity] sends it after the attack packet (before it on a 1.8 protocol). It used to be
                // `HIDE_BOTH` plus a swing of the crystal's hand: with the crystal in the OFFHAND that left the
                // attack with no main-hand ANIMATION, which Grim's PacketOrderB (LIVE) flags on the next non-async
                // packet - the offhand ANIMATION itself (`PacketOrderB.java:69-73`; only a MAIN_HAND animation
                // counts, `:36-41`) - and every later attack with no main-hand swing since the previous one is
                // flagged AND cancelled (`:83-88`), e.g. the second crystal of the tick at MaxBreakPerTick 2.
                attackEntity(crystal, SwingMode.DO_NOT_HIDE)
                broken++
                if (broken >= maxBreaks) {
                    break
                }
            }

            if (broken > 0) {
                breakTimer = 0
            }
        } else {
            breakTimer++
        }

        if (placeTimer >= placeDelay) {
            if (world.isEmptyBlock(crystalPos) &&
                world.isEmptyBlock(crystalPos.above()) &&
                world.getEntitiesOfClass(EndCrystal::class.java, crystalBox) { it.isAlive }.isEmpty()
            ) {
                val hand = if (isOffHand) InteractionHand.OFF_HAND else InteractionHand.MAIN_HAND
                interaction.useItemOn(player, hand, hitResult)
                player.swing(hand)
                placeTimer = 0
            }
        } else {
            placeTimer++
        }
    }

    /**
     * Kills the stray offhand entity interaction that trips Grim's `PacketOrderD`.
     *
     * While the use key is held the module detonates crystals itself (an ATTACK, which the check
     * exempts), but VANILLA's own held right-click still fires `interactAt` then `interact` on any
     * crystal ENTITY under the crosshair. On 1.26.1+ Grim clears its "saw a main-hand interact" flag
     * after the offhand `INTERACT_AT` and then flags the offhand `INTERACT` that follows. A crystal is
     * not interactable, so cancelling that interaction loses nothing and removes the packet entirely.
     */
    @Suppress("unused")
    private val interactHandler = handler<PlayerInteractEntityEvent> { event ->
        if (event.entity is EndCrystal) {
            event.cancelEvent()
        }
    }

    @Suppress("unused")
    private val renderHandler = handler<WorldRenderEvent> { event ->
        if (!obsidianEsp) {
            return@handler
        }

        val range = espRange
        val playerPos = player.blockPosition()
        val boxColor = Color4b(0, 160, 255, 80)

        renderEnvironmentForWorld(event.matrixStack) {
            for (x in -range..range) {
                for (y in -range..range) {
                    for (z in -range..range) {
                        val pos = playerPos.offset(x, y, z)
                        val block = world.getBlockState(pos).block
                        if (block == Blocks.OBSIDIAN || block == Blocks.BEDROCK) {
                            withPositionRelativeToCamera(Vec3.atLowerCornerOf(pos)) {
                                drawBox(AABB(0.0, 0.0, 0.0, 1.0, 1.0, 1.0), boxColor, null)
                            }
                        }
                    }
                }
            }
        }
    }

    /**
     * Mode gate for detonating [crystal]. Returns true only when the rotation the SERVER
     * effectively sees intersects the crystal hitbox within vanilla entity reach:
     *
     * - Raytrace: the player's real client rotation. The ray must pick the crystal as the
     *   NEAREST pickable entity (natural entity occlusion); without [throughBlocks] it also
     *   needs line of sight (through-walls distance 0).
     * - Rotate: the current [RotationManager.serverRotation]. While it does not intersect
     *   yet, a silent rotation towards the nearest hitbox point is requested and the attack
     *   is postponed to a later tick (aim first, THEN explode - never an attack packet with
     *   a rotation that could not have hit).
     */
    private fun canExplode(crystal: EndCrystal): Boolean {
        val reach = player.entityInteractionRange()

        return when (explodeMode) {
            ExplodeMode.RAYTRACE -> {
                val rotation = Rotation(player.yRot, player.xRot)
                val wallsRange = if (throughBlocks) reach else 0.0
                val hit = isLookingAtEntity(player, crystal, rotation, reach, wallsRange)
                hit != null && hit.entity === crystal
            }

            ExplodeMode.ROTATE -> {
                // Grim traces the hitbox from the rotation it RECEIVED - gate on that one.
                val serverHit = isLookingAtEntity(player, crystal, RotationManager.serverRotation, reach, reach)
                if (serverHit != null && serverHit.entity === crystal) {
                    true
                } else {
                    aimAtNearestHitboxPoint(crystal)
                    false
                }
            }
        }
    }

    /**
     * Requests a silent rotation to the point of [crystal]'s hitbox nearest to the eyes
     * (the eye position clamped into the box - shortest possible aim path).
     */
    private fun aimAtNearestHitboxPoint(crystal: EndCrystal) {
        val eyes = player.eyePosition
        val box = crystal.boundingBox
        val nearestPoint = Vec3(
            eyes.x.coerceIn(box.minX, box.maxX),
            eyes.y.coerceIn(box.minY, box.maxY),
            eyes.z.coerceIn(box.minZ, box.maxZ),
        )

        RotationManager.setRotationTarget(
            Rotation.lookingAt(nearestPoint, eyes),
            considerInventory = false,
            valueGroup = rotations,
            priority = Priority.IMPORTANT_FOR_USAGE_2,
            provider = this,
        )
    }

    /**
     * WallBypass: the first obsidian/bedrock block the look ray passes through within [range], skipping
     * whatever else is in the way, as the hit vanilla's pick would report for THAT block.
     *
     * The hit is the block's own clip of the ray, `VoxelShape.clip(from, to, pos)` on its OUTLINE shape - the
     * per-block step of vanilla's pick (`BlockGetter.clip` -> `clipWithInteractionOverride`,
     * `BlockGetter.java:65-97`; `ClipContext.Block.OUTLINE` -> `getShape(level, pos, context)`,
     * `ClipContext.java:48-50, 58`; the interaction-shape override is empty for a plain `Block`,
     * `BlockBehaviour.java:301-303`). So the face is the one the ray ENTERS through: `AABB.clip` reports a face
     * only for a crossing at `s > 0` moving inwards (`AABB.java:350-365, 388-391`), i.e. a face whose plane
     * the eye is outside of; an eye already inside the block gets the `inside` hit (`VoxelShape.java:168-175`).
     * Grim's PositionPlace (LIVE) flags exactly a face the eye is behind - UP while the eye is below the
     * block's top, and so on (`PositionPlace.java:50-62`), with the eye-inside-the-block case exempt
     * (`:43-46`). The previous code clicked UP whatever the ray entered, which flagged and resynced every
     * WallBypass placement on obsidian whose top is above the eye.
     *
     * A sampled block the ray does not actually clip yields no hit and the march goes on; nothing found means
     * null (the caller then falls back to vanilla's own pick). The block clicked is the one the old code picked
     * (barring a sample on a cell edge the ray only grazes) - the face and the hit location (now on that face,
     * where the old one was a point inside the block) are what differ;
     * the crystal goes on top of the clicked block whatever face is clicked (`EndCrystalItem.useOn`,
     * `EndCrystalItem.java:25-42`).
     */
    private fun customRayTrace(range: Double): BlockHitResult? {
        val start = player.eyePosition
        val dir = player.lookAngle
        val end = start.add(dir.scale(range))

        var d = 0.0
        while (d < range) {
            val posVec = start.add(dir.scale(d))
            val pos = BlockPos.containing(posVec)
            val state = world.getBlockState(pos)
            val block = state.block

            if (block == Blocks.OBSIDIAN || block == Blocks.BEDROCK) {
                val hit = state.getShape(world, pos, CollisionContext.of(player)).clip(start, end, pos)
                if (hit != null) {
                    return hit
                }
            }
            d += 0.08
        }

        return null
    }

}
