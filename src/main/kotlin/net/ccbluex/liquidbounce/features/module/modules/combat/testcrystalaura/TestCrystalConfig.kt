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

import net.ccbluex.liquidbounce.config.types.group.ToggleableValueGroup
import net.ccbluex.liquidbounce.config.types.group.ValueGroup
import net.ccbluex.liquidbounce.config.types.list.Tagged
import net.ccbluex.liquidbounce.event.EventListener
import net.ccbluex.liquidbounce.render.engine.type.Color4b
import net.ccbluex.liquidbounce.utils.aiming.features.MovementCorrection

/** How the aim reaches a look point: instantly ([SNAP]) or with a speed-limited turn ([SMOOTH]). */
enum class RotationMode(override val tag: String) : Tagged {
    SNAP("Snap"),
    SMOOTH("Smooth")
}

/**
 * How much of the mouse-sensitivity grid step (gcd) a look point may be off the exact aim:
 * [DITHER] allows most of a step, [EXACT] only half a step.
 */
enum class GridMode(override val tag: String) : Tagged {
    DITHER("Dither"),
    EXACT("Exact")
}

/** How the end crystal is brought into the hand before placing. */
enum class SwitchMode(override val tag: String) : Tagged {
    /** Server-side slot change only (silent hotbar); the client keeps showing the current item. */
    SILENT("Silent"),

    /** Real hotbar slot change, visible on the client. */
    NORMAL("Normal"),

    /** Never switch: only place while already holding an end crystal. */
    NONE("None")
}

/** Which entities the placement pick ray may pass through when aiming at the base block. */
enum class LookThrough(override val tag: String) : Tagged {
    /** Vanilla pick: any pickable entity in front of the block cancels the placement. */
    OFF("Off"),

    /** End crystals are ignored by the pick (they are attacked anyway). */
    CRYSTALS("Crystals"),

    /** Every entity is ignored by the pick. */
    ALL("All")
}

/** Whether the damage model honours the victim's vanilla invulnerability window (i-frames). */
enum class IFrameMode(override val tag: String) : Tagged {
    /** Model `LivingEntity.hurtServer`: inside the window only the delta above `lastHurt` is dealt. */
    RESPECT("Respect"),

    /** Evaluate every hit as if the victim were outside the window. */
    IGNORE("Ignore")
}

/** How far ahead target positions are extrapolated for the damage evaluation. */
enum class PredictMode(override val tag: String) : Tagged {
    /** Use the current position. */
    OFF("Off"),

    /** Extrapolate by a tick count derived from the latency. */
    AUTO("Auto"),

    /** Extrapolate by the configured tick count. */
    FIXED("Fixed")
}

/**
 * Placement settings: how far and how often crystals are placed, the damage thresholds a placement has to
 * meet, target prediction, how the crystal gets into the hand and whether a place may share a tick with a break.
 */
class PlaceSettings : ValueGroup("Place") {

    /** Maximum distance from the eye to the hit point on the clicked block face. */
    val range by float("Range", 4.5f, 1f..5.5f)

    /** Minimum time between two placements. */
    val delay by int("Delay", 0, 0..1000, "ms")

    /** Minimum effective damage the crystal must deal to the target. */
    val minDamage by float("MinDamage", 6f, 0f..40f)

    /** Maximum effective damage the crystal may deal to the local player. */
    val maxSelfDamage by float("MaxSelfDamage", 6f, 0f..40f)

    /** Never place a crystal whose explosion would be lethal for the local player. */
    val antiSuicide by boolean("AntiSuicide", true)

    /** Accept a placement that is lethal for the target even when it fails the damage thresholds. */
    val lethalOverride by boolean("LethalOverride", true)

    /**
     * Resistance level assumed for a victim whose real effect the client cannot see; `0` = assume none.
     *
     * The server sends `ClientboundUpdateMobEffectPacket` only to the affected player's own connection
     * (`ServerPlayer.onEffectAdded` / `onEffectUpdated`, `net/minecraft/server/level/ServerPlayer.java:1638-1655`)
     * and to players riding the entity (`LivingEntity.sendEffectToPassengers`, `LivingEntity.java:1069-1075`) —
     * never to trackers. `getEffect(RESISTANCE)` is therefore always null for a remote victim and the damage
     * model over-estimates it by 1.25x per level, up to predicting full damage against a victim that takes zero
     * at Resistance V. Raise this on servers where Resistance is common; it is only ever a fallback and never
     * lowers an effect the client can actually see (`WorldView.capture` takes `assumeResistance - 1`, an
     * amplifier, and `max`es it against the real reading — see `WorldView`).
     */
    val assumeResistance by int("AssumeResistance", 0, 0..5)

    /** Which entities the placement pick ray may pass through. */
    val lookThrough by enumChoice("LookThrough", LookThrough.CRYSTALS)

    /** Target position prediction for the damage evaluation. */
    val predict by enumChoice("Predict", PredictMode.AUTO)

    /** Extrapolation length used by [PredictMode.FIXED]. */
    val predictTicks by int("PredictTicks", 2, 0..10, "ticks")

    /** How the end crystal is brought into the hand. */
    val switchMode by enumChoice("Switch", SwitchMode.SILENT)

    /** Ticks the switched slot stays selected before swapping back. */
    val swapBack by int("SwapBack", 0, 0..20, "ticks")

    /** Allow a placement in the same tick as a break. */
    val sameTick by boolean("SameTick", true)
}

/**
 * Break settings: how far and how often crystals are attacked, id prediction, ownership filtering,
 * i-frame handling and how long to wait before attacking an unremoved crystal again.
 */
class BreakSettings : ValueGroup("Break") {

    /** Maximum distance from the eye to the hit point on the crystal box. */
    val range by float("Range", 3f, 1f..6f)

    /** Minimum time between two attacks. */
    val delay by int("Delay", 0, 0..1000, "ms")

    /** Attack our own placement by its predicted entity id before the spawn packet arrives. */
    val idPredict by boolean("IdPredict", false)

    /** Only attack crystals placed by this module. */
    val onlyOwn by boolean("OnlyOwn", false)

    /** Whether the damage model honours the victim's invulnerability window. */
    val iFrames by enumChoice("IFrames", IFrameMode.RESPECT)

    /** Ticks before an attacked but still present crystal is attacked again; 0 = derived from the ping. */
    val retryTicks by int("RetryTicks", 0, 0..40, "ticks")
}

/**
 * Rotation settings: snap or smooth aiming, grid alignment, how long the aim is held, movement correction,
 * the smooth-mode speed envelope, the return speed and the reset threshold.
 */
class RotationSettings : ValueGroup("Rotation") {

    /** Snap onto the look point or turn towards it with limited speed. */
    val mode by enumChoice("Mode", RotationMode.SNAP)

    /** Allowed deviation of a look point from the exact aim, in mouse-grid steps. */
    val grid by enumChoice("Grid", GridMode.DITHER)

    /** Ticks the rotation is kept after the last action. */
    val holdTicks by int("HoldTicks", 5, 1..20, "ticks")

    /** Movement correction applied while the aim is overridden. */
    val movementCorrection by enumChoice("MovementCorrection", MovementCorrection.SILENT)

    /** Upper turn speed per tick in [RotationMode.SMOOTH]. */
    val maxSpeed by float("MaxSpeed", 60f, 1f..180f, "°")

    /** Lower turn speed per tick in [RotationMode.SMOOTH]. */
    val minSpeed by float("MinSpeed", 15f, 1f..180f, "°")

    /** Fraction of the remaining angle covered per tick in [RotationMode.SMOOTH]. */
    val accel by float("Accel", 0.6f, 0.05f..1f)

    /** Turn speed per tick when returning to the player's own look direction. */
    val returnSpeed by float("ReturnSpeed", 30f, 1f..180f, "°")

    /** Angle below which the aim counts as reset to the player's own look direction. */
    val resetThreshold by float("ResetThreshold", 1f, 0.1f..5f, "°")
}

/**
 * Base placement (off by default): place an obsidian base first when a crystal on it would deal at least
 * [minGain] percent more damage than the best direct placement; [range] is the eye-to-hit-point limit for
 * placing the obsidian.
 */
class BasePlaceSettings(parent: EventListener) : ToggleableValueGroup(parent, "BasePlace", false) {

    /** Minimum damage gain over the best direct placement, in percent. */
    val minGain by float("MinGain", 20f, 0f..200f, "%")

    /** Maximum distance from the eye to the hit point when placing the obsidian. */
    val range by float("Range", 4.5f, 1f..5.5f)
}

/** Render settings: toggle for the plan overlay and its fill and outline colours. */
class RenderSettings : ValueGroup("Render") {

    /** Draw the planned placement, base and attack boxes. */
    val box by boolean("Box", true)

    /** Face colour of the placement box; the base box uses it at half alpha. */
    val fillColor by color("Fill", Color4b(0, 255, 0, 40))

    /** Outline colour of all boxes. */
    val outlineColor by color("Outline", Color4b(0, 255, 0, 180))
}
