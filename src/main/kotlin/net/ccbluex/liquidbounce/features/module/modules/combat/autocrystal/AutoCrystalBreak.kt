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
import net.ccbluex.liquidbounce.features.module.modules.combat.autocrystal.ModuleAutoCrystal.InstantMode
import net.ccbluex.liquidbounce.features.module.modules.combat.autocrystal.ModuleAutoCrystal.SequentialMode
import net.ccbluex.liquidbounce.features.module.modules.world.speedmine.ModuleSpeedMine
import net.ccbluex.liquidbounce.utils.block.SwingMode
import net.ccbluex.liquidbounce.utils.combat.attackEntity
import net.ccbluex.liquidbounce.utils.math.getNearestPoint
import net.minecraft.core.BlockPos
import net.minecraft.network.protocol.game.ServerboundAttackPacket
import net.minecraft.world.InteractionHand
import net.minecraft.world.entity.boss.enderdragon.EndCrystal
import net.minecraft.world.entity.player.Player
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.phys.AABB
import net.minecraft.world.phys.Vec3

// Vanilla/Grim entity reach is 3.0 to the bounding box; keep 2.95 for margin (Grim Reach).
private const val MAX_ATTACK_REACH_SQ = 2.95 * 2.95

// ── Sequential / Instant (spawn-packet discipline) ───────────────────────

/**
 * Drains [pendingSpawns]: instantly re-breaks freshly spawned crystals ([instant]) and
 * sequentially re-places on the freed base ([sequential]) inside the same tick-window.
 * Port of OpenMio's EntitySpawnS2CPacket handler.
 *
 * Spawns that fail only a TRANSIENT gate (rotation not settled, tick-window already used,
 * SpeedMine sharing the window) are re-queued for the next tick instead of discarded -
 * dropping them silently downgraded every such crystal to the slow scan path.
 */
@Suppress("CognitiveComplexMethod", "LongMethod", "ReturnCount", "NestedBlockDepth", "ComplexCondition")
internal fun ModuleAutoCrystal.processPendingSpawns(target: Player) {
    if (instant == InstantMode.NONE && sequential == SequentialMode.NONE) {
        pendingSpawns.clear()
        return
    }

    val now = System.currentTimeMillis()
    val requeue = mutableListOf<ModuleAutoCrystal.PendingSpawn>()

    while (true) {
        val spawn = pendingSpawns.poll() ?: break
        if (!autoBreak && !autoPlace) continue

        // The netty instant path already attacked this id (possibly with a partial failure
        // after the send) — never attack it twice.
        if (recentlyAttacked.containsKey(spawn.id)) continue

        val basePos = BlockPos.containing(spawn.pos).below()

        // Await gate: SpeedMine just broke the base - the crystal pops from the block
        // update on its own, so attacking it would only waste the action-rate budget.
        if (await &&
            (awaitingDrop.containsKey(basePos) || awaitingDrop.containsKey(BlockPos.containing(spawn.pos)))
        ) {
            continue
        }

        val visible = hasLineOfSight(player.eyePosition, spawn.pos)
        if (player.eyePosition.distanceTo(spawn.pos) > (if (visible) range else wallRange)) continue

        // Grim Reach: attack distance is measured eye->bounding-box (Grim's crystal box is
        // pos+-(1,0,1)->(1,2,1)); beyond ~3.0 to the box the attack is flagged and cancelled,
        // so wall range may never extend the attack reach past it.
        val spawnBox = AABB(
            spawn.pos.x - 1.0, spawn.pos.y, spawn.pos.z - 1.0,
            spawn.pos.x + 1.0, spawn.pos.y + 2.0, spawn.pos.z + 1.0
        )
        if (spawnBox.distanceToSqr(player.eyePosition) > MAX_ATTACK_REACH_SQ) continue

        val targetDamage = calculateDamage(spawn.pos, target)
        val selfDamage = calculateDamage(spawn.pos, player)
        if (rejectsByDamage(target, selfDamage, targetDamage, isPlace = false)) continue
        if (balance && targetDamage <= selfDamage && targetDamage < totalHealth(target)) continue

        // STRICT: never instantly re-break the same spot twice in a row; the regular tick
        // scan still handles that crystal.
        if (instant == InstantMode.STRICT && basePos == lastInstantPos) continue

        // Settled-rotation gate (Grim RotationBreak), as a box raytrace: the aim from the
        // place that produced this crystal rests on the base's top face - the bottom face of
        // the crystal box - so the steady-state cycle passes here with zero re-aim ticks.
        if (instant != InstantMode.NONE && autoBreak && rotateBreak && !rotationIntersects(spawnBox)) {
            aimAt(spawn.pos)
            requeueSpawn(requeue, spawn)
            continue
        }

        // Grim MultiInteractA / PacketOrderJ (experimental): an action already went out in
        // this tick-window - retry the spawn next tick.
        if (experimentalChecks && actedThisTick) {
            requeueSpawn(requeue, spawn)
            continue
        }

        // Grim PacketOrderI / MultiActionsF (experimental): SpeedMine's dig packets share
        // this tick-window - timestamp-based, because the two modules' handler order is
        // undefined (< 40 ms = same window; adjacent ticks are 50 ms apart).
        if (experimentalChecks && System.currentTimeMillis() - ModuleSpeedMine.lastBlockActionMs < 40L) {
            requeueSpawn(requeue, spawn)
            continue
        }

        var attacked = false
        if (instant != InstantMode.NONE && autoBreak && rateLimit()) {
            if (rotateBreak) {
                // Refresh the rotation target so it cannot expire mid-work
                // (RotationsValueGroup drops targets after 5 ticks). The refresh aims at the
                // base-top point - the same point the place aims at - so the rotation never
                // flaps between the cycle's phases.
                aimAt(spawn.pos)
            }

            // The spawn packet was already processed during the previous packet pump, so
            // the crystal normally exists client-side and goes through the vanilla attack
            // path; otherwise fall back to a raw id attack (same approach as the
            // crystalaura SubmoduleIdPredict).
            val entity = world.getEntity(spawn.id)
            if (entity is EndCrystal && entity.isAlive) {
                attackEntity(entity, SwingMode.HIDE_CLIENT)
                renderCrystal = entity
            } else if (experimentalChecks) {
                // Grim BadPacketsW (experimental): if the crystal was spawned and removed
                // within the same server tick (another player detonated it), Grim already
                // dropped the id from its entity map - a raw id attack would be flagged AND
                // cancelled, so the fallback stays off.
                continue
            } else {
                network.send(ServerboundAttackPacket(spawn.id))
                SwingMode.HIDE_CLIENT.swing(InteractionHand.MAIN_HAND)
            }

            lastInstantPos = basePos
            awaitPlacePos = basePos
            awaitPlaceTime = now
            attacked = true
            actedThisTick = true // one action per tick-window (Grim PacketOrderJ)
        }

        // Sequential: immediately re-place on the base of the crystal we just broke, inside
        // the same tick-window. The pair is rate-limit-exempt (see [placeCrystal]) - under
        // the shared wall-clock limiter the second action of the pair could never fire.
        if (attacked && sequential != SequentialMode.NONE && autoPlace &&
            !sequentialPlacedThisTick && !bilateralLock.get() && canSequentialPlace()
        ) {
            if (world.getBlockState(basePos.above()).`is`(Blocks.FIRE)) {
                mineBlock(basePos.above())
            } else if (canPlaceCrystal(basePos) &&
                !rejectsByDamage(
                    target, selfDamage, calculatePlaceDamage(crystalPos(basePos), target), isPlace = true
                ) &&
                placeCrystal(basePos, sequentialPair = true)
            ) {
                lastPlacedPos = basePos
                lastPlaceTime = now
                // The pair completed the pending re-place; the regular path owes nothing.
                awaitPlacePos = null
                if (sequential == SequentialMode.STRICT) {
                    sequentialPlacedThisTick = true
                }
            }
        }
    }

    pendingSpawns.addAll(requeue)
}

/**
 * Keeps a spawn that failed a transient gate for the next tick. Bounded: a crystal that
 * cannot be acted on within [MAX_SPAWN_RETRIES] ticks is stale (someone else broke it, or
 * the aim is genuinely contested) and the regular break scan owns it from there.
 */
private fun requeueSpawn(
    requeue: MutableList<ModuleAutoCrystal.PendingSpawn>,
    spawn: ModuleAutoCrystal.PendingSpawn
) {
    if (spawn.retries < MAX_SPAWN_RETRIES) {
        requeue.add(spawn.copy(retries = spawn.retries + 1))
    }
}

private const val MAX_SPAWN_RETRIES = 3

/**
 * The mio mechanism: acts on a crystal spawn THE MOMENT its packet arrives, on whatever
 * thread delivered it — exactly like OpenMio, whose spawn handler runs the break inside the
 * packet event. The cycle is then bounded by raw RTT instead of RTT rounded up to ticks.
 *
 * Protections kept on top of mio:
 * - **BadPackets**: the attacked id comes straight out of the spawn packet, so the server
 *   provably owns it (BadPacketsW-safe even where the raw-id fallback of the tick path is
 *   not), and the swing packet follows its attack (PacketOrderB). The sequential re-place
 *   needs the sequenced `useItemOn` and the hotbar, so it hops to the main thread via
 *   `mc.execute` — the task pump runs every frame, so it lands a frame later, not a tick.
 * - **Raytrace**: the attack only fires when the rotation already on the wire intersects
 *   the crystal's box — the same eye-ray Grim validates attacks with. If it does not, the
 *   spawn falls back to the tick queue, which aims first and retries.
 *
 * World reads (damage exposure) happen off-thread here, as they do in mio: chunk storage
 * reads are stale at worst. Experimental-checks servers skip this path entirely — their
 * window discipline lives in the tick drain.
 *
 * @return true when the spawn was consumed (attacked); false sends it to [pendingSpawns].
 */
@Suppress("ReturnCount", "ComplexCondition", "TooGenericExceptionCaught", "SwallowedException")
internal fun ModuleAutoCrystal.instantBreakFromPacket(spawn: ModuleAutoCrystal.PendingSpawn): Boolean {
    // A netty-pipeline exception kills the connection, and the world reads below can throw
    // during chunk churn. Mio wraps its spawn handler in exactly this catch; a failure here
    // just sends the spawn to the tick queue.
    return try {
        instantBreakFromPacketUnsafe(spawn)
    } catch (t: Throwable) {
        false
    }
}

@Suppress("ReturnCount", "ComplexCondition")
private fun ModuleAutoCrystal.instantBreakFromPacketUnsafe(spawn: ModuleAutoCrystal.PendingSpawn): Boolean {
    if (experimentalChecks || instant == InstantMode.NONE || !autoBreak || !enabled) return false
    val player = mc.player ?: return false
    val target = target ?: return false

    // The tick path pauses while eating or mining; the packet path must honor the same
    // gates (mio checks its pause inside the spawn handler too). Racy reads, all tolerable.
    if (isPaused()) return false

    val basePos = BlockPos.containing(spawn.pos).below()
    if (await &&
        (awaitingDrop.containsKey(basePos) || awaitingDrop.containsKey(BlockPos.containing(spawn.pos)))
    ) {
        return false
    }

    // Grim Reach (non-experimental): eye->box distance bounds the attack. This also implies
    // the range gate — 3.0 to the box is inside both Range and WallRange defaults.
    val spawnBox = AABB(
        spawn.pos.x - 1.0, spawn.pos.y, spawn.pos.z - 1.0,
        spawn.pos.x + 1.0, spawn.pos.y + 2.0, spawn.pos.z + 1.0
    )
    if (spawnBox.distanceToSqr(player.eyePosition) > MAX_ATTACK_REACH_SQ) return false

    if (instant == InstantMode.STRICT && basePos == lastInstantPos) return false

    // Raytrace protection: no attack unless the wire rotation already hits the box.
    if (rotateBreak && !rotationIntersects(spawnBox)) return false

    val targetDamage = calculateDamage(spawn.pos, target)
    val selfDamage = calculateDamage(spawn.pos, player)
    if (rejectsByDamage(target, selfDamage, targetDamage, isPlace = false)) return false
    if (balance && targetDamage <= selfDamage && targetDamage < totalHealth(target)) return false

    // Registered BEFORE the send: if anything below throws, the tick paths must still know
    // this id is spoken for, or they would attack it a second time.
    recentlyAttacked[spawn.id] = System.currentTimeMillis()

    network.send(ServerboundAttackPacket(spawn.id))
    SwingMode.HIDE_CLIENT.swing(InteractionHand.MAIN_HAND)

    lastInstantPos = basePos
    awaitPlacePos = basePos
    awaitPlaceTime = System.currentTimeMillis()

    if (sequential != SequentialMode.NONE && autoPlace) {
        pairReplacePending = basePos
        mc.execute {
            try {
                sequentialReplaceAt(basePos, target)
            } finally {
                pairReplacePending = null
            }
        }
    }
    return true
}

/**
 * The re-place half of the mio pair, on the main thread: sequenced interact, real slot
 * bookkeeping, deferred swap-back — all the bad-packet hygiene [placeCrystal] provides.
 */
internal fun ModuleAutoCrystal.sequentialReplaceAt(basePos: BlockPos, target: Player) {
    if (!running || sequentialPlacedThisTick || bilateralLock.get() || !canSequentialPlace()) return

    // Melee phase of the uppercut combo: the break that scheduled this pair was defensive,
    // but re-placing is offense — the sword owns the engagement until the target is launched.
    if (shouldYieldToKillAura()) return

    // Someone (the tick path, an earlier pair) already placed here within the ghost window.
    if (lastPlacedPos == basePos && System.currentTimeMillis() - lastPlaceTime < 50) return

    if (world.getBlockState(basePos.above()).`is`(Blocks.FIRE)) {
        mineBlock(basePos.above())
        return
    }

    val crystalVec = crystalPos(basePos)
    if (!canPlaceCrystal(basePos)) return
    if (rejectsByDamage(
            target, calculateDamage(crystalVec, player), calculatePlaceDamage(crystalVec, target), isPlace = true
        )
    ) {
        return
    }

    if (placeCrystal(basePos, sequentialPair = true)) {
        lastPlacedPos = basePos
        lastPlaceTime = System.currentTimeMillis()
        awaitPlacePos = null
        if (sequential == SequentialMode.STRICT) {
            sequentialPlacedThisTick = true
        }
    }
}

/** OpenMio's sequential gate: holding crystals, or healthy enough to trade (>= 8 hp). */
internal fun ModuleAutoCrystal.canSequentialPlace(): Boolean =
    getCrystalHand() != null || totalHealth(player) >= 8.0f

// ── Break scan ───────────────────────────────────────────────────────────

/**
 * Best crystal to detonate for [target] (OpenMio method_1130): age, range/wall-range by
 * line of sight, damage gates, Balance rule and AntiSuicide. Crystals sitting on our own
 * last placement act as a fallback so we always re-break what we placed.
 */
internal fun ModuleAutoCrystal.findBestCrystal(target: Player): EndCrystal? {
    var bestCrystal: EndCrystal? = null
    var bestDamage = Float.NEGATIVE_INFINITY
    var priorityCrystal: EndCrystal? = null

    val placedBox = lastPlacedPos?.let { AABB(it.above()).inflate(0.0, 1.0, 0.0) }

    for (entity in world.entitiesForRendering()) {
        if (entity !is EndCrystal || !entity.isAlive) continue
        // Killed by the instant path but still alive client-side until the removal returns.
        if (recentlyAttacked.containsKey(entity.id)) continue
        if (entity.tickCount < crystalAge) continue

        val visible = hasLineOfSight(player.eyePosition, entity.boundingBox.center)
        val maxDist = if (visible) range else wallRange
        if (player.eyePosition.distanceTo(entity.position()) > maxDist) continue

        // Grim Reach: the attack is checked as eye→bounding-box distance (~3.0 + threshold)
        // and cancelled past it. Vanilla/Grim entity reach is 3.0 to the box; we keep 2.95
        // for margin. The damage scan may still score by [range], but only in-reach
        // crystals are attackable — out-of-reach ones are skipped before the damage eval.
        if (entity.boundingBox.distanceToSqr(player.eyePosition) > MAX_ATTACK_REACH_SQ) continue

        val targetDamage = calculateDamage(entity.position(), target)
        val selfDamage = calculateDamage(entity.position(), player)
        if (rejectsByDamage(target, selfDamage, targetDamage, isPlace = false)) continue
        if (balance && targetDamage <= selfDamage && targetDamage < totalHealth(target)) continue

        if (priorityCrystal == null && placedBox != null && entity.boundingBox.intersects(placedBox)) {
            priorityCrystal = entity
        }
        if (targetDamage > bestDamage) {
            bestDamage = targetDamage
            bestCrystal = entity
        }
    }

    return bestCrystal ?: priorityCrystal
}

// ── Actions ──────────────────────────────────────────────────────────────

/**
 * Where to aim on a crystal's hitbox: the point NEAREST the eye, not the box centre.
 *
 * The gate is a box raytrace, so every point inside the box is equally valid as a target — and the
 * nearest one is the cheapest to turn to, which is exactly what decides whether the attack leaves
 * this tick or the next. It is also what a player does: you flick onto the near face of the thing in
 * front of you, you do not sight through it to its middle.
 *
 * Two guards. The box is deflated first so the aim lands a little INSIDE it — sighting the exact
 * surface point makes the ray graze the boundary, where float rounding decides whether it counts as
 * an intersection, for our own gate and for the server's. And when the eye is inside the box the
 * nearest point IS the eye, leaving the look vector undefined; a crystal hitbox is 2x2x2, so simply
 * standing against one puts you in it. Both fall back to the centre.
 */
internal fun ModuleAutoCrystal.crystalAimPoint(box: AABB): Vec3 {
    val eye = player.eyePosition
    val inner = box.deflate(AIM_INSET)
    if (inner.contains(eye)) return box.center

    val nearest = inner.getNearestPoint(eye)
    return if (nearest.distanceToSqr(eye) < MIN_AIM_DISTANCE_SQ) box.center else nearest
}

/** How far inside the hitbox the aim sits, so the ray never grazes the boundary. */
private const val AIM_INSET = 0.15

/** Below this the eye is effectively on the aim point and the look vector degenerates. */
private const val MIN_AIM_DISTANCE_SQ = 0.01

internal fun ModuleAutoCrystal.attackCrystal(crystal: EndCrystal): Boolean {
    // Grim PacketOrderJ / MultiInteractA (experimental): one action per tick-window.
    if (experimentalChecks && actedThisTick) return false

    // Grim PacketOrderI / MultiActionsF (experimental): SpeedMine's dig packets share
    // this tick-window — timestamp-based, because the two modules' handler order is
    // undefined (< 40 ms = same window; adjacent ticks are 50 ms apart).
    if (experimentalChecks && System.currentTimeMillis() - ModuleSpeedMine.lastBlockActionMs < 40L) {
        return false
    }

    // Settled-rotation gate (Grim RotationBreak / Hitboxes) as a box raytrace: Grim itself
    // validates the attack as an eye-ray against the hitbox, so intersecting the box IS the
    // check - and a rotation still resting on the base's top face (from the previous place)
    // already passes, where the old 3-degree point check against the crystal CENTER forced
    // a full tick of re-aiming between every place and its break.
    if (rotateBreak && !rotationIntersects(crystal.boundingBox)) {
        aimAt(crystalAimPoint(crystal.boundingBox))
        return false
    }
    if (!rateLimit()) return false

    if (rotateBreak) {
        // Refresh the rotation target so it cannot expire mid-work (RotationsValueGroup
        // drops targets after 5 ticks).
        aimAt(crystalAimPoint(crystal.boundingBox))
    }
    attackEntity(crystal, SwingMode.HIDE_CLIENT)
    recentlyAttacked[crystal.id] = System.currentTimeMillis()
    actedThisTick = true // one action per tick-window (Grim PacketOrderJ / MultiInteractA)

    awaitPlacePos = BlockPos.containing(crystal.position()).below()
    awaitPlaceTime = System.currentTimeMillis()
    return true
}

/**
 * HitFactor id prediction (OpenMio method_176): attacks the entity ids the server is
 * expected to assign to the crystal we just placed. Never attacks ids that already belong
 * to a real non-crystal entity. Grim BadPacketsW certainly flags AND cancels attacks on
 * entity ids Grim has never spawned, so this cannot work on Grim — it stays for non-Grim
 * servers and defaults OFF.
 */
internal fun ModuleAutoCrystal.hitFactorAttacks() {
    repeat(HitFactor.attacks.coerceAtMost(2)) { i ->
        val id = highestEntityId + i + 1
        val entity = world.getEntity(id)
        if (entity != null && entity !is EndCrystal) {
            return@repeat
        }
        network.send(ServerboundAttackPacket(id))
        // Grim PacketOrderB (not experimental): every ATTACK needs its own ANIMATION, so
        // the swing goes out after EACH attack packet, not once at the end.
        SwingMode.HIDE_CLIENT.swing(InteractionHand.MAIN_HAND)
    }
}
