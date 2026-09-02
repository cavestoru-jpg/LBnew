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
package net.ccbluex.liquidbounce.utils.aiming.features.processors.anglesmooth.impl

import net.ccbluex.liquidbounce.config.types.group.ModeValueGroup

/**
 * The Clone smoother tuned to land hits rather than to be indistinguishable from the recording.
 *
 * It is the same model, the same features and the same session as [CloneAngleSmooth] — nothing
 * hand-written is added to the step — but it runs the model at **Temperature 0** by default.
 * There the sampler stops drawing from the learned distribution and takes its centre instead:
 * the most likely movement state, the most likely mixture component and that component's mean,
 * and a click whenever the attack head is more than half sure. The step therefore always moves
 * toward the target by the amount the player typically would, never sideways by the noise the
 * player typically has, which is what turns "tracks like the player" into "tracks and connects".
 *
 * This mirrors how the Rockstar client's "neuro" aim assist applies its network: one
 * deterministic yaw/pitch delta per tick from the same recurrent model, scaled and put on the
 * grid, with no sampling in the loop. Its measured advantage over the sampled Clone in play is
 * exactly that — convergence is a property of the mean, not a statistic of the draw.
 *
 * The price is the one the sampled Clone was built to avoid: a deterministic policy answers the
 * same geometry with the same step every time, and the noise a discriminator was matched against
 * is gone. `.clone eval` reads the live Temperature from the *selected* clone smoother, so scoring
 * a model while CloneVrock is active reports this mode as it is actually deployed rather than the
 * sampled one. Raise Temperature here to buy some of that variation back; the setting is the same
 * knob, only its default differs.
 *
 * Everything else is inherited unchanged: the one-tick action buffer that keeps the wire timing of
 * the recording, the GCD quantisation, the drift rescue, click driving, and the linear fallback
 * when no model is selected. KillAura treats it as a Clone (it *is* one), so the forced NORMAL
 * rotation timing and model-driven clicking apply here too.
 */
class CloneVrockAngleSmooth(
    parent: ModeValueGroup<*>
) : CloneAngleSmooth(
    parent,
    name = "CloneVrock",
    aliases = arrayListOf("Vrock", "CloneV", "NeuroAura"),
    defaultTemperature = 0f,
    defaultDriveClicks = true
)
