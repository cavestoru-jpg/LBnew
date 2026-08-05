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

import net.ccbluex.liquidbounce.deeplearn.clone.FeatureSchema.FEATURES
import net.ccbluex.liquidbounce.deeplearn.clone.FeatureSchema.F_DELTA_YAW
import kotlin.math.abs
import kotlin.math.pow

/**
 * How much a training tick counts, taken from how rare its geometry is.
 *
 * The loss is a mean over ticks, and the error to the target is heavy-tailed: four ticks in five are
 * corrections of under 30°, while the turns that decide a fight are a few percent. An unweighted
 * mean is therefore almost entirely a description of small-correction behaviour, and a clone fitted
 * to it tracks a target well but cannot start a turn — which compounds, because falling behind puts
 * it in exactly the geometry it learnt least about.
 *
 * Weighting each tick by the inverse frequency of its |yaw error| bucket makes every band of turn
 * size contribute to the gradient comparably, instead of in proportion to how much of the recording
 * the player spent there.
 */
class CloneTickWeights(
    /** Upper bound in degrees of every bucket but the last, which catches everything above. */
    val edges: FloatArray,

    /**
     * Weight per bucket, averaging exactly 1 over the ticks it was fitted on so the loss keeps the
     * magnitude it would have had with every tick counting once.
     */
    val weights: FloatArray
) {

    fun weightFor(errorDegrees: Float) = weights[bucketOf(errorDegrees, edges)]

    /** The bucket that counts for most — the rarest geometry the recording holds. */
    val heaviest: Int
        get() = weights.indices.maxBy { weights[it] }

    /** Degree range of [bucket], for reporting. */
    fun describe(bucket: Int) = when (bucket) {
        0 -> "under %.0f°".format(edges[0])
        edges.size -> "past %.0f°".format(edges.last())
        else -> "%.0f-%.0f°".format(edges[bucket - 1], edges[bucket])
    }

    companion object {

        /**
         * Exponent on the inverse frequency.
         *
         * A half — the square root of the inverse frequency — is the softened form. Full inverse
         * frequency would hand a bucket holding 4% of the ticks twenty-five times the weight of one
         * holding half of them, which stops being emphasis and becomes a different dataset: the
         * bulk behaviour the clone spends most of a fight producing would be fitted from what is
         * effectively a handful of samples.
         */
        const val TAIL_EMPHASIS = 0.5

        /**
         * Ceiling on a bucket's weight before the average is taken back to 1.
         *
         * A band the player barely entered would otherwise decide whole batches by itself, and the
         * batches that happened to contain one of its ticks would pull the model further than that
         * much evidence supports. Six is reached at roughly one tick in thirty-six.
         */
        private const val MAX_WEIGHT = 6f

        /**
         * Bucket edges in degrees. Fixed rather than read off the profile's own quantiles: two
         * clones are only comparable if the same geometry falls in the same bucket for both, and
         * quantile edges would make each model's objective private to its recording.
         *
         * They follow what the aim is doing rather than equal shares of the data. On a measured
         * profile the shares come out near 47/24/13/8/4/4 percent, which is enough in every bucket
         * to estimate a share from:
         *   under 8   — the crosshair is already there; tracking and hand noise
         *   8 to 20   — an ordinary correction, the bulk of aiming
         *   20 to 45  — a turn, deliberate and quick
         *   45 to 90  — a large turn, the band that decides whether a clone can keep a target
         *   90 to 135 — most of a spin
         *   past 135  — the target is behind the player
         */
        val EDGES = floatArrayOf(8f, 20f, 45f, 90f, 135f)

        /**
         * Counts the ticks of [tensors] per bucket and turns the counts into weights.
         *
         * Fitted on the training split alone, for the same reason the feature normalization is: a
         * share taken over the held-out data would fold a property of it into the objective, and the
         * held-out loss would stop being a measurement.
         */
        fun fit(tensors: List<FeatureSchema.RowSource>, edges: FloatArray = EDGES): CloneTickWeights {
            val counts = countBuckets(tensors, edges)
            val total = counts.sum()
            if (total == 0L) {
                return CloneTickWeights(edges, FloatArray(counts.size) { 1f })
            }

            val weights = FloatArray(counts.size) { bucket ->
                val count = counts[bucket]
                if (count == 0L) {
                    // As rare as a bucket can be. The cap is what stops that from meaning infinity.
                    MAX_WEIGHT
                } else {
                    (total.toDouble() / count).pow(TAIL_EMPHASIS).toFloat().coerceAtMost(MAX_WEIGHT)
                }
            }

            var mean = 0.0
            for (bucket in weights.indices) {
                mean += weights[bucket].toDouble() * counts[bucket] / total
            }

            val scale = if (mean > 0.0) (1.0 / mean).toFloat() else 1f
            return CloneTickWeights(edges, FloatArray(weights.size) { weights[it] * scale })
        }

        /**
         * Scales a per-tick weight channel so the [scored] entries in it average exactly 1.
         *
         * A fitted table already averages 1 across the split it came from, but only part of that
         * split is ever scored — warmup ticks are cut and a capped dataset is a sub-sample — so the
         * average over what is scored drifts either way. Pinning it keeps the divisor in the loss
         * equal to the number of ticks, and so keeps the number a run reports on the scale it would
         * have had with no weighting at all.
         */
        fun normalizeMean(weight: FloatArray, scored: Int) {
            val sum = weight.sum()
            if (scored <= 0 || sum <= 0f) {
                return
            }

            val scale = scored / sum
            for (i in weight.indices) {
                weight[i] *= scale
            }
        }

        /**
         * Ticks per bucket, read from the raw feature rows.
         *
         * Raw degrees, before standardization: an edge given in standard deviations would stand for
         * a different angle on every profile, and for no fixed angle at all on one whose delta-yaw
         * column varied too little to be scaled by its own spread.
         *
         * A tick with no target has no error to bucket and carries a zero delta yaw, so it lands in
         * the first bucket. That is the intent — moving around between fights is behaviour the clone
         * still has to produce, so it is not scored down to nothing, but it needs no emphasis to be
         * learnt either.
         */
        private fun countBuckets(tensors: List<FeatureSchema.RowSource>, edges: FloatArray): LongArray {
            val counts = LongArray(edges.size + 1)

            for (tensor in tensors) {
                val rows = tensor.featureRows
                for (i in 0 until tensor.rowCount) {
                    counts[bucketOf(abs(rows[i * FEATURES + F_DELTA_YAW]), edges)]++
                }
            }

            return counts
        }

        private fun bucketOf(errorDegrees: Float, edges: FloatArray): Int {
            for (bucket in edges.indices) {
                if (errorDegrees < edges[bucket]) {
                    return bucket
                }
            }
            return edges.size
        }
    }
}
