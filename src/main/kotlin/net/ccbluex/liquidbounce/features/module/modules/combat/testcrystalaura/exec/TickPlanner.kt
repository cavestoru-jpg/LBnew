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

package net.ccbluex.liquidbounce.features.module.modules.combat.testcrystalaura.exec

import net.ccbluex.liquidbounce.features.module.MinecraftShortcuts
import net.ccbluex.liquidbounce.features.module.modules.combat.testcrystalaura.BasePlaceSettings
import net.ccbluex.liquidbounce.features.module.modules.combat.testcrystalaura.BreakSettings
import net.ccbluex.liquidbounce.features.module.modules.combat.testcrystalaura.PlaceSettings
import net.ccbluex.liquidbounce.features.module.modules.combat.testcrystalaura.RotationSettings
import net.ccbluex.liquidbounce.features.module.modules.combat.testcrystalaura.SwitchMode
import net.ccbluex.liquidbounce.features.module.modules.combat.testcrystalaura.aim.AuraRotation
import net.ccbluex.liquidbounce.features.module.modules.combat.testcrystalaura.aim.LookPoint
import net.ccbluex.liquidbounce.features.module.modules.combat.testcrystalaura.aim.LookPoints
import net.ccbluex.liquidbounce.features.module.modules.combat.testcrystalaura.aim.RayTests
import net.ccbluex.liquidbounce.features.module.modules.combat.testcrystalaura.base.BasePlan
import net.ccbluex.liquidbounce.features.module.modules.combat.testcrystalaura.calc.ExplosionMath
import net.ccbluex.liquidbounce.features.module.modules.combat.testcrystalaura.scan.BreakCandidate
import net.ccbluex.liquidbounce.features.module.modules.combat.testcrystalaura.scan.PlaceCandidate
import net.ccbluex.liquidbounce.features.module.modules.combat.testcrystalaura.state.CrystalLedger
import net.ccbluex.liquidbounce.features.module.modules.combat.testcrystalaura.world.WorldView
import net.ccbluex.liquidbounce.utils.aiming.data.Rotation
import net.ccbluex.liquidbounce.utils.client.SilentHotbar
import net.ccbluex.liquidbounce.utils.inventory.HotbarItemSlot
import net.minecraft.core.BlockPos
import net.minecraft.world.InteractionHand
import net.minecraft.world.entity.Entity
import net.minecraft.world.entity.boss.enderdragon.EndCrystal
import net.minecraft.world.phys.AABB
import net.minecraft.world.phys.BlockHitResult
import net.minecraft.world.phys.Vec3
import java.util.Locale

/**
 * IdPredict target: the crystal of our newest pending placement, addressed by its predicted entity id before its
 * spawn packet has arrived. [box] / [center] are `ExplosionMath.crystalBox` / `crystalCenter` of the clicked block
 * (a placed crystal stands at `(above.x + 0.5, above.y, above.z + 0.5)`, `EndCrystalItem.java:42`).
 *
 * [id] is a PREDICTION, and the server punishes a wrong one with a kick rather than a miss - see
 * [TickPlanner.phantomAttack] for the guards and the vanilla lines.
 */
data class PhantomAttack(val id: Int, val box: AABB, val center: Vec3)

/**
 * What one client tick does: at most ONE attack ([attack] or [phantomAttack], never both) and at most ONE use
 * ([place] or [base], never both), attack first, plus the rotation to request for the next tick ([look]).
 *
 * [attackNow] / [useNow]: the action passes the ray tests against the rotation currently on the wire, so the
 * executor may perform it this tick (decision table in [TickPlanner]). An action that is planned but not executable
 * stays in the plan for rendering and debugging; it is what [look] aims at. [executableNow] is true when anything
 * runs this tick. [slot] / [hand]: hotbar slot and hand of the use. [placeHit]: the block hit of the use against the
 * wire when the use is executable, otherwise the hit the look point promises (`LookPoint.point` lies on
 * `LookPoint.face` of `LookPoint.blockPos`); informational, the executor re-traces the ray when it acts.
 */
class TickPlan(
    val attack: BreakCandidate?,
    val phantomAttack: PhantomAttack?,
    val place: PlaceCandidate?,
    val base: BasePlan?,
    val attackNow: Boolean,
    val useNow: Boolean,
    val look: LookPoint?,
    val slot: HotbarItemSlot?,
    val hand: InteractionHand,
    val placeHit: BlockHitResult?,
) {

    val executableNow: Boolean
        get() = attackNow || useNow

    /**
     * The same plan with a different rotation request: used when a base is dropped for this tick in favour of a
     * placement that already hits, but the aim for that base is still worth starting now (`TickPlanner.resolve`).
     */
    fun withLook(look: LookPoint?): TickPlan = TickPlan(
        attack, phantomAttack, place, base, attackNow, useNow, look, slot, hand, placeHit
    )

    val hasAttack: Boolean
        get() = attack != null || phantomAttack != null

    val hasUse: Boolean
        get() = place != null || base != null

    /** Block the next crystal is placed on (rendering). */
    val placePos: BlockPos?
        get() = place?.pos

    /** Block the obsidian base goes to (rendering). */
    val basePos: BlockPos?
        get() = base?.block

    /** Hitbox of the crystal (or phantom) to attack (rendering). */
    val attackBox: AABB?
        get() = attack?.crystal?.boundingBox ?: phantomAttack?.box

    /** Compact one-liner: actions with positions and target / self damage, what executes now, the look angle. */
    fun describe(): String {
        val out = StringBuilder(DESCRIBE_CAPACITY)
        attack?.let {
            out.append("atk#").append(it.crystal.id).append(' ')
                .append(fmt(it.damage.effective)).append('/').append(fmt(it.selfDamage.effective))
        }
        phantomAttack?.let { out.append("phantom#").append(it.id) }
        place?.let {
            separate(out).append("place ").append(pos(it.pos)).append(' ')
                .append(fmt(it.damage.effective)).append('/').append(fmt(it.selfDamage.effective))
        }
        base?.let {
            separate(out).append("base ").append(pos(it.block)).append(" via ").append(pos(it.clickPos))
                .append('/').append(it.face.name).append(' ').append(fmt(it.candidate.damage.effective))
        }
        if (out.isEmpty()) out.append("idle")
        out.append(" now=").append(if (attackNow) 'A' else '-').append(if (useNow) 'U' else '-')
        look?.let {
            out.append(" look=").append(fmt(it.angle)).append("deg")
            if (it.servesAttack) out.append("+atk")
        }
        return out.toString()
    }

    private fun separate(out: StringBuilder): StringBuilder = if (out.isEmpty()) out else out.append(' ')

    private fun pos(pos: BlockPos): String = "(" + pos.x + ' ' + pos.y + ' ' + pos.z + ')'

    private fun fmt(value: Float): String = String.format(Locale.ROOT, "%.1f", value)

    private companion object {
        const val DESCRIBE_CAPACITY = 96
    }
}

/**
 * Turns this tick's search results into a [TickPlan]: which actions run now, which wait for a rotation, and the ONE
 * rotation to request. Pure decision logic over ray tests; no packets, no world mutation.
 *
 * ### Rules
 * - At most one attack and one use per tick, attack first (the vanilla click order of `Minecraft.handleKeybinds`,
 *   `Minecraft.java:2036-2066`: all attack clicks, then all use clicks).
 * - `canAttack` / `canUse` are the delay gates of the hub; `sameTick == false` means a tick with an
 *   attack has no use.
 * - The use is the crystal placement unless a base plan exists (its MinGain rule was applied by `BasePlaceSearch`);
 *   a base without an obsidian slot falls back to the placement. [SwitchMode.NONE]: the needed slot must already be
 *   the one the server holds (`SilentHotbar.serversideSlot`, or the offhand), else no use.
 * - IdPredict ([BreakSettings.idPredict]): when the newest pending placement carries a predicted id, is at most
 *   [PENDING_MAX_AGE] ticks old, no spawn matched it yet and `level.getEntity(id)` is null, a [PhantomAttack]
 *   replaces the real attack - only when no real `BreakCandidate` exists and the id was not attacked already.
 *   Attacking a wrong id is a DISCONNECT, not a miss; see [phantomAttack].
 *
 * ### Wire tests (rotation currently on the wire = what the server has when the packets arrive)
 * attack: `RayTests.hitsCrystal` with the crystal itself never ignored; phantom: `RayTests.hitsPhantomBox`;
 * placement: `RayTests.hitsBlock` on the obsidian with this tick's attack crystal added to the ignore filter (the
 * attack packet precedes the use packet, so the server has removed that crystal when the use is handled);
 * base: `hitsBlock` on `clickPos` with `direction == face`.
 *
 * ### Decision table (A = attack planned, U = use planned)
 * 1. A passes (or no A) and U passes (or no U): everything runs now, no look.
 * 2. A fails: nothing runs. Look = `LookPoints.forPlacement` with the attack crystal when a placement is planned and
 *    that point serves the attack, else `forCrystal` / `forPhantomBox`. A crystal that no sampled ray can reach
 *    (null look) is dropped for this tick and the use is decided alone - it can never deadlock the placement.
 *    The use is deliberately NOT executed while an attack is waiting: a crystal placed within 12 blocks of one that
 *    is attacked a tick later is chain-removed WITHOUT exploding (`EndCrystal.hurtServer`, `EndCrystal.java:95-99`:
 *    only a non-explosion damage source explodes), i.e. a wasted crystal.
 * 3. A passes, U fails: the attack runs now, the use waits; look = the use's point (`forPlacement` without an attack
 *    crystal, `forFace` for a base) so the placement follows one tick later. Executing the attack immediately is
 *    strictly earlier than waiting for a rotation that serves both.
 * The all-or-nothing form of rule 3 (wait for one rotation serving both) would deadlock whenever no single rotation
 * can pick both the crystal and the block (see rule 2), hence this refinement of the approved plan.
 *
 * Slack for the look point search = `AuraRotation.slackDegrees` (the grid rounding / dither `Rotation.normalize`
 * may add), budget [BUDGET] rays per search.
 */
@Suppress("LongParameterList", "TooManyFunctions")
class TickPlanner(
    private val place: PlaceSettings,
    private val brk: BreakSettings,
    private val rotation: RotationSettings,
    private val base: BasePlaceSettings,
) : MinecraftShortcuts {

    private val placeRange: Double
        get() = place.range.toDouble()

    private val breakRange: Double
        get() = brk.range.toDouble()

    private val baseRange: Double
        get() = base.range.toDouble()

    /**
     * Decides this tick. [breakBest] / [placeBest] / [basePlan] are the search results, [wire] the rotation on the
     * wire, [canAttack] / [canUse] the delay gates, [sameTick] whether an attack and a use may share this tick (the
     * hub resolves `SameTick` and its safe mode), [crystalSlot] / [obsidianSlot] the slots holding the items (null
     * when absent) and [rayIgnore] the LookThrough filter for the pick rays.
     */
    @Suppress("LongParameterList")
    fun decide(
        view: WorldView,
        ledger: CrystalLedger,
        breakBest: BreakCandidate?,
        placeBest: PlaceCandidate?,
        basePlan: BasePlan?,
        wire: Rotation,
        canAttack: Boolean,
        canUse: Boolean,
        sameTick: Boolean,
        crystalSlot: HotbarItemSlot?,
        obsidianSlot: HotbarItemSlot?,
        rayIgnore: (Entity) -> Boolean,
    ): TickPlan {
        val attack = breakBest?.takeIf { canAttack }
        val phantom = if (canAttack && attack == null) phantomAttack(ledger) else null
        val hasAttack = attack != null || phantom != null
        val useAllowed = canUse && (sameTick || !hasAttack)
        val plannedBase = basePlan?.takeIf { useAllowed && usable(obsidianSlot) }
        val plannedPlace = placeBest?.takeIf {
            useAllowed && usable(crystalSlot) && !wastedByOwnBlast(view, ledger, it, attack?.crystal, phantom)
        }
        val slot = if (plannedBase != null) obsidianSlot else crystalSlot?.takeIf { plannedPlace != null }
        val draft = Draft(attack, phantom, plannedPlace, plannedBase, slot)
        return resolve(view, wire, draft, rayIgnore, crystalSlot)
    }

    /**
     * The decision table of the class KDoc. Recurses at most twice: once with the attack dropped (no reachable aim
     * for it), once with the base dropped.
     *
     * ### Why the base falls back to the direct placement
     * A base wins the tick's single use by the MinGain rule, but it only pays off once it is actually clicked. When
     * its click face cannot be aimed at right now, keeping it would spend the tick on nothing while a crystal
     * placement that the current wire rotation already hits was ready - and with a base that stays unaimable (no
     * reachable face at all) the crystal cycle would starve for good. So the base is dropped for this tick, the
     * placement runs, and the base is re-proposed next tick with the rotation already on its way (the rotation
     * requested in PLAN lands in this tick's move packet, i.e. AFTER the clicks - `Minecraft.java:1865, 1876`).
     */
    private fun resolve(
        view: WorldView,
        wire: Rotation,
        draft: Draft,
        rayIgnore: (Entity) -> Boolean,
        crystalSlot: HotbarItemSlot?,
    ): TickPlan {
        val eye = view.eye
        if (draft.hasAttack && !attackHits(eye, wire, draft, rayIgnore)) {
            val look = attackLook(eye, wire, draft, rayIgnore)
                ?: return resolve(view, wire, draft.withoutAttack(), rayIgnore, crystalSlot)
            return plan(draft, attackNow = false, useNow = false, look = look, placeHit = null)
        }

        val useHit = useHit(eye, wire, draft, rayIgnore)
        if (useHit == null && draft.base != null && draft.place != null && crystalSlot != null) {
            val baseLook = useLook(eye, wire, draft, rayIgnore)
            val fallback = resolve(view, wire, draft.withoutBase(crystalSlot), rayIgnore, crystalSlot)
            if (fallback.useNow) {
                return fallback.withLook(baseLook)
            }
        }

        val useNow = draft.hasUse && useHit != null
        val look = if (draft.hasUse && !useNow) useLook(eye, wire, draft, rayIgnore) else null
        return plan(draft, attackNow = draft.hasAttack, useNow = useNow, look = look, placeHit = useHit)
    }

    /**
     * True when a crystal placed at [candidate] would be thrown away by one of ours that is still waiting to be
     * detonated.
     *
     * An explosion removes every crystal within the blast WITHOUT detonating it: `EndCrystal.hurtServer` only runs
     * `level.explode` when the damage source is not `IS_EXPLOSION` (`EndCrystal.java:88-99`), and `ServerExplosion`
     * hurts every entity inside `dist <= 1.0` (`ServerExplosion.java:181-190`). So while one of our crystals is in
     * flight or standing unbroken, every further crystal placed inside its blast is simply lost - the aura would
     * stack two or three crystals per detonation and pay for all of them.
     *
     * Not counted, because they are gone before the placement is handled (the attack packet precedes the use packet
     * inside one tick): the crystal [detonating] this tick, the [phantom]'s pending placement, and anything the
     * ledger already marks attacked or chain-removed. Own crystals out of [BreakSettings.range] are not counted
     * either - we cannot detonate them, so waiting on them would stall the aura instead of protecting it.
     */
    private fun wastedByOwnBlast(
        view: WorldView,
        ledger: CrystalLedger,
        candidate: PlaceCandidate,
        detonating: EndCrystal?,
        phantom: PhantomAttack?,
    ): Boolean {
        val pending = ledger.pendingPlacement()
        if (pending != null && phantom == null &&
            inBlast(ExplosionMath.crystalCenter(pending.above.below()), candidate.center)
        ) {
            return true
        }

        val reachSq = breakRange * breakRange
        return view.crystals.any { crystal ->
            crystal !== detonating &&
                ledger.isOwn(crystal.id) &&
                !ledger.isAttacked(crystal.id) &&
                !ledger.isExpectedRemoved(crystal.id) &&
                crystal.boundingBox.distanceToSqr(view.eye) < reachSq &&
                inBlast(crystal.position(), candidate.center)
        }
    }

    /** Both points inside one explosion radius, using the vanilla feet-distance cut-off. */
    private fun inBlast(a: Vec3, b: Vec3): Boolean = ExplosionMath.distanceFraction(a, b) <= 1.0

    /**
     * IdPredict phantom for the newest pending placement, or null when disabled, nothing is pending, no id was
     * predicted, the placement is no longer FRESH, the id is already attacked, or the entity already exists
     * client-side (then it is a real candidate).
     *
     * ### Why freshness, and why it is the last guard against a kick
     * A predicted id is a guess: `CrystalLedger.predictNextId` (`state/CrystalLedger.kt:208-214`) answers
     * `maxSeenEntityId + 1` while the last three observed spawns had consecutive ids, and the only other check is
     * `level.getEntity(id) == null` - which is trivially true for an id no entity ever gets. A guess that lands on
     * an `ItemEntity`, an `ExperienceOrb`, the player itself or a non-attackable `AbstractArrow` does not miss, it
     * DISCONNECTS us: `ServerGamePacketListenerImpl.handleAttack` answers such a target with
     * `multiplayer.disconnect.invalid_entity_attacked`
     * (`net/minecraft/server/network/ServerGamePacketListenerImpl.java:1770-1775`), after the reach and
     * `PIERCING_WEAPON` tests (`:1768-1769`) have already passed.
     *
     * The window in which the guess is defensible is the one where OUR crystal's spawn packet is still in flight,
     * i.e. the tick right after the placement went out. [PENDING_MAX_AGE] therefore admits a `PendingPlacement`
     * stamped this tick or the previous one (`ledger.tick - pending.tick` in `0..1`); the placement is stamped in
     * `CrystalLedger.markPlaced` from `ActionExecutor.placeCrystal`, so the earliest a phantom can fire is the tick
     * after the placement. Older pendings are exactly the ones whose id most likely belongs to a foreign entity by
     * now, and they keep drifting further away with every entity the server spawns. The setting is opt-in and
     * default OFF; this narrows it, it does not replace [CrystalLedger.predictNextId]'s own evidence.
     */
    private fun phantomAttack(ledger: CrystalLedger): PhantomAttack? {
        if (!brk.idPredict) return null
        val pending = ledger.pendingPlacement() ?: return null
        val id = pending.predictedId ?: return null
        val age = ledger.tick - pending.tick
        if (age !in 0..PENDING_MAX_AGE || ledger.isAttacked(id) || world.getEntity(id) != null) return null

        val obsidian = pending.above.below()
        return PhantomAttack(id, ExplosionMath.crystalBox(obsidian), ExplosionMath.crystalCenter(obsidian))
    }

    /** A slot can be used: present and, with [SwitchMode.NONE], already held server-side. */
    private fun usable(slot: HotbarItemSlot?): Boolean =
        slot != null && (place.switchMode != SwitchMode.NONE || isHeld(slot))

    /** The offhand is always held; a hotbar slot is held when it is the slot the server has selected. */
    private fun isHeld(slot: HotbarItemSlot): Boolean =
        slot.isOffHand || SilentHotbar.serversideSlot == slot.hotbarIndex

    private fun attackHits(eye: Vec3, wire: Rotation, draft: Draft, rayIgnore: (Entity) -> Boolean): Boolean {
        val crystal = draft.attack?.crystal
        if (crystal != null) {
            return RayTests.hitsCrystal(eye, wire, crystal, breakRange, ignoreExcept(crystal, rayIgnore)) != null
        }

        val phantom = draft.phantom ?: return false
        return RayTests.hitsPhantomBox(eye, wire, phantom.box, breakRange, rayIgnore) != null
    }

    /** The wire hit of the planned use (base face or placement block), null when there is none or it misses. */
    private fun useHit(eye: Vec3, wire: Rotation, draft: Draft, rayIgnore: (Entity) -> Boolean): BlockHitResult? {
        val ignore = ignoreAlso(draft.attack?.crystal, rayIgnore)
        val base = draft.base
        if (base != null) {
            return RayTests.hitsBlock(eye, wire, base.clickPos, baseRange, ignore)
                ?.takeIf { it.direction == base.face }
        }

        val place = draft.place ?: return null
        return RayTests.hitsBlock(eye, wire, place.pos, placeRange, ignore)
    }

    /** Rule 2: a rotation that performs the attack, serving the placement as well when possible. */
    private fun attackLook(eye: Vec3, wire: Rotation, draft: Draft, rayIgnore: (Entity) -> Boolean): LookPoint? {
        val slack = AuraRotation.slackDegrees(rotation)
        val crystal = draft.attack?.crystal
        val place = draft.place
        if (crystal != null && place != null) {
            val serving = LookPoints.forPlacement(
                eye, wire, place.pos, placeRange, crystal, breakRange, ignoreAlso(crystal, rayIgnore), slack, BUDGET
            )
            if (serving != null && serving.servesAttack) return serving
        }
        if (crystal != null) {
            return LookPoints.forCrystal(eye, wire, crystal, breakRange, rayIgnore, slack, BUDGET)
        }

        val phantom = draft.phantom ?: return null
        return LookPoints.forPhantomBox(eye, wire, phantom.box, breakRange, rayIgnore, slack, BUDGET)
    }

    /**
     * Rule 3: a rotation for the deferred use. The attack (if any) runs this tick, so no crystal has to be served,
     * but the attacked crystal is ignored by the block ray - it is gone when the rotation lands.
     */
    private fun useLook(eye: Vec3, wire: Rotation, draft: Draft, rayIgnore: (Entity) -> Boolean): LookPoint? {
        val slack = AuraRotation.slackDegrees(rotation)
        val ignore = ignoreAlso(draft.attack?.crystal, rayIgnore)
        val base = draft.base
        if (base != null) {
            return LookPoints.forFace(eye, wire, base.clickPos, base.face, baseRange, ignore, slack, BUDGET)
        }

        val place = draft.place ?: return null
        return LookPoints.forPlacement(eye, wire, place.pos, placeRange, null, breakRange, ignore, slack, BUDGET)
    }

    private fun plan(
        draft: Draft,
        attackNow: Boolean,
        useNow: Boolean,
        look: LookPoint?,
        placeHit: BlockHitResult?,
    ): TickPlan = TickPlan(
        attack = draft.attack,
        phantomAttack = draft.phantom,
        place = draft.place,
        base = draft.base,
        attackNow = attackNow,
        useNow = useNow,
        look = look,
        slot = draft.slot,
        hand = draft.slot?.useHand ?: InteractionHand.MAIN_HAND,
        placeHit = placeHit ?: look?.toBlockHit(),
    )

    /** `BlockHitResult(location, direction, pos, inside = false)` (`BlockHitResult.java:17`) of a block look point. */
    private fun LookPoint.toBlockHit(): BlockHitResult? {
        val face = face ?: return null
        val pos = blockPos ?: return null
        return BlockHitResult(point, face, pos, false)
    }

    /** [ignore] with [entity] itself always pickable - a ray meant to hit it must be allowed to. */
    private fun ignoreExcept(entity: EndCrystal, ignore: (Entity) -> Boolean): (Entity) -> Boolean =
        { other -> other !== entity && ignore(other) }

    /** [ignore] extended by [entity] (this tick's attack crystal), unchanged when there is none. */
    private fun ignoreAlso(entity: EndCrystal?, ignore: (Entity) -> Boolean): (Entity) -> Boolean =
        if (entity == null) ignore else { other -> other === entity || ignore(other) }

    private companion object {
        /** Rays one look point search may trace. */
        const val BUDGET = 96

        /**
         * How many ticks old the pending placement of an IdPredict phantom may be ([phantomAttack]): 1, i.e. this
         * tick or the previous one - the window in which our own spawn packet can still be in flight.
         */
        const val PENDING_MAX_AGE = 1
    }
}

/** The actions under consideration before the wire tests decide what runs. */
private class Draft(
    val attack: BreakCandidate?,
    val phantom: PhantomAttack?,
    val place: PlaceCandidate?,
    val base: BasePlan?,
    val slot: HotbarItemSlot?,
) {

    val hasAttack: Boolean
        get() = attack != null || phantom != null

    val hasUse: Boolean
        get() = place != null || base != null

    fun withoutAttack(): Draft = Draft(null, null, place, base, slot)

    /** The same tick with the base dropped, so the direct placement it was shadowing can run instead. */
    fun withoutBase(slot: HotbarItemSlot?): Draft = Draft(attack, phantom, place, null, slot)
}
