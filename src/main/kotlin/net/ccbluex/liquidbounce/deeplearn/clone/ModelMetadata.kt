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

import net.ccbluex.liquidbounce.config.gson.publicGson
import net.ccbluex.liquidbounce.config.gson.util.readJson
import java.io.File
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/**
 * Everything needed to reproduce a model's inputs and interpret its outputs, stored next to the
 * weights.
 *
 * The weights alone are meaningless: fed a differently scaled feature vector, or read without the
 * action scale they were trained against, they produce confident nonsense rather than an error.
 * Shipping the schema version and the normalization with them is what makes a stale model
 * detectable instead of silently wrong.
 */
data class ModelMetadata(
    val schemaVersion: Int,
    val profile: String,

    val hidden: Int,
    val layers: Int,
    val window: Int,
    val stride: Int,

    val featureMean: FloatArray,
    val featureStd: FloatArray,
    val actionMean: FloatArray,
    val actionStd: FloatArray,

    val sampleCount: Int,
    val sequenceCount: Int,
    val epochs: Int,

    /** Epoch whose weights were kept — the one with the lowest held-out loss, not the last. */
    val bestEpoch: Int = 0,

    /**
     * Null when there was no number to report — no validation data, or training that produced a
     * NaN. Gson refuses to write NaN, so a "no value" has to be an absent value rather than a
     * special float, and an absent value is the honest thing to show anyway.
     */
    val trainLoss: Float?,
    val validationLoss: Float?,

    val trainGcd: Double,
    val sensitivity: Double,

    /** Largest step seen in training, in degrees, per axis. Bounds what inference may emit. */
    val maxStep: FloatArray,
    val zeroFraction: FloatArray,

    /** Share of training ticks that carried a swing — the click rate the clone should reproduce. */
    val attackRate: Float = 0f,

    /**
     * The 99th percentile of the angle to the target and of the distance to it, across training.
     *
     * A model asked about geometry well outside this has nothing to go on and will answer anyway,
     * confidently — which is the failure mode that does not announce itself. Recording the reach
     * of the training data is what makes "this profile never saw a 120° flick" something the user
     * can be told rather than something they discover in a fight.
     */
    val coverageAngle: Float = 0f,
    val coverageDistance: Float = 0f,

    /**
     * Median degrees moved towards the target per tick, bucketed by how far away the target was.
     * Bucket `i` covers angles `[i * APPROACH_BUCKET, (i + 1) * APPROACH_BUCKET)`.
     */
    val approachSpeed: FloatArray,

    /**
     * The |yaw error| buckets training weighted its ticks by: upper degree bounds, and the weight
     * each bucket carried.
     *
     * Null on a model that counted every tick alike. Nothing on the inference path reads them —
     * they are stored so that continuing this model trains against the same objective rather than
     * deriving a new one from whatever the recording has grown into since.
     */
    val errorBucketEdges: FloatArray? = null,
    val errorBucketWeights: FloatArray? = null,

    val seed: Long,
    val createdAt: Long,

    /** Discriminator AUC from the last `.clone eval` run, or `null` if it was never evaluated. */
    var evalAuc: Float? = null,

    /**
     * Logit added to the attack head before it is sampled, fitted by [CloneCalibration].
     *
     * Boxed and nullable on purpose. This is plain Gson with no Kotlin module, so a field absent
     * from the file is left at its JVM default and the Kotlin default argument never runs — for a
     * boxed float that default is `null`, which is what a model built before any of this was
     * stored should read as. A primitive would arrive as a fitted zero.
     */
    var attackBias: Float? = null,

    /** Share of the ticks the fit ran over that the head would swing on without [attackBias]. */
    var attackBiasRate: Float? = null,

    /** Share of those ticks that actually carried a swing — what [attackBias] reproduces. */
    var attackBiasTarget: Float? = null
) {

    val isCompatible: Boolean
        get() = schemaVersion == FeatureSchema.VERSION &&
            featureMean.size == FeatureSchema.FEATURES &&
            featureStd.size == FeatureSchema.FEATURES &&
            actionMean.size == 2 &&
            actionStd.size == 2

    fun normalization() = FeatureSchema.Normalization(featureMean, featureStd, actionMean, actionStd)

    /**
     * The tick weighting this model was trained against, or `null` when it carries none — which a
     * caller has to answer by fitting one, since a table read from a file it was not written to
     * matches nothing.
     */
    fun tickWeights(): CloneTickWeights? {
        val edges = errorBucketEdges ?: return null
        val weights = errorBucketWeights ?: return null

        return CloneTickWeights(edges, weights).takeIf { weights.size == edges.size + 1 }
    }

    /** Degrees per tick the player typically covers when the target is [angle] degrees away. */
    fun approachSpeedFor(angle: Float): Float {
        if (approachSpeed.isEmpty()) {
            return DEFAULT_APPROACH_SPEED
        }

        val bucket = (angle / APPROACH_BUCKET).toInt().coerceIn(0, approachSpeed.size - 1)
        return approachSpeed[bucket].coerceAtLeast(MIN_APPROACH_SPEED)
    }

    fun save(folder: File) {
        folder.mkdirs()
        write(folder.resolve(FILE_NAME), publicGson.toJson(this))
    }

    /**
     * Data classes with array members get identity equality from the compiler, which is wrong for
     * a value like this. Overridden so a metadata read back from disk compares equal to the one
     * that was written.
     */
    override fun equals(other: Any?): Boolean {
        if (this === other) {
            return true
        }
        if (other !is ModelMetadata) {
            return false
        }

        return schemaVersion == other.schemaVersion &&
            profile == other.profile &&
            hidden == other.hidden &&
            layers == other.layers &&
            createdAt == other.createdAt &&
            featureMean.contentEquals(other.featureMean) &&
            actionMean.contentEquals(other.actionMean)
    }

    override fun hashCode(): Int {
        var result = schemaVersion
        result = 31 * result + profile.hashCode()
        result = 31 * result + hidden
        result = 31 * result + layers
        result = 31 * result + createdAt.hashCode()
        return result
    }

    companion object {
        const val FILE_NAME = "metadata.json"

        /** Width of an [approachSpeed] bucket, in degrees. */
        const val APPROACH_BUCKET = 15f

        const val APPROACH_BUCKETS = 12

        private const val DEFAULT_APPROACH_SPEED = 12f
        private const val MIN_APPROACH_SPEED = 0.5f

        /**
         * Replaces [file] with [content] by writing beside it and moving over the top.
         *
         * A truncating write that fails halfway leaves a model that no longer loads, and the
         * weights next to it cost twenty minutes to produce.
         */
        fun write(file: File, content: String) {
            val temporary = file.resolveSibling("$FILE_NAME.tmp")
            temporary.writeText(content)

            try {
                Files.move(
                    temporary.toPath(),
                    file.toPath(),
                    StandardCopyOption.REPLACE_EXISTING,
                    StandardCopyOption.ATOMIC_MOVE
                )
            } catch (_: AtomicMoveNotSupportedException) {
                Files.move(temporary.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING)
            }
        }

        fun load(folder: File): ModelMetadata? {
            val file = folder.resolve(FILE_NAME)
            if (!file.isFile) {
                return null
            }

            return runCatching { file.readJson<ModelMetadata>() }
                .getOrNull()
                ?.takeIf { it.isCompatible }
        }
    }
}
