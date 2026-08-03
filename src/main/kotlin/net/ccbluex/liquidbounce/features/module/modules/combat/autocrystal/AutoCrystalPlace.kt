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
package net.ccbluex.liquidbounce.features.module.modules.combat.autocrystal

import net.ccbluex.liquidbounce.features.module.modules.combat.autocrystal.ModuleAutoCrystal.HitFactor
import net.ccbluex.liquidbounce.features.module.modules.combat.autocrystal.ModuleAutoCrystal.MultiPoint
import net.ccbluex.liquidbounce.features.module.modules.combat.autocrystal.ModuleAutoCrystal.PlaceCandidate
import net.ccbluex.liquidbounce.features.module.modules.world.speedmine.ModuleSpeedMine
import net.ccbluex.liquidbounce.utils.entity.explosionDamageBreakdown
import net.ccbluex.liquidbounce.utils.block.SwingMode
import net.minecraft.core.BlockPos
import net.minecraft.core.Direction
import net.minecraft.world.InteractionHand
import net.minecraft.world.entity.Entity
import net.minecraft.world.entity.boss.enderdragon.EndCrystal
import net.minecraft.world.entity.item.ItemEntity
import net.minecraft.world.entity.player.Player
import net.minecraft.world.item.Items
import net.minecraft.world.level.ClipContext
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.phys.AABB
import net.minecraft.world.phys.BlockHitResult
import net.minecraft.world.phys.HitResult
import net.minecraft.world.phys.Vec3
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.min

// ── Place scan ───────────────────────────────────────────────────────────

/**
 * Synchronous cube scan of ±[range] around the eye pos for crystal place positions
 * (OpenMio method_1128, without the async thread). Every position is validated
 * ([canPlaceCrystal]), raytraced ([isVisible] multipoint, wall-range fallback) and
 * damage-evaluated against every valid player; the best (position, target) pair wins,
 * preferring directly-visible positions over wall-range-only ones.
 */
internal fun ModuleAutoCrystal.findBestPlacePos(): PlaceCandidate? {
    val eyePos = player.eyePosition
    val center = BlockPos.containing(eyePos)
    val r = ceil(range).toInt()

    // Grim FarPlace: placements are gated by the distance to the clicked block's BOX (not
    // the candidate center); Grim's threshold sits on blockInteractionRange (4.5).
    val maxClickDist = min(range, player.blockInteractionRange().toFloat() - 0.05f)
    val maxClickDistSq = maxClickDist * maxClickDist

    var best: PlaceCandidate? = null

    for (x in -r..r) {
        for (y in -r..r) {
            for (z in -r..r) {
                val pos = center.offset(x, y, z)
                val eyeDist = eyePos.distanceTo(pos.center)
                if (eyeDist > range) continue

                if (AABB(pos).distanceToSqr(eyePos) > maxClickDistSq) continue

                // Grim PositionPlace: the clicked UP face of the base must be geometrically
                // visible from the eye (its top cannot be above the eye).
                if (eyePos.y < pos.y + 1.0) continue

                if (awaitingDrop.containsKey(pos)) continue
                if (awaitingDrop.containsKey(pos.above())) continue

                if (!canPlaceCrystal(pos)) continue

                val visible = isVisible(pos)
                if (!visible && eyeDist > wallRange && !forcePlace) continue

                val crystalPos = crystalPos(pos)
                if (friendWouldDie(crystalPos)) continue

                // Per-target damage evaluation (OpenMio method_4): best player for this pos.
                for (candidateTarget in world.players()) {
                    if (!isValidTarget(candidateTarget)) continue

                    val targetDamage = calculatePlaceDamage(crystalPos, candidateTarget)
                    val selfDamage = calculateDamage(crystalPos, player)
                    if (rejectsByDamage(candidateTarget, selfDamage, targetDamage, isPlace = true)) {
                        continue
                    }

                    val existing = best
                    if (existing == null || preferCandidate(targetDamage, visible, existing)) {
                        best = PlaceCandidate(pos, candidateTarget, targetDamage, wallOnly = !visible)
                        debugDamageBreakdown(crystalPos, candidateTarget, targetDamage)
                    }
                }
            }
        }
    }

    return best
}

/** Visible positions beat wall-range-only ones; within one tier, higher damage wins. */
internal fun ModuleAutoCrystal.preferCandidate(damage: Float, visible: Boolean, current: PlaceCandidate): Boolean {
    if (visible != !current.wallOnly) {
        return visible
    }
    return damage > current.damage
}

/**
 * BasePlace scan (OpenMio OBSIDIAN branch): a replaceable position with a solid neighbor
 * and room for the crystal on top, used when no real base exists.
 */
internal fun ModuleAutoCrystal.findBasePlacePos(): PlaceCandidate? {
    val eyePos = player.eyePosition
    val center = BlockPos.containing(eyePos)
    val r = ceil(range).toInt()

    // Grim FarPlace: same clicked-block-box gate as in [findBestPlacePos].
    val maxClickDist = min(range, player.blockInteractionRange().toFloat() - 0.05f)
    val maxClickDistSq = maxClickDist * maxClickDist

    var best: PlaceCandidate? = null

    for (x in -r..r) {
        for (y in -r..r) {
            for (z in -r..r) {
                val pos = center.offset(x, y, z)
                val eyeDist = eyePos.distanceTo(pos.center)
                if (eyeDist > range) continue

                if (AABB(pos).distanceToSqr(eyePos) > maxClickDistSq) continue

                // Grim PositionPlace: the crystal placed on this base later clicks its UP
                // face, which must be geometrically visible from the eye.
                if (eyePos.y < pos.y + 1.0) continue

                if (awaitingDrop.containsKey(pos)) continue
                if (awaitingDrop.containsKey(pos.above())) continue

                if (!canPlaceBaseBlock(pos)) continue

                val visible = isVisible(pos)
                if (!visible && eyeDist > wallRange && !forcePlace) continue

                val crystalPos = crystalPos(pos)
                if (friendWouldDie(crystalPos)) continue

                for (candidateTarget in world.players()) {
                    if (!isValidTarget(candidateTarget)) continue

                    // Don't build bases floating high above the target (OpenMio method_4).
                    if (pos.y > candidateTarget.y + 2.8) continue

                    val targetDamage = calculatePlaceDamage(crystalPos, candidateTarget)
                    val selfDamage = calculateDamage(crystalPos, player)
                    if (rejectsByDamage(candidateTarget, selfDamage, targetDamage, isPlace = true)) {
                        continue
                    }

                    val existing = best
                    if (existing == null || preferCandidate(targetDamage, visible, existing)) {
                        best = PlaceCandidate(pos, candidateTarget, targetDamage, wallOnly = !visible)
                        debugDamageBreakdown(crystalPos, candidateTarget, targetDamage)
                    }
                }
            }
        }
    }

    return best
}

internal fun ModuleAutoCrystal.findUnderminePos(target: Player): BlockPos? {
    val eyePos = player.eyePosition
    val center = BlockPos.containing(eyePos)
    var bestPos: BlockPos? = null
    var bestDamage = Float.NEGATIVE_INFINITY

    val r = ceil(range).toInt()

    for (x in -r..r) {
        for (y in -3..2) {
            for (z in -r..r) {
                val pos = center.offset(x, y, z)

                if (awaitingDrop.containsKey(pos)) continue

                if (eyePos.distanceTo(pos.center) > range) continue

                // Grim FarBreak (experimental): dig packets on blocks whose box is beyond
                // blockInteractionRange are flagged — same box-distance clamp as placeBlock.
                if (experimentalChecks) {
                    val maxDigDist = player.blockInteractionRange() - 0.05
                    if (AABB(pos).distanceToSqr(eyePos) > maxDigDist * maxDigDist) continue
                }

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
                val crystalPos = crystalPos(obsBase)

                if (!hasLineOfSight(eyePos, crystalPos) && eyePos.distanceTo(crystalPos) > wallRange) {
                    continue
                }

                val targetDamage = calculatePlaceDamage(crystalPos, target)
                val selfDamage = calculateDamage(crystalPos, player)
                if (rejectsByDamage(target, selfDamage, targetDamage, isPlace = true)) continue

                if (targetDamage > bestDamage) {
                    bestDamage = targetDamage
                    bestPos = pos
                }
            }
        }
    }

    return bestPos
}

// ── Validators (OpenMio Class_0794 / Class_1035 ports) ───────────────────

/**
 * Crystal place validator: obsidian/bedrock base, air (or fire, which is destroyed right
 * before placing) above, optional 1.12 two-air rule, and no entity intersecting the
 * crystal box — except crystals inside our break range (detonated first) and drops from a
 * base SpeedMine just broke.
 */
internal fun ModuleAutoCrystal.canPlaceCrystal(pos: BlockPos): Boolean {
    val state = world.getBlockState(pos)
    if (!state.`is`(Blocks.OBSIDIAN) && !state.`is`(Blocks.BEDROCK)) {
        return false
    }

    val above = world.getBlockState(pos.above())
    if (!above.isAir && !above.`is`(Blocks.FIRE)) return false

    // 1.12-style placements need two air blocks above the base.
    if (oneDotTwelve && !world.getBlockState(pos.above(2)).isAir) return false

    val box = AABB(pos.above()).inflate(0.0, 1.0, 0.0)
    for (entity in world.getEntities(null as Entity?, box)) {
        if (entity is EndCrystal &&
            player.eyePosition.distanceToSqr(entity.position()) <= range * range
        ) {
            continue
        }
        if (entity is ItemEntity &&
            (awaitingDrop.containsKey(pos) || awaitingDrop.containsKey(pos.below()))
        ) {
            continue
        }
        return false
    }

    return true
}

/** BasePlace validator: replaceable, two air above, a solid neighbor and a free crystal box. */
internal fun ModuleAutoCrystal.canPlaceBaseBlock(pos: BlockPos): Boolean {
    if (!world.getBlockState(pos).canBeReplaced()) return false
    if (!world.getBlockState(pos.above()).isAir) return false
    if (!world.getBlockState(pos.above(2)).isAir) return false

    var hasNeighbor = false
    for (d in Direction.values()) {
        if (!world.getBlockState(pos.relative(d)).canBeReplaced()) {
            hasNeighbor = true
            break
        }
    }
    if (!hasNeighbor) return false

    val box = AABB(pos.above()).inflate(0.0, 1.0, 0.0)
    for (entity in world.getEntities(null as Entity?, box)) {
        if (entity is EndCrystal) continue
        return false
    }

    return true
}

internal fun ModuleAutoCrystal.crystalPos(pos: BlockPos): Vec3 = Vec3(pos.x + 0.5, pos.y + 1.0, pos.z + 0.5)

// ── Visibility (OpenMio Class_1225 ports) ────────────────────────────────

/** Multipoint raytrace: any sample point on the base block visible from the eye pos. */
internal fun ModuleAutoCrystal.isVisible(pos: BlockPos): Boolean {
    val eyePos = player.eyePosition
    val base = Vec3.atLowerCornerOf(pos)

    return multiPoint.offsets.any { offset ->
        var point = base.add(offset)
        // X4 traces the top corners instead when we look down onto the block (OpenMio).
        if (multiPoint == MultiPoint.X4 && eyePos.y > pos.y + 1.0) {
            point = point.add(0.0, 0.9, 0.0)
        }
        val result = world.clip(
            ClipContext(eyePos, point, ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, player)
        )
        // A ray ending inside the base block hits its face — that counts as visible.
        result.type == HitResult.Type.MISS ||
            (result.type == HitResult.Type.BLOCK && result.blockPos == pos)
    }
}

internal fun ModuleAutoCrystal.hasLineOfSight(from: Vec3, to: Vec3): Boolean {
    val result = player.level().clip(
        ClipContext(from, to, ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, player)
    )
    return result.type == HitResult.Type.MISS
}

// ── Actions ──────────────────────────────────────────────────────────────

/**
 * Places a crystal on [pos]: silent swap to crystals if needed, vanilla sequenced
 * interact, swing, swap back (deferred to the next tick, Grim PacketOrderE). The vanilla
 * [interaction.useItemOn] call wraps the interact packet in `startPrediction`, so the
 * sequence id is always correct (Grim BadPackets).
 */
/**
 * [sequentialPair] marks the re-place that follows an instant break inside one tick-window:
 * the attack already consumed this window's wall-clock budget, so the pair skips [rateLimit]
 * - otherwise the sequential re-place can never fire at all (the 20 ms floor always rejects
 * the second action of the pair). Grim only flags a same-window attack+place under
 * experimental checks, where the [ModuleAutoCrystal.actedThisTick] gate below forbids the
 * pair anyway.
 */
internal fun ModuleAutoCrystal.placeCrystal(pos: BlockPos, sequentialPair: Boolean = false): Boolean {
    // Grim PacketOrderJ / MultiPlace (experimental): one action per tick-window.
    if (experimentalChecks && actedThisTick) return false

    // Grim PacketOrderI / MultiActionsF (experimental): SpeedMine's dig packets share
    // this tick-window — timestamp-based, because the two modules' handler order is
    // undefined (< 40 ms = same window; adjacent ticks are 50 ms apart).
    if (experimentalChecks && System.currentTimeMillis() - ModuleSpeedMine.lastBlockActionMs < 40L) {
        return false
    }

    // Hit position on the top face of the base (OpenMio raytraces a 3x3x3 grid of faces
    // for the closest legit hit vec; the top face is the common case and kept simple).
    val hitVec = Vec3(pos.x + 0.5, pos.y + 1.0, pos.z + 0.5)

    if (!placementAimReady(pos, hitVec)) return false

    // Grim DuplicateRotPlace (experimental): flags a place when the rotation update in the
    // place's tick-window has a raw |Δyaw| > 2° AND that delta equals the delta of the
    // previous place's window within 1e-4. Tracked per outgoing look packet in
    // [packetHandler]; only applies when a look packet actually went out since the last
    // place (Grim's `rotated` flag).
    val lastPlaceDelta = lastPlaceYawDelta
    if (experimentalChecks && lookSinceLastPlace && wireYawDelta > 2.0f && lastPlaceDelta != null &&
        abs(wireYawDelta - lastPlaceDelta) < 1.0e-4f
    ) {
        return false
    }
    if (!sequentialPair && !rateLimit()) return false

    val prevSlot = player.inventory.selectedSlot
    var swappedIn = false
    var hand = getCrystalHand()
    if (hand == null) {
        val slot = findHotbarSlot(Items.END_CRYSTAL)
        if (slot == -1) return false
        silentSwap(slot)
        hand = InteractionHand.MAIN_HAND
        swappedIn = true
    }

    interaction.useItemOn(player, hand, BlockHitResult(hitVec, Direction.UP, pos, false))
    // Vanilla swings AFTER the interact packet; HIDE_CLIENT sends the swing packet without
    // playing the client-side animation.
    SwingMode.HIDE_CLIENT.swing(hand)

    // Defer the swap-back to the start of the next tick: a held-item-change in the same
    // tick-window AFTER a place is flagged by Grim PacketOrderE. Offhand placements never
    // swapped in, so they owe nothing.
    if (swapBack && swappedIn) {
        pendingSwapBackSlot = prevSlot
    }

    actedThisTick = true // one action per tick-window (Grim PacketOrderJ / MultiPlace)
    // Grim DuplicateRotPlace (experimental): record this window's delta only when a look
    // packet actually went out (Grim's `rotated` flag), then consume it.
    if (lookSinceLastPlace) lastPlaceYawDelta = wireYawDelta
    lookSinceLastPlace = false

    // With ExperimentalChecks on, HitFactor stays off even if the user enabled it: attacks
    // on unspawned entity ids are flagged AND cancelled by Grim BadPacketsW, and the burst
    // can put 2 attacks into one tick-window (Grim MultiInteractA, experimental).
    if (HitFactor.enabled && !experimentalChecks) {
        hitFactorAttacks()
    }
    return true
}

/**
 * Raytrace discipline for placements, same as the attack's: aim, then only act once the
 * rotation already ON THE WIRE raytraces the clicked block — the ray Grim's RotationPlace
 * validates. Steady state stays instant (after a break the wire rotation rests on the base's
 * top face, which lies on the base box); a fresh position aims now and places next tick,
 * once the aim has actually reached the server. ExperimentalChecks additionally requires the
 * tighter point-settle, for DuplicateRotPlace-class scrutiny.
 */
private fun ModuleAutoCrystal.placementAimReady(clicked: BlockPos, hitVec: Vec3): Boolean {
    if (!rotatePlace) return true
    aimAt(hitVec)
    return rotationIntersects(AABB(clicked)) && !(experimentalChecks && !rotationSettledAt(hitVec))
}

/** BasePlace: place an obsidian block against the best eligible solid neighbor face. */
internal fun ModuleAutoCrystal.placeBlock(pos: BlockPos, slot: Int): Boolean {
    // Grim PacketOrderJ / MultiPlace (experimental): one action per tick-window.
    if (experimentalChecks && actedThisTick) return false

    // Grim PacketOrderI / MultiActionsF (experimental): SpeedMine's dig packets share
    // this tick-window — timestamp-based, because the two modules' handler order is
    // undefined (< 40 ms = same window; adjacent ticks are 50 ms apart).
    if (experimentalChecks && System.currentTimeMillis() - ModuleSpeedMine.lastBlockActionMs < 40L) {
        return false
    }

    val eyePos = player.eyePosition
    val maxClickDistSq = (player.blockInteractionRange() - 0.05) * (player.blockInteractionRange() - 0.05)

    // Evaluate all six faces (Grim PositionPlace / FarPlace): a face is eligible only when
    // the eye is on the outer side of its plane and the clicked neighbor's box is within
    // click range; among eligible faces the one nearest to the eye wins.
    var neighbor: BlockPos? = null
    var side: Direction? = null
    var bestDistSq = Double.MAX_VALUE

    for (d in Direction.values()) {
        val p = pos.relative(d)
        if (world.getBlockState(p).canBeReplaced()) continue

        val face = d.opposite
        val faceCenter = Vec3.atCenterOf(p).add(
            face.stepX * 0.5,
            face.stepY * 0.5,
            face.stepZ * 0.5
        )
        val outside = face.stepX * (eyePos.x - faceCenter.x) +
            face.stepY * (eyePos.y - faceCenter.y) +
            face.stepZ * (eyePos.z - faceCenter.z)
        if (outside <= 0.0) continue

        if (AABB(p).distanceToSqr(eyePos) > maxClickDistSq) continue

        val distSq = eyePos.distanceToSqr(faceCenter)
        if (distSq < bestDistSq) {
            bestDistSq = distSq
            neighbor = p
            side = face
        }
    }

    if (neighbor == null || side == null) return false

    val hitVec = Vec3.atCenterOf(neighbor).add(
        side.stepX * 0.5,
        side.stepY * 0.5,
        side.stepZ * 0.5
    )

    if (!placementAimReady(neighbor, hitVec)) return false

    // Grim DuplicateRotPlace (experimental) — same repeated post-place yaw-delta gate as
    // in [placeCrystal].
    val lastPlaceDelta = lastPlaceYawDelta
    if (experimentalChecks && lookSinceLastPlace && wireYawDelta > 2.0f && lastPlaceDelta != null &&
        abs(wireYawDelta - lastPlaceDelta) < 1.0e-4f
    ) {
        return false
    }
    if (!rateLimit()) return false

    val prevSlot = player.inventory.selectedSlot
    silentSwap(slot)
    interaction.useItemOn(player, InteractionHand.MAIN_HAND, BlockHitResult(hitVec, side, neighbor, false))
    SwingMode.HIDE_CLIENT.swing(InteractionHand.MAIN_HAND)
    // Deferred swap-back (Grim PacketOrderE), flushed at the start of the next tick.
    if (swapBack) {
        pendingSwapBackSlot = prevSlot
    }
    actedThisTick = true // one action per tick-window (Grim PacketOrderJ / MultiPlace)
    // Grim DuplicateRotPlace (experimental) tracking — same as in [placeCrystal].
    if (lookSinceLastPlace) lastPlaceYawDelta = wireYawDelta
    lookSinceLastPlace = false
    return true
}

/**
 * Chat-prints the damage breakdown for a chosen place candidate, throttled to ~1/s. Shows every
 * factor (raw, exposure, armor, prot/blast levels, resistance, and the value after each step) so a
 * gate that looks wrong can be traced to the exact term instead of guessed at.
 */
private fun ModuleAutoCrystal.debugDamageBreakdown(crystalPos: Vec3, target: Player, placeDamage: Float) {
    if (!debugDamage) return
    val now = System.currentTimeMillis()
    if (now - lastDamageDebugMs < 1000L) return
    lastDamageDebugMs = now

    val b = target.explosionDamageBreakdown(crystalPos, power = 6f)
    net.ccbluex.liquidbounce.utils.client.chat(
        ("§8[AutoCrystal] §7%s §8| raw §f%.1f §8exp §f%.2f §8diff §f%s→%.1f §8armor §f%d/%.1f " +
            "§8prot §f%d §8blast §f%d §8res §f%d §8| armor→§f%.1f §8ench→§f%.1f §8place→§f%.1f")
            .format(
                target.gameProfile.name, b.raw, b.exposure, b.difficulty, b.afterDifficulty,
                b.armor, b.toughness, b.protection, b.blastProtection, b.resistanceAmplifier,
                b.afterArmor, b.afterEnchants, placeDamage
            ),
        this
    )
}
