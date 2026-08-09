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
package net.ccbluex.liquidbounce.features.module.modules.combat.killaura.features

import net.ccbluex.liquidbounce.config.types.list.Tagged
import net.ccbluex.liquidbounce.features.module.MinecraftShortcuts
import net.ccbluex.liquidbounce.features.module.modules.combat.criticals.ModuleCriticals
import net.ccbluex.liquidbounce.features.module.modules.combat.criticals.ModuleCriticals.CriticalsSelectionMode
import net.ccbluex.liquidbounce.features.module.modules.combat.killaura.KillAuraClicker
import net.ccbluex.liquidbounce.features.module.modules.combat.killaura.ModuleKillAura
import net.ccbluex.liquidbounce.features.module.modules.render.ModuleDebug.debugParameter
import net.ccbluex.liquidbounce.utils.input.InputTracker.isPressedOnAny
import net.ccbluex.liquidbounce.utils.network.sendStartSprinting
import net.ccbluex.liquidbounce.utils.network.sendStopSprinting

/**
 * How the aura drops sprint so a hit can crit.
 */
enum class SprintMode(override val tag: String) : Tagged {

    /**
     * A real reset: the sprint key is released, movement input is dropped and re-sprinting is
     * blocked until the hit goes out, exactly like a person w-tapping. Costs momentum and delays
     * the hit by a few ticks, but nothing about it is server-only.
     */
    LEGIT("Legit"),

    /**
     * A packet-side w-tap: `STOP_SPRINTING` immediately before the attack packet and
     * `START_SPRINTING` immediately after. Local movement is untouched — the client keeps its
     * sprint speed while the server resolves the hit as a non-sprint (and therefore crittable)
     * one, with knockback dealt as if we were not sprinting.
     */
    NORMAL("Normal"),
}

/**
 * KillAura sprint reset.
 *
 * You cannot crit while the server thinks you are sprinting, so every hit that should crit has to
 * be preceded by a sprint drop. This is the whole of that logic — the module only forwards the
 * three call sites ([preAttack], [postAttack], [onLegitSprint]) plus a per-tick [tick].
 *
 * Both modes are gated on crits actually being wanted and possible ([critsWanted]): with
 * `Criticals = Ignore` there is nothing to reset for and the whole feature stays out of the way.
 */
internal object KillAuraSprint : MinecraftShortcuts {

    /**
     * How long the attack is withheld during a [SprintMode.LEGIT] reset. Three ticks is enough for
     * the server to register the stop and for the fall to keep going.
     */
    private const val WITHHOLD_TICKS = 3

    /**
     * How much longer than [WITHHOLD_TICKS] the key stays up while waiting for the hit to actually
     * go out.
     *
     * The two are deliberately not the same number. Releasing the key the moment the attack becomes
     * allowed puts the re-sprint in `aiStep` *before* the hit — the game tick event fires at the
     * head of `Minecraft.tick`, the player moves afterwards — so the reset would be undone one tick
     * too early and the hit would land sprinting, which cannot crit. Worse, with `Criticals =
     * Always` that hit is then refused for sprinting and the next tick starts the reset over: a
     * loop that never lands a hit. So the hold outlives the withhold and [postAttack] is what
     * normally ends it; this is only the ceiling for when no hit ever comes.
     */
    private const val HOLD_GRACE_TICKS = 4

    /**
     * Only reset once we are genuinely falling. Above this the hit would land on the way up or at
     * the apex, where it cannot crit anyway, and the reset would be pure lost momentum.
     */
    private const val FALL_THRESHOLD = -0.07

    private const val NOT_RELEASING = Int.MIN_VALUE

    /**
     * True between [preAttack] and [postAttack] of a [SprintMode.NORMAL] hit — the server has been
     * told we stopped and still owes a `START_SPRINTING`.
     */
    private var restoreSprintAfterAttack = false

    /**
     * `player.tickCount` when the current release started, or [NOT_RELEASING].
     *
     * The elapsed time is read off the player's own tick counter rather than counted down by a
     * handler, because [tick] and the aura's attack pass are both `GameTickEvent` listeners on the
     * same module and nothing guarantees which of them the dispatcher reaches first. A clock both
     * of them merely *read* gives the same answer either way.
     */
    private var releaseStartedAt = NOT_RELEASING

    private val isReleasing
        get() = releaseStartedAt != NOT_RELEASING

    private val ticksSinceRelease
        get() = player.tickCount - releaseStartedAt

    /**
     * While set, the client may not (re-)start sprinting. Read by the `SprintEvent` handler in
     * [ModuleKillAura], which is what actually holds ModuleSprint off.
     */
    var blockSprint = false
        private set

    /**
     * While set, movement input is dropped. This is the "kill the motion" half of the legit reset:
     * a released W decelerates through normal friction, which is a movement the server can predict.
     * Zeroing the velocity outright would not be.
     */
    var isMotionStopped = false
        private set

    private val mode
        get() = ModuleKillAura.sprintMode

    /**
     * Whether a crit is both wanted and physically possible right now. `Criticals = Ignore` means
     * we do not care about crits at all, and the environment checks cover water, cobwebs, ladders,
     * levitation and the rest — [ModuleCriticals.allowsCriticalHit] is asked to ignore the ground
     * because every caller tests airborne-ness itself.
     */
    private val critsWanted
        get() = ModuleKillAura.criticalsSelectionMode != CriticalsSelectionMode.IGNORE &&
            ModuleCriticals.allowsCriticalHit(ignoreOnGround = true)

    /**
     * True when [preAttack] is going to drop sprint for the hit that is being gated right now.
     *
     * `Criticals = Always` refuses to swing unless *this* hit will crit, and vanilla will not crit
     * while sprinting — but in [SprintMode.NORMAL] the sprint is only dropped once the attack is
     * already committed, one step after that gate. Without this the two would deadlock: no hit
     * because we sprint, and no sprint drop because there is no hit.
     */
    val willStopSprintBeforeAttack
        get() = mode == SprintMode.NORMAL && player.wasSprinting && !player.onGround() && critsWanted

    /**
     * Runs immediately before the attack packet.
     *
     * [SprintMode.NORMAL] only: tell the server we stopped sprinting so it resolves the hit as a
     * non-sprint one. `wasSprinting` is deliberately left alone — it still describes what the
     * server will believe once [postAttack] has sent the matching start, so vanilla's
     * `sendIsSprintingIfNeeded` stays quiet instead of adding a third packet.
     */
    fun preAttack() {
        if (!willStopSprintBeforeAttack) {
            return
        }

        restoreSprintAfterAttack = true
        player.isSprinting = false
        network.sendStopSprinting()
    }

    /**
     * Runs immediately after the attack packet: closes the [SprintMode.NORMAL] w-tap, and for
     * [SprintMode.LEGIT] hands movement back and re-sprints if the player is still walking forward.
     */
    fun postAttack() {
        if (restoreSprintAfterAttack) {
            player.isSprinting = true
            network.sendStartSprinting()
            restoreSprintAfterAttack = false
        }

        // The hit is what a legit reset was waiting for, so it — not the timer — is what normally
        // ends the hold. Re-sprint straight away if the player is still walking forward, which is
        // what makes it a *reset* rather than a stop.
        if (mode == SprintMode.LEGIT && isReleasing) {
            endRelease()
            player.isSprinting = mc.options.keyUp.isPressedOnAny
        }
    }

    /**
     * The attack gate, consulted once per tick before the click decision is used.
     *
     * In [SprintMode.LEGIT] the reset has to happen *before* the hit, so on the tick the clicker
     * says it will click next, the key goes up and the attack is withheld for [WITHHOLD_TICKS].
     * Returns the incoming [canAttack] untouched in every other case.
     */
    fun onLegitSprint(canAttack: Boolean): Boolean {
        if (mode != SprintMode.LEGIT) {
            return canAttack
        }

        // A reset is already running. It owns these ticks: nothing goes out while the attack is
        // still withheld, and no second reset starts on top of the first.
        if (isReleasing) {
            return canAttack && ticksSinceRelease >= WITHHOLD_TICKS
        }

        if (!shouldLegitReset()) {
            return canAttack
        }

        beginRelease()
        return false
    }

    /**
     * Ticks the reset down. Driven from a plain game-tick handler rather than a scheduled task so
     * that it keeps running through the ticks the aura itself bails out of.
     */
    fun tick() {
        if (!isReleasing) {
            return
        }

        ModuleKillAura.debugParameter("Sprint Release Ticks") { ticksSinceRelease }

        if (ticksSinceRelease >= WITHHOLD_TICKS + HOLD_GRACE_TICKS) {
            endRelease()
        }
    }

    /**
     * Drops every reset in progress. Called when the module is disabled and whenever the target is
     * lost — a half-finished release must never outlive the fight that started it.
     */
    fun reset() {
        restoreSprintAfterAttack = false

        if (isReleasing || blockSprint || isMotionStopped) {
            endRelease()
        }
    }

    private fun shouldLegitReset() = critsWanted &&
        !player.onGround() &&
        player.isSprinting &&
        player.deltaMovement.y < FALL_THRESHOLD &&
        KillAuraClicker.willClickAt(1)

    private fun beginRelease() {
        releaseStartedAt = player.tickCount
        blockSprint = true
        isMotionStopped = true

        player.isSprinting = false
        mc.options.keySprint.isDown = false
    }

    private fun endRelease() {
        releaseStartedAt = NOT_RELEASING
        blockSprint = false
        isMotionStopped = false

        // Hand the key back to the hardware rather than to whatever we forced it to.
        mc.options.keySprint.isDown = mc.options.keySprint.isPressedOnAny
    }

}
