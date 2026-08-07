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
package net.ccbluex.liquidbounce.deeplearn.clone

import ai.djl.Model
import ai.djl.ndarray.NDArray
import ai.djl.ndarray.NDList
import ai.djl.ndarray.NDManager
import ai.djl.ndarray.index.NDIndex
import ai.djl.ndarray.types.Shape
import ai.djl.training.ParameterStore
import net.ccbluex.liquidbounce.deeplearn.clone.FeatureSchema.FEATURES
import net.ccbluex.liquidbounce.deeplearn.clone.FeatureSchema.HEADS
import net.ccbluex.liquidbounce.deeplearn.clone.FeatureSchema.H_ATTACK
import net.ccbluex.liquidbounce.deeplearn.clone.FeatureSchema.H_AXIS_X
import net.ccbluex.liquidbounce.deeplearn.clone.FeatureSchema.H_AXIS_Y
import net.ccbluex.liquidbounce.deeplearn.clone.FeatureSchema.H_ZERO_X
import net.ccbluex.liquidbounce.deeplearn.clone.FeatureSchema.H_ZERO_Y
import net.ccbluex.liquidbounce.deeplearn.clone.FeatureSchema.K
import net.ccbluex.liquidbounce.deeplearn.clone.FeatureSchema.LOG_SIGMA_MAX
import net.ccbluex.liquidbounce.deeplearn.clone.FeatureSchema.LOG_SIGMA_MIN
import java.io.Closeable
import java.io.File
import java.util.random.RandomGenerator
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min

/**
 * A trained clone, ready to generate one tick of aim at a time.
 *
 * The GRU's hidden state is carried across calls rather than rebuilt from a window, so the model
 * stays inside whatever movement it is currently making. That state is the only thing that
 * distinguishes "the player is 3 ticks into a flick" from "the player just started one" given
 * otherwise identical geometry, so [resetState] must be called whenever the continuity is broken.
 */
class CloneModel private constructor(
    val name: String,
    val metadata: ModelMetadata,
    private val model: Model,
    private val net: CloneNet
) : Closeable {

    val normalization = metadata.normalization()

    /**
     * Read once, because [sampleAttack] runs on the tick thread. Zero on a model that carries no
     * calibration, which leaves the head exactly as it was trained rather than guessing at one.
     */
    private val attackBias = metadata.attackBias ?: 0f

    private val parameterStore = ParameterStore(model.getNDManager(), false)

    /** Owns the hidden state, which has to outlive the per-step scratch manager. */
    private val stateManager: NDManager = model.getNDManager().newSubManager()

    private var state: NDArray? = null

    private val heads = FloatArray(HEADS)

    @Volatile
    private var closed = false

    /**
     * Forgets the current movement. Call on target switch, on a gap in the tick stream, or on
     * world change — anywhere the next tick does not actually follow the previous one.
     */
    @Synchronized
    fun resetState() {
        state?.close()
        state = null
    }

    /**
     * One tick of generated behaviour: how far the mouse moved on each axis, in degrees before the
     * caller quantizes onto the sensitivity grid, and whether the player would have swung.
     */
    class Step(val deltaYaw: Float, val deltaPitch: Float, val attack: Boolean)

    /**
     * Runs one tick and samples an action from the predicted distribution.
     *
     * [features] must be raw (un-normalized) and laid out per [FeatureSchema]; normalization is
     * applied here so callers cannot use stale statistics.
     */
    @Synchronized
    fun step(features: FloatArray, temperature: Float, random: RandomGenerator): Step {
        require(features.size == FEATURES) { "Expected $FEATURES features, got ${features.size}" }
        check(!closed) { "Model '$name' is closed" }

        normalization.applyFeatures(features)

        model.getNDManager().newSubManager().use { scratch ->
            val input = scratch.create(features, Shape(1, 1, FEATURES.toLong()))
            val inputs = state?.let { NDList(input, it) } ?: NDList(input)

            val output = net.forward(parameterStore, inputs, false)
            output[0].toFloatArray().copyInto(heads)

            // The fresh state was allocated on the scratch manager, which is about to close.
            val nextState = output[1]
            nextState.detach()
            nextState.attach(stateManager)

            state?.close()
            state = nextState
        }

        return Step(
            deltaYaw = sample(H_ZERO_X, H_AXIS_X, 0, temperature, random),
            deltaPitch = sample(H_ZERO_Y, H_AXIS_Y, 1, temperature, random),
            attack = sampleAttack(temperature, random)
        )
    }

    /**
     * Whether the player would have swung on this tick, drawn from the attack head.
     *
     * Sampled rather than thresholded so click timing keeps its natural jitter: a player who
     * clicks at roughly 11 CPS does not click on an exact cadence, and a threshold would turn a
     * learned probability into precisely the kind of metronome the old clicker produces.
     *
     * [temperature] deliberately does not scale this, and does not scale the zero-movement heads
     * either — it belongs to the aim alone. Widening the click distribution would not make the
     * clone a looser version of the player, it would just make it swing at the wrong moments.
     * The only thing it decides here is sample versus threshold.
     */
    private fun sampleAttack(temperature: Float, random: RandomGenerator): Boolean {
        val probability = sigmoid(heads[H_ATTACK] + attackBias)
        return if (temperature <= 0f) {
            probability > 0.5f
        } else {
            random.nextFloat() < probability
        }
    }

    /**
     * The attack head's logit on each of [rowCount] raw feature rows in [rows], fed teacher-forced
     * as one continuous run.
     *
     * Raw, without [ModelMetadata.attackBias]: the bias is fitted against exactly these numbers and
     * added on top of them only at sampling time. Applying it here as well would make each
     * calibration measure the previous one, and running `.clone recalibrate` twice would stack two
     * corrections on a head that only ever needed one.
     *
     * [rows] is left as it was found, and so is the hidden state [step] carries, so measuring a
     * model cannot disturb a rollout that is using it.
     */
    @Synchronized
    fun attackLogits(rows: FloatArray, rowCount: Int): FloatArray {
        require(rows.size >= rowCount * FEATURES) { "Expected $rowCount rows of $FEATURES features" }
        check(!closed) { "Model '$name' is closed" }

        val result = FloatArray(rowCount)

        // The run is cut into chunks only to bound the size of one forward pass; the state is
        // carried across the cuts, so the model sees an unbroken sequence either way.
        val carrier = model.getNDManager().newSubManager()
        var carried: NDArray? = null

        try {
            var start = 0
            while (start < rowCount) {
                val length = min(LOGIT_CHUNK, rowCount - start)
                val chunk = rows.copyOfRange(start * FEATURES, (start + length) * FEATURES)
                for (t in 0 until length) {
                    normalization.applyFeatures(chunk, t * FEATURES)
                }

                model.getNDManager().newSubManager().use { scratch ->
                    val input = scratch.create(chunk, Shape(1, length.toLong(), FEATURES.toLong()))
                    val inputs = carried?.let { NDList(input, it) } ?: NDList(input)
                    val output = net.forward(parameterStore, inputs, false)

                    output[0].get(NDIndex(":, :, $H_ATTACK")).toFloatArray().copyInto(result, start)

                    val nextState = output[1]
                    nextState.detach()
                    nextState.attach(carrier)

                    carried?.close()
                    carried = nextState
                }

                start += length
            }
        } finally {
            carried?.close()
            carrier.close()
        }

        return result
    }

    /**
     * Draws from the hurdle model: first decide whether the mouse moved at all, then which mixture
     * component the move came from, then the move itself.
     *
     * [temperature] scales both the spread of the chosen component and the sharpness of the
     * component choice, so 0 collapses to the single most likely behaviour and values above 1
     * exaggerate the player's own variability.
     */
    private fun sample(
        zeroIndex: Int,
        axisOffset: Int,
        axis: Int,
        temperature: Float,
        random: RandomGenerator
    ): Float {
        val zeroProbability = sigmoid(heads[zeroIndex])
        if (temperature <= 0f) {
            if (zeroProbability > 0.5f) {
                return 0f
            }
        } else if (random.nextFloat() < zeroProbability) {
            return 0f
        }

        val component = sampleComponent(axisOffset, temperature, random)
        val mean = heads[axisOffset + K + component]

        val value = if (temperature <= 0f) {
            mean
        } else {
            val logSigma = heads[axisOffset + 2 * K + component]
                .coerceIn(LOG_SIGMA_MIN, LOG_SIGMA_MAX)
            mean + random.nextGaussian().toFloat() * exp(logSigma) * temperature
        }

        val degrees = normalization.denormalizeAction(value, axis)
        val limit = metadata.maxStep[axis] * MAX_STEP_TOLERANCE
        return degrees.coerceIn(-limit, limit)
    }

    private fun sampleComponent(axisOffset: Int, temperature: Float, random: RandomGenerator): Int {
        val scale = max(temperature, MIN_TEMPERATURE)

        var maximum = Float.NEGATIVE_INFINITY
        for (k in 0 until K) {
            maximum = max(maximum, heads[axisOffset + k] / scale)
        }

        var total = 0f
        val weights = FloatArray(K)
        for (k in 0 until K) {
            val w = exp(heads[axisOffset + k] / scale - maximum)
            weights[k] = w
            total += w
        }

        if (temperature <= 0f) {
            return weights.indices.maxBy { weights[it] }
        }

        var threshold = random.nextFloat() * total
        for (k in 0 until K) {
            threshold -= weights[k]
            if (threshold <= 0f) {
                return k
            }
        }
        return K - 1
    }

    @Synchronized
    override fun close() {
        if (closed) {
            return
        }
        closed = true

        state?.close()
        state = null
        stateManager.close()
        model.close()
    }

    companion object {
        /**
         * How far past the largest step ever recorded the model is allowed to go. A mixture tail
         * is unbounded, and one absurd sample would be a harder tell than any amount of smoothing.
         */
        private const val MAX_STEP_TOLERANCE = 1.1f

        private const val MIN_TEMPERATURE = 1e-3f

        /** Ticks per forward pass in [attackLogits]. A held-out split can run to six figures. */
        private const val LOGIT_CHUNK = 2048

        const val PARAMETER_PREFIX = "clone"

        private fun sigmoid(x: Float) = 1f / (1f + exp(-x))

        fun isModelFolder(folder: File) = folder.isDirectory && ModelMetadata.load(folder) != null

        /**
         * Loads a model from its folder, or returns `null` if it holds no compatible metadata.
         * Throws if the metadata is fine but the weights cannot be read, since that is a real
         * failure rather than an older or foreign folder.
         */
        fun load(folder: File): CloneModel? {
            val metadata = ModelMetadata.load(folder) ?: return null
            val net = CloneNet(metadata.hidden, metadata.layers)
            val model = Model.newInstance(folder.name)

            return runCatching {
                model.block = net
                model.load(folder.toPath(), PARAMETER_PREFIX)
                CloneModel(folder.name, metadata, model, net)
            }.onFailure {
                model.close()
            }.getOrThrow()
        }
    }
}
