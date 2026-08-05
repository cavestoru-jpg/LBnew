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

import ai.djl.ndarray.NDArray
import ai.djl.ndarray.NDList
import ai.djl.ndarray.NDManager
import ai.djl.ndarray.index.NDIndex
import ai.djl.ndarray.types.Shape
import ai.djl.nn.Activation
import ai.djl.training.loss.Loss
import net.ccbluex.liquidbounce.deeplearn.clone.FeatureSchema.H_ATTACK
import net.ccbluex.liquidbounce.deeplearn.clone.FeatureSchema.H_AXIS_X
import net.ccbluex.liquidbounce.deeplearn.clone.FeatureSchema.H_AXIS_Y
import net.ccbluex.liquidbounce.deeplearn.clone.FeatureSchema.K
import net.ccbluex.liquidbounce.deeplearn.clone.FeatureSchema.L_ATTACKED
import net.ccbluex.liquidbounce.deeplearn.clone.FeatureSchema.LOG_SIGMA_MAX
import net.ccbluex.liquidbounce.deeplearn.clone.FeatureSchema.LOG_SIGMA_MIN
import net.ccbluex.liquidbounce.deeplearn.clone.FeatureSchema.L_DX
import net.ccbluex.liquidbounce.deeplearn.clone.FeatureSchema.L_IS_ZERO_X

/**
 * Negative log-likelihood of a hurdle model: a Bernoulli "did the mouse move at all" head plus a
 * Gaussian mixture over the size of the move, per axis.
 *
 * Training a regression on the mouse deltas with a squared error — as the previous system did —
 * fits the *conditional mean*, which is the smoothest curve consistent with the data and therefore
 * the least human one. A likelihood over the whole distribution is what lets the model reproduce
 * the shape of the player's noise instead of averaging it away.
 *
 * Labels: `[(B, T, 4) targets, (B, T, 1) per-tick weight]` where targets are
 * `[dxNormalized, dyNormalized, isZeroX, isZeroY]`. The result is the weighted mean over ticks, so a
 * weight of zero drops a tick — which is how warmup ticks are excluded — and anything above it says
 * how much that tick counts relative to the rest.
 * Predictions: `[(B, T, HEADS) heads, state]` — the state is ignored here.
 */
class CloneLoss(
    /**
     * Weight on attack ticks relative to quiet ones.
     *
     * Attacks are a small minority of all ticks — a profile is mostly walking around — and an
     * unweighted cross entropy on a 2% class settles near "never swings", which is exactly what a
     * clone trained without this does. Set from the observed attack rate so the two classes carry
     * comparable gradient.
     */
    private val attackWeight: Float = 1f
) : Loss("CloneLoss") {

    override fun evaluate(labels: NDList, predictions: NDList): NDArray {
        val heads = predictions[0]
        val targets = labels[0]
        val weight = labels[1].squeeze(-1)

        val zeroLogits = heads.get(NDIndex(":, :, 0:2"))
        val isZero = targets.get(NDIndex(":, :, $L_IS_ZERO_X:${L_IS_ZERO_X + 2}"))

        // Binary cross entropy from logits: softplus(z) - z * t. Numerically safe for large |z|
        // because softPlus is, and it avoids taking a log of a sigmoid that may have saturated.
        val zeroLoss = Activation.softPlus(zeroLogits)
            .sub(zeroLogits.mul(isZero))
            .sum(intArrayOf(-1))

        // The attack head is scored on every tick, including the ones where the axes did not move:
        // "held still and did not swing" is as much a part of the click pattern as swinging is.
        //
        // Class-weighted cross entropy from logits, in the form that stays stable for large |z|:
        //   w * t * softplus(-z) + (1 - t) * softplus(z)
        val attackLogit = heads.get(NDIndex(":, :, $H_ATTACK"))
        val attacked = targets.get(NDIndex(":, :, $L_ATTACKED"))
        val attackLoss = Activation.softPlus(attackLogit.neg())
            .mul(attacked)
            .mul(attackWeight)
            .add(Activation.softPlus(attackLogit).mul(attacked.neg().add(1f)))

        // A zero step carries no size information, so the mixture is only scored where the player
        // actually moved. Otherwise the mixture would be pulled towards zero twice over.
        val nonZeroX = isZero.get(NDIndex(":, :, 0")).neg().add(1f)
        val nonZeroY = isZero.get(NDIndex(":, :, 1")).neg().add(1f)

        val mixtureLoss = mixtureNll(heads, targets.get(NDIndex(":, :, $L_DX")), H_AXIS_X)
            .mul(nonZeroX)
            .add(mixtureNll(heads, targets.get(NDIndex(":, :, ${L_DX + 1}")), H_AXIS_Y).mul(nonZeroY))

        val total = zeroLoss.add(attackLoss).add(mixtureLoss).mul(weight)
        return total.sum().div(weight.sum().maximum(1f))
    }

    /**
     * `-log sum_k softmax(logits)_k * N(x | mu_k, sigma_k)` for one axis, evaluated with the
     * log-sum-exp trick (DJL has no built-in) so a confident component cannot overflow.
     */
    private fun mixtureNll(heads: NDArray, x: NDArray, offset: Int): NDArray {
        val logits = heads.get(NDIndex(":, :, $offset:${offset + K}"))
        val mu = heads.get(NDIndex(":, :, ${offset + K}:${offset + 2 * K}"))
        val logSigma = heads.get(NDIndex(":, :, ${offset + 2 * K}:${offset + 3 * K}"))
            .clip(LOG_SIGMA_MIN, LOG_SIGMA_MAX)

        val standardized = x.expandDims(-1).sub(mu).div(logSigma.exp())
        val componentLogProb = logSigma.neg()
            .sub(HALF_LOG_TWO_PI)
            .sub(standardized.pow(2).mul(0.5f))

        val weighted = logits.logSoftmax(-1).add(componentLogProb)
        val maximum = weighted.max(intArrayOf(-1), true)
        val logSumExp = weighted.sub(maximum).exp().sum(intArrayOf(-1), true).log().add(maximum)

        return logSumExp.squeeze(-1).neg()
    }

    companion object {
        private val HALF_LOG_TWO_PI = (0.5 * Math.log(2.0 * Math.PI)).toFloat()

        /** Weight used by [selfTest], chosen so the weighting path is actually exercised. */
        private const val SELF_TEST_WEIGHT = 2f

        /**
         * Turns an observed attack rate into a class weight. Balanced weighting is `(1-p)/p`;
         * the cap keeps a profile that barely fought from producing a weight so large that the
         * few attack ticks it does contain drown out everything else.
         */
        fun weightForRate(rate: Float): Float {
            if (rate <= 0f || rate >= 1f) {
                return 1f
            }
            return ((1f - rate) / rate).coerceIn(1f, MAX_ATTACK_WEIGHT)
        }

        private const val MAX_ATTACK_WEIGHT = 25f

        /**
         * Loss of the case built by [selfTest], worked out by hand.
         *
         * The scored tick has every logit at zero, a yaw axis that did not move, a pitch axis that
         * did (drawn from three identical unit Gaussians centred on it), and an attack scored at
         * [SELF_TEST_WEIGHT]:
         *
         *   zero heads = 2 * softplus(0)                  = 2 ln2         = 1.3862944
         *   attack     = 2 * softplus(0)                  = 2 ln2         = 1.3862944
         *   mixture    = 0.5 ln(2 pi)   (pitch axis only)                 = 0.9189385
         *
         * The yaw mixture drops out because that axis did not move, and the first tick is masked
         * out entirely.
         */
        const val SELF_TEST_EXPECTED = 3.6915273f

        const val SELF_TEST_TOLERANCE = 1e-4f

        /**
         * Runs the loss over a two-tick batch whose answer is known in closed form.
         *
         * Worth the few milliseconds before every training run: the likely faults here are a
         * flipped sign in the cross entropy, a slice that reads the wrong head, or a warmup mask
         * that does not actually mask. None of those crash — they just train a model that is
         * quietly wrong, and the first sign would be a clone that behaves oddly hours later. The
         * unscored tick is deliberately filled with extreme values so a broken mask blows the
         * number up instead of nudging it.
         */
        fun selfTest(): Float {
            val heads = floatArrayOf(
                // Masked tick: absurd values that must not reach the result.
                50f, 50f, 50f,
                10f, 10f, 10f, 100f, 100f, 100f, 3f, 3f, 3f,
                10f, 10f, 10f, 100f, 100f, 100f, 3f, 3f, 3f,
                // Scored tick: uniform mixture of unit Gaussians at zero, even logits throughout.
                0f, 0f, 0f,
                0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f,
                0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f
            )
            val labels = floatArrayOf(
                50f, 50f, 0f, 0f, 0f,
                0f, 0f, 1f, 0f, 1f
            )
            val mask = floatArrayOf(0f, 1f)

            NDManager.newBaseManager().use { manager ->
                val predictions = NDList(
                    manager.create(heads, Shape(1, 2, FeatureSchema.HEADS.toLong()))
                )
                val labelList = NDList(
                    manager.create(labels, Shape(1, 2, FeatureSchema.LABELS.toLong())),
                    manager.create(mask, Shape(1, 2, 1))
                )

                return CloneLoss(SELF_TEST_WEIGHT).evaluate(labelList, predictions).getFloat()
            }
        }
    }
}
