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
package net.ccbluex.liquidbounce.features.module.modules.combat.crystal.calc

import net.ccbluex.liquidbounce.features.module.MinecraftShortcuts
import net.minecraft.core.BlockPos
import net.minecraft.core.Direction
import net.minecraft.world.entity.Entity
import net.minecraft.world.entity.ExperienceOrb
import net.minecraft.world.entity.boss.enderdragon.EndCrystal
import net.minecraft.world.entity.item.ItemEntity
import net.minecraft.world.entity.player.Player
import net.minecraft.world.item.Items
import net.minecraft.world.level.ClipContext
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.level.material.Fluids
import net.minecraft.world.phys.AABB
import net.minecraft.world.phys.BlockHitResult
import net.minecraft.world.phys.HitResult
import net.minecraft.world.phys.Vec3
import kotlin.math.ceil

/**
 * Where a crystal can go and what it is worth there (`su.catlean.tq`).
 *
 * The search is a cube scan around the PLAYER'S EYE, not around the target — radius
 * `ceil(placeRange)`. That is not an accident of implementation: reach is measured from us, so the
 * set of positions worth testing is bounded by us, and a target-centred scan would spend most of its
 * work on cells that could never be clicked.
 *
 * Each candidate runs the gauntlet in [evaluate], in the original's order. The order is the
 * optimisation: the cheap rejections — already tracked, out of blast range, not replaceable — come
 * before the expensive ones, and the damage calculation, which is by far the most costly step, runs
 * only for positions that have survived everything else.
 */
object CrystalCalc : MinecraftShortcuts {

    /**
     * Where candidates died on the last scan.
     *
     * A scan that ends with nothing looks identical whether the world had no obsidian, the damage
     * was under the threshold, or a gate is inverted — and telling those apart by reading the code
     * has already cost more than one round of guessing. Every rejection increments a counter here
     * and `Debug` prints the tally.
     */
    object Rejections {
        var scanned = 0
        var tracked = 0
        var shielded = 0
        var outOfBlast = 0
        var notSupported = 0
        var cellBlocked = 0
        var occupied = 0
        var lowDamage = 0
        var selfDamage = 0
        var inefficient = 0
        var friend = 0
        var vetoed = 0
        var noHit = 0
        var unreachable = 0
        var accepted = 0

        fun reset() {
            scanned = 0; tracked = 0; shielded = 0; outOfBlast = 0
            notSupported = 0; cellBlocked = 0; occupied = 0
            lowDamage = 0; selfDamage = 0; inefficient = 0; friend = 0
            vetoed = 0; noHit = 0; unreachable = 0; accepted = 0
        }

        override fun toString(): String =
            "scanned=$scanned tracked=$tracked shield=$shielded blast=$outOfBlast " +
                "support=$notSupported cell=$cellBlocked occupied=$occupied " +
                "dmg=$lowDamage self=$selfDamage eff=$inefficient friend=$friend veto=$vetoed " +
                "hit=$noHit reach=$unreachable OK=$accepted"
    }

    /** End crystals reach 12 blocks. Past that the damage is zero and the position is pointless. */
    private const val BLAST_REACH = 12.0

    /**
     * Candidate aim points for the ray-traced variant: the six face centres first, then the eight
     * corners pulled a twentieth of a block inside.
     *
     * Face centres lead because they are the points a real click most often lands on, and the
     * corners exist as fallbacks for when the centre is covered.
     */
    private val RAYTRACE_OFFSETS: List<Vec3> = listOf(
        Vec3(0.5, 1.0, 0.5),
        Vec3(0.5, 0.0, 0.5),
        Vec3(0.5, 0.5, 0.0),
        Vec3(0.5, 0.5, 1.0),
        Vec3(0.0, 0.5, 0.5),
        Vec3(1.0, 0.5, 0.5),
        Vec3(0.05, 0.05, 0.05),
        Vec3(0.05, 0.05, 0.95),
        Vec3(0.05, 0.95, 0.05),
        Vec3(0.05, 0.95, 0.95),
        Vec3(0.95, 0.05, 0.05),
        Vec3(0.95, 0.05, 0.95),
        Vec3(0.95, 0.95, 0.05),
        Vec3(0.95, 0.95, 0.95)
    )

    /**
     * Candidate aim points on a horizontal face for the geometric variant, which is the DEFAULT —
     * `RayTrace` ships off.
     *
     * Note the first entry: `0.51, 0.49` rather than dead centre. Every one of these numbers is
     * carried over as-is. A client that always clicks the exact middle of a face is describable in
     * one sentence, and the point of the list is that no single sentence describes it.
     */
    private val FACE_OFFSETS: List<Vec3> = listOf(
        Vec3(0.51, 0.0, 0.49),
        Vec3(0.05, 0.0, 0.05),
        Vec3(0.05, 0.0, 0.95),
        Vec3(0.95, 0.0, 0.05),
        Vec3(0.95, 0.0, 0.95),
        Vec3(0.475, 0.0, 0.95),
        Vec3(0.475, 0.0, 0.05),
        Vec3(0.95, 0.0, 0.025),
        Vec3(0.05, 0.0, 0.475)
    )

    /**
     * Every placement worth making, unranked.
     *
     * Ranking is deliberately not done here: placing and breaking are ranked against each other by
     * the same damage numbers, so whoever holds both lists does the comparison.
     */
    /**
     * How close to the target a base-placed cell has to be.
     *
     * Without a bound this mode is ruinous: with the support requirement relaxed, every air cell in
     * a cube of two thousand becomes a candidate that has to be entity-queried and ray-cast, where
     * normally all but a few dozen die on the obsidian check. Bounding it is also the right
     * behaviour — a base exists to put a crystal against the target, and one placed five blocks away
     * from them was never going to be the answer.
     */
    private const val BASE_PLACE_RADIUS = 3.0

    fun scanPlacements(
        config: ConfigState,
        reserved: (BlockPos) -> Boolean,
        basePlace: Boolean = false
    ): List<CalcResult> {
        val eyeBlock = BlockPos.containing(config.eye)
        val radius = ceil(config.placeRange).toInt()
        val results = ArrayList<CalcResult>()

        // Only the ordinary scan owns the tally. The base-place pass runs over a different, much
        // smaller region, and letting it reset the counters meant the debug print described whichever
        // scan happened to run last rather than the one the module acted on.
        if (!basePlace) {
            Rejections.reset()
        }

        // Hoisted out of the loop on purpose. The body runs for every cell in a cube — over two
        // thousand of them at the default range — so anything allocated inside it is allocated two
        // thousand times a tick, and this used to allocate a position vector per cell for a
        // comparison that never changes.
        val targetPos = config.predictedTargetPos
        val cursor = BlockPos.MutableBlockPos()

        val reach = if (basePlace) BASE_PLACE_RADIUS else BLAST_REACH
        val reachSq = reach * reach

        for (x in eyeBlock.x - radius..eyeBlock.x + radius) {
            for (y in eyeBlock.y - radius..eyeBlock.y + radius) {
                for (z in eyeBlock.z - radius..eyeBlock.z + radius) {
                    cursor.set(x, y, z)

                    // Cheapest possible rejection, and it throws away most of the cube: the crystal
                    // sits half a block above the cell, and if that is out of blast reach of the
                    // target nothing else about the cell can matter.
                    val dx = x + 0.5 - targetPos.x
                    val dy = y + 1.0 - targetPos.y
                    val dz = z + 0.5 - targetPos.z
                    val distanceSq = dx * dx + dy * dy + dz * dz

                    if (distanceSq > reachSq) {
                        continue
                    }

                    // Second cheapest, and the one that does the real work: vanilla only accepts
                    // obsidian and bedrock, so all but a handful of cells die here — before any
                    // entity query and long before a single ray is cast.
                    Rejections.scanned++

                    val state = world.getBlockState(cursor)
                    val supported = state.`is`(Blocks.OBSIDIAN) || state.`is`(Blocks.BEDROCK)
                    if (!supported && !(basePlace && state.canBeReplaced())) {
                        Rejections.notSupported++
                        continue
                    }

                    evaluate(cursor.immutable(), config, reserved, basePlace)?.let(results::add)
                }
            }
        }

        return results
    }

    /**
     * What a crystal at [pos] would be worth, or null when it cannot go there at all.
     *
     * The gates run cheapest-first, which is the original's order and worth keeping literally: a
     * scan of radius 6 visits over two thousand cells, and the damage calculation at the end casts
     * hundreds of rays per cell.
     */
    /**
     * What a crystal standing on [pos] would be worth, or null when one cannot go there.
     *
     * [pos] is the SUPPORT block, not the cell the crystal occupies — the same convention vanilla
     * uses, where the click lands on the obsidian and the crystal appears in the cell above it.
     * Getting this backwards is not a cosmetic difference: it aims the click at air, and the server
     * rejects every placement while the client believes it is doing fine.
     *
     * The gates run cheapest-first, which is the original's order and worth keeping literally: a
     * scan of radius 6 visits over two thousand cells, and the damage calculation at the end casts
     * hundreds of rays per cell.
     */
    @Suppress("ReturnCount")
    fun evaluate(
        pos: BlockPos,
        config: ConfigState,
        reserved: (BlockPos) -> Boolean,
        basePlace: Boolean = false
    ): CalcResult? {
        // Asked as a question rather than looked up in a set: a placement conflicts with an in-flight
        // one whose CRYSTAL would overlap, not merely one in the same cell, and only the tracker
        // knows how wide that is.
        if (reserved(pos)) {
            Rejections.tracked++
            return null
        }

        // A shield the target is holding up stops the blast from the side they are facing. Placing
        // there spends a crystal on their shield rather than on them.
        if (config.calcShields && isShielded(pos, config)) {
            Rejections.shielded++
            return null
        }

        // The crystal's own centre: half a block above the top of its support, which is where
        // vanilla spawns it and therefore where the explosion happens.
        val crystalPos = pos.center.add(0.0, 0.5, 0.0)
        if (config.predictedTargetPos.distanceTo(crystalPos) > BLAST_REACH) {
            Rejections.outOfBlast++
            return null
        }

        // Vanilla accepts obsidian and bedrock and nothing else. Under [basePlace] the caller is
        // asking what WOULD be possible after putting obsidian down, so a replaceable cell counts
        // instead — and is then declared solid in the damage model, since it will exist by the time
        // the crystal goes off.
        val state = world.getBlockState(pos)
        val supported = state.`is`(Blocks.OBSIDIAN) || state.`is`(Blocks.BEDROCK)
        val wouldBeSupported = basePlace && state.canBeReplaced()

        if (!supported && !wouldBeSupported) {
            Rejections.notSupported++
            return null
        }

        if (!isCellFree(pos.above(), config)) {
            Rejections.cellBlocked++
            return null
        }

        // 1.12 crystals are two blocks tall, so the cell above that has to be free as well.
        if (config.oldVer && !isCellFree(pos.above(2), config)) {
            return null
        }

        if (isOccupied(pos, config)) {
            Rejections.occupied++
            return null
        }

        val damageData = damageAt(pos, config, includeSupport = !supported) ?: return null

        // Nothing to click yet when the support is the thing we still have to place. The caller
        // wants the position, not the click.
        val hit = if (supported) {
            findHit(pos, config) ?: run {
                Rejections.noHit++
                return null
            }
        } else {
            null
        }

        // A crystal we can place but not reach to break is worse than none: it stands there as cover
        // for the target and as a hazard for us. The reach is measured from where we WILL be, since
        // the break happens on a later tick than the placement — and against where the CRYSTAL will
        // stand (the cell above the support), not the click point, so the grim box model built here
        // matches the one the break itself uses.
        val futureCrystalPos = Vec3(pos.x + 0.5, pos.y + 1.0, pos.z + 0.5)
        if (hit != null && !isReachableForBreak(futureCrystalPos, config.predictedSelfPos, config)) {
            Rejections.unreachable++
            return null
        }

        Rejections.accepted++
        return CalcResult(hit ?: pos, damageData)
    }

    /**
     * Score an explosion at [explosionPos] — for a crystal that already exists.
     *
     * The same thresholds, friend protection and efficiency rule as a placement, so the two can be
     * ranked against each other. The one thing it does not do is declare the support cell solid: the
     * crystal is standing there, so whatever holds it up is already in the world.
     */
    fun evaluateExplosion(explosionPos: Vec3, config: ConfigState): DamageData? {
        val targetDamage = CrystalDamage.damage(
            explosionPos,
            config.target,
            config.difficulty,
            ghost = config.ghostBlocks,
            terrainIgnore = config.terrainIgnore
        )

        if (!CrystalAcceptance.acceptsDamage(targetDamage, config, engagedInMelee = false)) {
            return null
        }

        val selfDamage = CrystalDamage.damage(
            explosionPos,
            config.self,
            config.difficulty,
            ghost = config.ghostBlocks,
            terrainIgnore = config.terrainIgnore
        )

        val overridden = CrystalAcceptance.isSelfDamageOverridden(targetDamage, selfDamage, config)

        if (!overridden && selfDamage > config.maxSelfDamage) {
            return null
        }

        if (!CrystalAcceptance.isEfficient(targetDamage, selfDamage, overridden, config)) {
            return null
        }

        if (hurtsAFriend(explosionPos, config)) {
            return null
        }

        return DamageData(
            targetDamage,
            selfDamage,
            overridden,
            targetDamage >= config.target.effectiveHealth
        )
    }

    /**
     * Damage bookkeeping for a position.
     *
     * The position itself goes into the SOLID list, and that is load-bearing rather than a detail:
     * when the support is something we are about to place it does not exist in the world yet, and
     * without declaring it every ray would pass straight through the block the crystal is standing
     * on — reading as exposure that will not be there.
     */
    private fun damageAt(pos: BlockPos, config: ConfigState, includeSupport: Boolean): DamageData? {
        val crystalPos = pos.center.add(0.0, 0.5, 0.0)
        val solid = if (includeSupport) listOf(pos, pos.below()) else listOf(pos)

        val targetDamage = CrystalDamage.damage(
            crystalPos,
            config.target,
            config.difficulty,
            ghost = config.ghostBlocks,
            solid = solid,
            terrainIgnore = config.terrainIgnore
        )

        if (!CrystalAcceptance.acceptsDamage(targetDamage, config, engagedInMelee = false)) {
            Rejections.lowDamage++
            return null
        }

        val selfDamage = CrystalDamage.damage(
            crystalPos,
            config.self,
            config.difficulty,
            ghost = config.ghostBlocks,
            solid = solid,
            terrainIgnore = config.terrainIgnore
        )

        val overridden = CrystalAcceptance.isSelfDamageOverridden(targetDamage, selfDamage, config)

        if (!overridden && selfDamage > config.maxSelfDamage) {
            Rejections.selfDamage++
            return null
        }

        if (!CrystalAcceptance.isEfficient(targetDamage, selfDamage, overridden, config)) {
            Rejections.inefficient++
            return null
        }

        if (hurtsAFriend(crystalPos, config)) {
            Rejections.friend++
            return null
        }

        if (isVetoed(config)) {
            Rejections.vetoed++
            return null
        }

        val targetHp = config.target.effectiveHealth
        return DamageData(targetDamage, selfDamage, overridden, targetDamage >= targetHp)
    }

    /**
     * Whether the crystal's own cell is clear.
     *
     * Vanilla wants air, but fire and lava are worth treating as air under their settings: the
     * placement destroys them either way, so refusing over one is refusing a crystal that would have
     * worked. Both are opt-out because on a server that checks strictly they are refusals we would
     * rather take than a rejected packet.
     */
    private fun isCellFree(pos: BlockPos, config: ConfigState): Boolean {
        val state = world.getBlockState(pos)

        return when {
            state.isAir -> true
            config.removeFire && state.`is`(Blocks.FIRE) -> true
            config.removeLava && state.fluidState.type === Fluids.LAVA -> true
            else -> false
        }
    }

    /**
     * Whether something is standing where the crystal would go.
     *
     * The box is the cell ABOVE [pos] — a crystal sits on top of its support — and vanilla checks
     * exactly that cell, so this does too. Players always block; items and experience orbs never do,
     * since a crystal simply appears around them. A burning item is the exception the original makes
     * and it is a real one: it means fire is there, and fire does block.
     */
    private fun isOccupied(pos: BlockPos, config: ConfigState): Boolean {
        val box = AABB(pos.above())
        return config.blockingBoxes.any { it.intersects(box) }
    }

    /**
     * The entity boxes a scan needs, collected on the game thread.
     *
     * Items and experience orbs are left out because a crystal simply appears around them. A burning
     * item is the exception the original makes and it is a real one: it means fire is there, and
     * fire does block.
     */
    fun collectBlockingBoxes(range: Double, predictTicks: Int): List<AABB> {
        val box = player.boundingBox.inflate(range)

        // Vanilla's `EndCrystalItem` rejects on ANY entity in the cell, items included — so an
        // ordinary dropped item does block, and only the cases the original carves out do not. The
        // rule was written the other way round here, which let the aura propose placements the
        // server then refused.
        return world.getEntitiesOfClass(Entity::class.java, box) { entity ->
            when (entity) {
                is ExperienceOrb -> false
                is ItemEntity -> !entity.isOnFire && entity.item.item !== Items.STRING
                else -> entity !== player
            }
        }.flatMap { entity ->
            // A player gets every box they will occupy between now and the moment the crystal goes
            // off, not just the one they are standing in. Checking only the current box lets the
            // module place into a cell somebody is already walking into, which the server then
            // refuses — and refuses at exactly the moment the placement mattered.
            if (entity is Player) {
                (0..predictTicks).map { CrystalPrediction.box(entity, it) }
            } else {
                listOf(entity.boundingBox)
            }
        }
    }

    /**
     * Whether a raised shield stands between the target and a crystal at [pos].
     *
     * The test is which side of them the crystal is on: a shield covers the direction they are
     * looking, so a blast from behind or beside them is unaffected. The dot product is taken on the
     * horizontal plane only, since a shield does not care about height.
     */
    private fun isShielded(pos: BlockPos, config: ConfigState): Boolean {
        val target = config.target
        if (!target.usingItem || !target.holdingShield) {
            return false
        }

        val toTarget = config.predictedTargetPos.subtract(pos.center.add(0.0, 0.5, 0.0))
        val flat = Vec3(toTarget.x, 0.0, toTarget.z)
        if (flat.lengthSqr() < 1.0E-6) {
            return false
        }

        return flat.normalize().dot(target.lookAngle) < 0.0
    }

    /**
     * Situations where hitting the target is pointless or counter-productive, whatever the numbers
     * say.
     *
     * All three are about the crystal being wasted rather than being wrong:
     * - **A portal** teleports them out of the blast, so the damage never lands.
     * - **Ender-chest farming** — obsidian on the ground around the target means they are breaking
     *   chests, and crystals spent there are crystals not spent on a fight.
     * - **A drawn bow with fresh arrows in the air** means they are shooting, not standing, and the
     *   position was computed for somebody who is about to not be there.
     */
    private fun isVetoed(config: ConfigState): Boolean {
        if (config.antiPortal &&
            world.getBlockState(BlockPos.containing(config.predictedTargetPos)).`is`(Blocks.NETHER_PORTAL)
        ) {
            return true
        }

        if (config.explodeEChestFarm && config.droppedObsidian) {
            return true
        }

        if (config.antiQuiver && config.target.holdingBow && config.freshArrowNearTarget) {
            return true
        }

        return false
    }

    /**
     * Whether the blast would catch somebody we are not allowed to catch.
     *
     * Measured before armour, which makes it an upper bound — see
     * [CrystalDamage.unmitigatedDamage]. A protection feature should refuse a borderline crystal, not
     * take it because the teammate's armour might have held.
     *
     * [ConfigState.FriendProtection.ONLY_LETHAL] — the default — draws the line at their health,
     * which is the difference between a crystal that clips a teammate and one that kills them.
     */
    private fun hurtsAFriend(crystalPos: Vec3, config: ConfigState): Boolean {
        if (config.friendProtection == ConfigState.FriendProtection.NONE || config.friendBoxes.isEmpty()) {
            return false
        }

        for (friend in config.friendBoxes) {
            val damage = CrystalDamage.unmitigatedDamage(
                crystalPos,
                friend.position,
                config.terrainIgnore
            )

            if (damage <= 0.0f) {
                continue
            }

            val forbidden = when (config.friendProtection) {
                ConfigState.FriendProtection.FULL -> true
                ConfigState.FriendProtection.ONLY_LETHAL -> damage >= friend.health
                ConfigState.FriendProtection.NONE -> false
            }

            if (forbidden) {
                return true
            }
        }

        return false
    }

    /**
     * Where to click to place at [pos].
     *
     * Two strategies, and which one runs is the `RayTrace` setting. Geometric is the default: it
     * picks a face from where we are standing relative to the block and takes the nearest listed
     * offset on it, cheap and good enough almost always. Ray-traced walks [RAYTRACE_OFFSETS] and
     * verifies each with an actual clip, which costs more and is what servers that check the
     * interaction want to see.
     */
    fun findHit(pos: BlockPos, config: ConfigState): BlockHitResult? =
        if (config.rayTrace) rayTracedHit(pos, config) else geometricHit(pos, config)

    private fun rayTracedHit(pos: BlockPos, config: ConfigState): BlockHitResult? {
        val eye = config.eye

        // Nearest first: a point we can barely reach is a point the aim has furthest to travel to.
        val ordered = RAYTRACE_OFFSETS.sortedBy { offset ->
            eye.distanceToSqr(Vec3(pos.x + offset.x, pos.y + offset.y, pos.z + offset.z))
        }

        for (offset in ordered) {
            // The hair off the Y keeps a point that sits exactly on a face plane from clipping into
            // the block above it.
            val point = Vec3(pos.x + offset.x, pos.y + offset.y - 0.01, pos.z + offset.z)

            if (eye.distanceTo(point) > config.placeRange) {
                continue
            }

            val hit = world.clip(
                ClipContext(eye, point, ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, player)
            )

            if (hit.type == HitResult.Type.BLOCK) {
                return hit
            }
        }

        return null
    }

    /**
     * The default: pick the face our own height already puts us on, then the nearest point on it.
     *
     * Above the block means its top face, below means its bottom, and level with it means a side.
     * There is no search over faces because there is nothing to search — the geometry answers it.
     */
    @Suppress("ReturnCount")
    private fun geometricHit(pos: BlockPos, config: ConfigState): BlockHitResult? {
        val eye = config.eye
        val rangeSq = config.placeRange.toDouble() * config.placeRange

        if (eye.y - pos.y > 0) {
            val best = FACE_OFFSETS.minBy { offset ->
                eye.distanceToSqr(Vec3(pos.x + offset.x, pos.y + 1.0, pos.z + offset.z))
            }
            val point = Vec3(pos.x + best.x, pos.y + 1.0, pos.z + best.z)

            if (point.distanceToSqr(eye) <= rangeSq) {
                return BlockHitResult(point, Direction.UP, pos, false)
            }
        }

        if (eye.y - pos.y < 0 && world.isEmptyBlock(pos.below())) {
            val best = FACE_OFFSETS.minBy { offset ->
                eye.distanceToSqr(Vec3(pos.x + offset.x, pos.y.toDouble(), pos.z + offset.z))
            }
            val point = Vec3(pos.x + best.x, pos.y.toDouble(), pos.z + best.z)

            if (point.distanceToSqr(eye) <= rangeSq) {
                return BlockHitResult(point, Direction.DOWN, pos, false)
            }
        }

        // Side faces of the support itself. Three things here were wrong and each was its own bug:
        // the neighbour must be REPLACEABLE (we need open air beside the face to click through, not
        // a solid block), the point sits just under the top edge rather than mid-face, and the hit
        // must name `pos` — `EndCrystalItem.useOn` puts the crystal above the block it was CLICKED
        // on, so naming the neighbour placed the crystal one cell off.
        return HORIZONTAL
            .filter { world.getBlockState(pos.relative(it)).canBeReplaced() }
            .map { side ->
                side to Vec3(
                    pos.x + 0.5 + side.stepX * 0.5,
                    pos.y + SIDE_FACE_HEIGHT,
                    pos.z + 0.5 + side.stepZ * 0.5
                )
            }
            .filter { (_, point) -> point.distanceToSqr(eye) <= rangeSq }
            .minByOrNull { (_, point) -> point.distanceToSqr(eye) }
            ?.let { (side, point) -> BlockHitResult(point, side, pos, false) }
    }

    /**
     * Whether a crystal can be reached to break it.
     *
     * Measured from where the player WILL be, not where they are: the break happens on a later tick
     * than the calculation, and over one tick of sprinting that difference is a third of a block.
     *
     * Under the grim model [reference] is the crystal's OWN position (its feet), because Grim builds
     * the 2×2×2 hitbox around the entity and reach is judged against that box — so this must be called
     * with the crystal, never with a displaced aim point, or a crystal a block past the real reach
     * reads as reachable. Under the centre-distance model [reference] is the point being reached at.
     */
    fun isReachableForBreak(reference: Vec3, predictedPlayerPos: Vec3, config: ConfigState): Boolean {
        val eye = predictedPlayerPos.add(0.0, player.getEyeHeight(player.pose).toDouble(), 0.0)

        if (!config.grimBreakRange) {
            return eye.distanceTo(reference) <= config.explodeRange
        }

        // Grim measures an entity interaction against the whole hitbox from the eye, not against a
        // point — and a crystal's hitbox is two blocks wide and two tall, centred on its feet.
        // Judging it by centre distance refuses crystals whose near edge is comfortably in reach.
        val box = AABB(reference.x - 1.0, reference.y, reference.z - 1.0,
            reference.x + 1.0, reference.y + 2.0, reference.z + 1.0)

        val reach = player.entityInteractionRange()
        return box.distanceToSqr(eye) <= reach * reach
    }

    private val HORIZONTAL = arrayOf(Direction.NORTH, Direction.SOUTH, Direction.WEST, Direction.EAST)

    /** Height on a side face to aim at: just under the top edge, as the original does. */
    private const val SIDE_FACE_HEIGHT = 0.99

}
