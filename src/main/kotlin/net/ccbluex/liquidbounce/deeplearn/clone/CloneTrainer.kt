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
import ai.djl.engine.Engine
import ai.djl.ndarray.NDArray
import ai.djl.ndarray.NDManager
import ai.djl.ndarray.index.NDIndex
import ai.djl.ndarray.types.Shape
import ai.djl.training.DefaultTrainingConfig
import ai.djl.training.Trainer
import ai.djl.training.dataset.ArrayDataset
import ai.djl.training.initializer.XavierInitializer
import ai.djl.training.optimizer.Adam
import ai.djl.training.tracker.Tracker
import net.ccbluex.liquidbounce.deeplearn.DeepLearningEngine
import net.ccbluex.liquidbounce.deeplearn.clone.FeatureSchema.FEATURES
import net.ccbluex.liquidbounce.deeplearn.clone.FeatureSchema.F_DELTA_YAW
import net.ccbluex.liquidbounce.deeplearn.clone.FeatureSchema.F_PREV_DX
import net.ccbluex.liquidbounce.deeplearn.clone.FeatureSchema.F_PREV_DY
import net.ccbluex.liquidbounce.deeplearn.clone.FeatureSchema.LABELS
import net.ccbluex.liquidbounce.deeplearn.clone.FeatureSchema.L_ATTACKED
import net.ccbluex.liquidbounce.deeplearn.clone.FeatureSchema.L_DX
import net.ccbluex.liquidbounce.deeplearn.clone.FeatureSchema.L_IS_ZERO_X
import net.ccbluex.liquidbounce.deeplearn.clone.FeatureSchema.WARMUP
import net.ccbluex.liquidbounce.deeplearn.clone.data.AimSequence
import java.io.File
import java.nio.file.Files
import kotlin.math.abs
import kotlin.math.max
import kotlin.random.Random

/**
 * Trains a clone from a recorded profile.
 *
 * Everything runs on the CPU inside the client — the model is small enough (about 100k parameters)
 * that a typical session trains in a couple of minutes, and keeping it in-process means the player
 * never has to move data anywhere to retrain.
 */
object CloneTrainer {

    const val DEFAULT_EPOCHS = 40

    /** Hidden units unless the caller overrides them. See [CloneNet.suggestedHidden]. */
    const val DEFAULT_HIDDEN = 128
    const val WINDOW = 64
    const val BATCH = 64

    private const val BASE_STRIDE = 16
    private const val WIDE_STRIDE = 32

    /** Above this many ticks the stride widens, to keep the window tensor off the memory cliff. */
    private const val WIDE_STRIDE_THRESHOLD = 300_000

    /** Hard ceiling on windows; beyond this the dataset is sub-sampled and the drop is reported. */
    private const val MAX_WINDOWS = 40_000

    private const val VALIDATION_FRACTION = 0.1
    private const val MIN_VALIDATION_SEQUENCES = 1

    /**
     * Below this many sequences, holding a whole one out would cost too large a share of the data,
     * so the split happens inside the sequences instead.
     */
    private const val MIN_SEQUENCES_TO_SPLIT_WHOLE = 8

    private const val BASE_LEARNING_RATE = 1e-3f
    private const val FINAL_LEARNING_RATE = 1e-5f
    private const val IMPROVE_LEARNING_RATE = 1e-4f

    /**
     * Standard deviation of the Gaussian noise mixed into the previous-action channels of every
     * training batch, in standardized units — see [perturbPreviousActions].
     *
     * At inference the model is fed its own sampled history, which is never exactly what a human
     * would have done; trained purely on ground truth it would drift the first time its own step
     * differed slightly. Perturbing that channel during training is the cheap half of scheduled
     * sampling — it buys the robustness without unrolling the graph tick by tick. Fresh per batch:
     * an earlier version wrote the noise into the dataset once, so every epoch saw the *same*
     * offset on the same window — a fixed bias the network memorises rather than an augmentation.
     */
    private const val ACTION_NOISE = 0.15f

    class Progress(
        val onMessage: (String) -> Unit,
        val onProgress: (epoch: Int, epochs: Int, fraction: Float) -> Unit
    )

    class Result(
        val metadata: ModelMetadata,
        val trainLoss: Float,
        val validationLoss: Float,
        val windows: Int,
        val droppedWindows: Int
    )

    class NoDataException(message: String) : Exception(message)

    /**
     * Trains [name] on [profile] and writes weights plus metadata into the model folder.
     *
     * When [continueFrom] names an existing model its weights are the starting point and the
     * learning rate is lowered, so a second session refines the clone rather than restarting it.
     */
    @Suppress("LongMethod", "CyclomaticComplexMethod")
    fun train(
        name: String,
        profile: String,
        epochs: Int = DEFAULT_EPOCHS,
        hidden: Int = DEFAULT_HIDDEN,
        layers: Int = 1,
        seed: Long = DEFAULT_SEED,
        continueFrom: File? = null,
        progress: Progress
    ): Result {
        require(DeepLearningEngine.isInitialized) { "Deep learning engine is not initialized" }

        val selfTest = CloneLoss.selfTest()
        if (abs(selfTest - CloneLoss.SELF_TEST_EXPECTED) > CloneLoss.SELF_TEST_TOLERANCE) {
            throw IllegalStateException(
                "Loss self-test failed: got $selfTest, expected ${CloneLoss.SELF_TEST_EXPECTED}. " +
                    "Refusing to train against a broken objective."
            )
        }

        val parsed = AimSequence.parseDetailed(profile)
        val sequences = parsed.sequences
        if (sequences.isEmpty()) {
            throw NoDataException(
                if (parsed.wrongVersion > 0) {
                    "Profile '$profile' only holds recordings made by a different build " +
                        "(schema v${AimSequence.VERSION} expected) — record again, or update the " +
                        "client that produced them"
                } else {
                    "No usable sequences in profile '$profile'"
                }
            )
        }

        val loadedTicks = sequences.sumOf { it.ticks.size }
        val combatTicks = sequences.sumOf { sequence -> sequence.ticks.count { it.hasTarget } }
        progress.onMessage(
            "Loaded %d sequences, %d ticks, %.0f%% with a target".format(
                sequences.size,
                loadedTicks,
                if (loadedTicks == 0) 0f else combatTicks.toFloat() / loadedTicks * 100f
            )
        )
        if (parsed.wrongVersion > 0) {
            progress.onMessage(
                "Skipped ${parsed.wrongVersion} sequences written by a build with a different " +
                    "schema — this client expects v${AimSequence.VERSION}."
            )
        }
        if (parsed.unreadableFiles > 0) {
            progress.onMessage(
                "Could not read ${parsed.unreadableFiles} file(s) in the profile — likely a crash " +
                    "mid-write. Whatever they held is not part of this training run."
            )
        }

        // The engine RNG drives the weight initialisation (and the batch noise below); without
        // this the recorded seed reproduced the data split but not the model.
        Engine.getInstance().setRandomSeed(seed.toInt())

        val random = Random(seed)
        val split = split(sequences, seed)
        if (split.train.isEmpty()) {
            throw NoDataException("Profile '$profile' has too few sequences to train on")
        }

        val trainTensors = split.train.map(::SequenceTensor)
        val validationTensors = split.validation.map(::SequenceTensor)

        val normalization = FeatureSchema.Normalization.fit(trainTensors)
        val totalTicks = trainTensors.sumOf { it.rowCount }
        val stride = if (totalTicks > WIDE_STRIDE_THRESHOLD) WIDE_STRIDE else BASE_STRIDE

        // Attacks are a small minority of ticks, so the attack head is weighted by how rare they
        // actually were. Without this the head settles on "never swings" and the aura goes quiet.
        val attackRate = attackRate(trainTensors)
        val attackWeight = CloneLoss.weightForRate(attackRate)
        progress.onMessage(
            "Attacks on %.1f%% of ticks — weighting them %.1fx".format(attackRate * 100f, attackWeight)
        )

        // Continuing a model keeps its buckets instead of refitting them: the weights *are* half the
        // objective, and a recording that has grown since would otherwise silently move the target
        // the second run is aiming at. The same holds for which ticks are scored at all.
        val previous = continueFrom?.let { ModelMetadata.load(it) }
        val weighting = previous?.tickWeights() ?: CloneTickWeights.fit(trainTensors)
        val heaviest = weighting.heaviest
        val disengaged = weighting.weights.lastIndex
        progress.onMessage(
            ("Leaning on the committed turn — %s counts %.1fx, %s only %.1fx. Train and validation " +
                "are weighted means from here, so they only line up roughly with what earlier runs " +
                "reported.").format(
                weighting.describe(heaviest),
                weighting.weights[heaviest],
                weighting.describe(disengaged),
                weighting.weights[disengaged]
            )
        )

        val disengagement = previous?.disengagement() ?: CloneDisengagement()
        val trainMarks = disengagement.markAll(trainTensors)
        progress.onMessage(
            ("%.1f%% of the training ticks sit in a stretch where the player had stopped fighting " +
                "— turned away, idle, walking off with a target still in range. Counting them %.2fx.")
                .format(trainMarks.share * 100f, disengagement.weight)
        )

        val parameters = CloneNet.parameterCount(hidden, layers)
        val suggested = CloneNet.suggestedHidden(totalTicks)
        progress.onMessage("Model has $parameters parameters for $totalTicks ticks")
        if (hidden > suggested) {
            progress.onMessage(
                "That is oversized for this much data — ${suggested} hidden units " +
                    "(${CloneNet.parameterCount(suggested, layers)} parameters) fits it. " +
                    "Watch whether validation loss follows training loss."
            )
        }

        val trainWindows = buildWindows(
            tensors = trainTensors,
            marks = trainMarks,
            normalization = normalization,
            weighting = weighting,
            stride = stride,
            random = random
        )
        val validationWindows = buildWindows(
            tensors = validationTensors,
            // Held out under the same objective. A validation loss that scored the disengaged
            // stretches training refused to learn would not be measuring the same thing.
            marks = disengagement.markAll(validationTensors),
            normalization = normalization,
            weighting = weighting,
            stride = stride,
            random = random
        )

        if (trainWindows.count == 0) {
            throw NoDataException("Profile '$profile' has no sequence long enough for a $WINDOW tick window")
        }
        if (trainWindows.dropped > 0) {
            progress.onMessage("Capped at ${trainWindows.count} windows, dropped ${trainWindows.dropped}")
        }

        val net = CloneNet(hidden, layers)
        val model = Model.newInstance(name)
        model.block = net

        continueFrom?.let { folder ->
            runCatching { model.load(folder.toPath(), CloneModel.PARAMETER_PREFIX) }
                .onFailure { progress.onMessage("Could not continue from existing weights, starting fresh") }
        }

        var trainLoss = Float.NaN
        var validationLoss = Float.NaN

        var bestValidation = Float.POSITIVE_INFINITY
        var bestTrain = Float.NaN
        var bestEpoch = 0
        val checkpoint = Files.createTempDirectory("clone-checkpoint")

        // The finally is what keeps an engine error mid-epoch from leaving checkpoint folders
        // behind in the temp directory for every failed run.
        try {
            NDManager.newBaseManager().use { manager ->
                val trainSet = trainWindows.toDataset(manager)
                val validationSet = validationWindows.takeIf { it.count > 0 }?.toDataset(manager)

                val steps = max(1, epochs * ((trainWindows.count + BATCH - 1) / BATCH))
                val baseRate = if (continueFrom == null) BASE_LEARNING_RATE else IMPROVE_LEARNING_RATE
                val config = DefaultTrainingConfig(CloneLoss(attackWeight))
                    .optInitializer(XavierInitializer(), "weight")
                    .optOptimizer(
                        Adam.builder()
                            .optLearningRateTracker(
                                Tracker.cosine()
                                    .setBaseValue(baseRate)
                                    .optFinalValue(FINAL_LEARNING_RATE)
                                    .setMaxUpdates(steps)
                                    .build()
                            )
                            .build()
                    )

                model.newTrainer(config).use { trainer ->
                    trainer.initialize(Shape(BATCH.toLong(), WINDOW.toLong(), FEATURES.toLong()))

                    // Overwrite one checkpoint rather than accumulating numbered ones: DJL derives
                    // the file's epoch from what is already in the folder unless this property
                    // pins it.
                    model.setProperty("Epoch", "0")

                    for (epoch in 1..epochs) {
                        trainLoss = runEpoch(trainer, trainSet, epoch, epochs, progress)
                        validationLoss = validationSet?.let { evaluate(trainer, it) } ?: Float.NaN

                        // The last epoch is rarely the best one. Training loss keeps falling long
                        // past the point where the model stops learning the behaviour and starts
                        // learning the particular windows it was shown; only the held-out loss can
                        // tell those apart, so the weights that scored best on it are kept.
                        if (validationLoss.isFinite() && validationLoss < bestValidation) {
                            bestValidation = validationLoss
                            bestTrain = trainLoss
                            bestEpoch = epoch
                            model.save(checkpoint, CloneModel.PARAMETER_PREFIX)
                        }

                        progress.onMessage(
                            "Epoch %d/%d — train %.4f, validation %s%s".format(
                                epoch,
                                epochs,
                                trainLoss,
                                if (validationLoss.isNaN()) "n/a" else "%.4f".format(validationLoss),
                                if (bestEpoch == epoch) "  <- best" else ""
                            )
                        )
                    }
                }
            }

            // Roll back to the best epoch. Nothing to roll back to when there was no validation
            // data — then the last epoch is all there is, and the user is told the choice was not
            // made.
            if (bestEpoch in 1 until epochs) {
                runCatching { model.load(checkpoint, CloneModel.PARAMETER_PREFIX) }
                    .onSuccess {
                        trainLoss = bestTrain
                        validationLoss = bestValidation
                        progress.onMessage(
                            "Kept epoch %d (validation %.4f) — later epochs were fitting the recording"
                                .format(bestEpoch, bestValidation)
                        )
                    }
                    .onFailure {
                        progress.onMessage("Could not restore the best epoch, keeping the last one")
                    }
            } else if (bestEpoch == epochs) {
                progress.onMessage("Validation was still improving at the last epoch — try more")
            }
        } finally {
            checkpoint.toFile().deleteRecursively()
        }

        if (!trainLoss.isFinite()) {
            progress.onMessage("Training diverged — the loss is not a number. The model is unusable.")
        }
        if (!validationLoss.isFinite()) {
            progress.onMessage(
                "No validation data — record more, or in more separate sessions, to get a held-out score."
            )
        }

        val folder = CloneModels.folderOf(name)
        folder.mkdirs()
        model.save(folder.toPath(), CloneModel.PARAMETER_PREFIX)
        model.close()

        val metadata = ModelMetadata(
            schemaVersion = FeatureSchema.VERSION,
            profile = profile,
            hidden = hidden,
            layers = layers,
            window = WINDOW,
            stride = stride,
            featureMean = normalization.mean,
            featureStd = normalization.std,
            actionMean = normalization.actionMean,
            actionStd = normalization.actionStd,
            sampleCount = totalTicks,
            sequenceCount = split.train.size,
            epochs = epochs,
            bestEpoch = bestEpoch,
            trainLoss = trainLoss.takeIf { it.isFinite() },
            validationLoss = validationLoss.takeIf { it.isFinite() },
            trainGcd = sequences.first().gcd,
            sensitivity = sequences.first().sensitivity,
            maxStep = maxStep(trainTensors),
            zeroFraction = zeroFraction(trainTensors),
            attackRate = attackRate,
            coverageAngle = percentile(trainTensors) { it.targetAngle },
            coverageDistance = percentile(trainTensors) { tensor ->
                // Target-less ticks carry distance 0, and 0 passes the >= 0 filter the percentile
                // uses to drop sentinels — they were dragging the reported range down. Reuse the
                // angle sentinel, which is -1 on exactly those ticks.
                FloatArray(tensor.rowCount) { i ->
                    if (tensor.targetAngle[i] < 0f) {
                        -1f
                    } else {
                        tensor.featureRows[i * FEATURES + FeatureSchema.F_DISTANCE]
                    }
                }
            },
            approachSpeed = approachSpeed(trainTensors, trainMarks),
            errorBucketEdges = weighting.edges,
            errorBucketWeights = weighting.weights,
            disengageOpenDegrees = disengagement.openDegrees,
            disengageMinTicks = disengagement.minTicks,
            disengageMaxMeanStep = disengagement.maxMeanStep,
            disengageRescueStep = disengagement.rescueStep,
            disengageWeight = disengagement.weight,
            splitMode = split.mode,
            trainKeys = split.trainKeys,
            validationKeys = split.validationKeys,
            seed = seed,
            createdAt = System.currentTimeMillis()
        )
        metadata.save(folder)

        // Off the weights that were just written rather than the ones still in memory, so this is
        // the same pass `.clone recalibrate` makes over a model that has been on disk for weeks.
        val calibration = CloneCalibration.calibrate(folder, split.validation)
        if (calibration == null) {
            progress.onMessage("Could not reload the model to calibrate its attack head.")
        } else {
            calibration.applyTo(metadata)
            progress.onMessage(calibration.describe())
        }

        return Result(metadata, trainLoss, validationLoss, trainWindows.count, trainWindows.dropped)
    }

    private fun runEpoch(
        trainer: Trainer,
        dataset: ArrayDataset,
        epoch: Int,
        epochs: Int,
        progress: Progress
    ): Float {
        var total = 0.0
        var batches = 0

        for (batch in trainer.iterateDataset(dataset)) {
            perturbPreviousActions(batch.data[0])

            trainer.newGradientCollector().use { collector ->
                val predictions = trainer.forward(batch.data, batch.labels)
                val loss = trainer.loss.evaluate(batch.labels, predictions)
                collector.backward(loss)
                total += loss.getFloat()
            }
            trainer.step()

            batches++
            if (batch.progressTotal > 0) {
                progress.onProgress(epoch, epochs, batch.progress.toFloat() / batch.progressTotal)
            }
            batch.close()
        }

        return if (batches == 0) Float.NaN else (total / batches).toFloat()
    }

    /**
     * Adds fresh Gaussian noise to the previous-action channels of one training batch, in place.
     *
     * The batch is a gathered copy of the dataset rows, so this never touches the dataset itself —
     * every epoch draws new noise on the same windows, which is what makes it an augmentation
     * rather than a memorisable offset. The channels are standardized by this point, so
     * [ACTION_NOISE] means the same fraction of the column's real spread on every profile — the
     * failure of the old in-dataset version, where a column kept at its raw degree scale by
     * `MIN_INFORMATIVE_STD` got noise sized for a standardized one. Validation batches go through
     * [evaluate], which does not call this: the held-out loss measures the model, not its diet.
     */
    private fun perturbPreviousActions(features: NDArray) {
        val shape = features.shape
        val noise = features.manager.randomNormal(
            0f,
            ACTION_NOISE,
            Shape(shape[0], shape[1], (F_PREV_DY - F_PREV_DX + 1).toLong()),
            features.dataType
        )
        val index = NDIndex(":, :, $F_PREV_DX:${F_PREV_DY + 1}")
        features.set(index, features.get(index).add(noise))
    }

    private fun evaluate(trainer: Trainer, dataset: ArrayDataset): Float {
        var total = 0.0
        var batches = 0

        for (batch in trainer.iterateDataset(dataset)) {
            val predictions = trainer.evaluate(batch.data)
            total += trainer.loss.evaluate(batch.labels, predictions).getFloat()
            batches++
            batch.close()
        }

        return if (batches == 0) Float.NaN else (total / batches).toFloat()
    }

    /**
     * Fixed-length windows sliced out of the sequences, already normalized and ready to hand to
     * DJL as `(N, T, C)` tensors.
     */
    private class WindowSet(
        val features: FloatArray,
        val labels: FloatArray,
        val weight: FloatArray,
        val count: Int,
        val dropped: Int
    ) {
        fun toDataset(manager: NDManager): ArrayDataset = ArrayDataset.Builder()
            .setData(
                manager.create(features, Shape(count.toLong(), WINDOW.toLong(), FEATURES.toLong()))
            )
            .optLabels(
                manager.create(labels, Shape(count.toLong(), WINDOW.toLong(), LABELS.toLong())),
                manager.create(weight, Shape(count.toLong(), WINDOW.toLong(), 1))
            )
            .setSampling(BATCH, true)
            .build()
    }

    /**
     * Splits a profile into training and held-out data.
     *
     * Deterministic in [seed], but determinism only reproduces the split over the *exact same*
     * file set — which is why the split's membership is also recorded as sequence fingerprints
     * ([Split.trainKeys]/[Split.validationKeys]) and stored in the model's metadata. Evaluation
     * rebuilds the hold-out from those through [holdoutFor]; re-running the seeded split over a
     * profile that has been recorded into since silently shuffles trained sequences into the
     * "hold-out", and a score on training data always looks excellent.
     *
     * With enough sequences the split is by whole sequence. With only a handful — one long
     * uninterrupted recording is the normal first case — holding a whole sequence out would cost
     * most of the data, so instead a contiguous tail is carved off each. Contiguous matters:
     * windows overlap by design, and a cut anywhere but a boundary would put near-identical rows
     * on both sides.
     */
    fun split(sequences: List<AimSequence>, seed: Long): Split {
        val shuffled = sequences.shuffled(Random(seed))
        if (shuffled.isEmpty()) {
            return Split(emptyList(), emptyList(), ModelMetadata.SPLIT_WHOLE, LongArray(0), LongArray(0))
        }

        if (shuffled.size >= MIN_SEQUENCES_TO_SPLIT_WHOLE) {
            val count = max(MIN_VALIDATION_SEQUENCES, (shuffled.size * VALIDATION_FRACTION).toInt())
                .coerceAtMost(shuffled.size - 1)
            val validation = shuffled.take(count)
            val train = shuffled.drop(count)
            return Split(
                train = train,
                validation = validation,
                mode = ModelMetadata.SPLIT_WHOLE,
                trainKeys = LongArray(train.size) { train[it].identity },
                validationKeys = LongArray(validation.size) { validation[it].identity }
            )
        }

        val train = mutableListOf<AimSequence>()
        val validation = mutableListOf<AimSequence>()
        val trainKeys = mutableListOf<Long>()
        val validationKeys = mutableListOf<Long>()

        for (sequence in shuffled) {
            val ticks = sequence.ticks
            val holdout = (ticks.size * VALIDATION_FRACTION).toInt()

            // Both halves have to be able to hold at least one window, or the cut buys nothing.
            if (holdout < WINDOW || ticks.size - holdout < WINDOW) {
                train.add(sequence)
                trainKeys.add(sequence.identity)
                continue
            }

            val cut = ticks.size - holdout
            train.add(sequence.copy(ticks = ticks.subList(0, cut).toList()))
            validation.add(sequence.copy(ticks = ticks.subList(cut, ticks.size).toList()))
            // The *original* sequence's fingerprint: that is what sits on disk at eval time, and
            // the tail can be re-carved from it deterministically — see [tailOf].
            validationKeys.add(sequence.identity)
        }

        return Split(
            train = train,
            validation = validation,
            mode = ModelMetadata.SPLIT_TAIL,
            trainKeys = trainKeys.toLongArray(),
            validationKeys = validationKeys.toLongArray()
        )
    }

    class Split(
        val train: List<AimSequence>,
        val validation: List<AimSequence>,
        /** [ModelMetadata.SPLIT_WHOLE] or [ModelMetadata.SPLIT_TAIL]. */
        val mode: String,
        val trainKeys: LongArray,
        val validationKeys: LongArray
    )

    /** The deterministic tail [split] holds out of [sequence] in [ModelMetadata.SPLIT_TAIL] mode. */
    private fun tailOf(sequence: AimSequence): AimSequence {
        val holdout = (sequence.ticks.size * VALIDATION_FRACTION).toInt()
        val cut = sequence.ticks.size - holdout
        return sequence.copy(ticks = sequence.ticks.subList(cut, sequence.ticks.size).toList())
    }

    /**
     * What the model described by [metadata] may honestly be scored or calibrated on, out of the
     * profile as it exists *now*.
     *
     * Membership comes from the fingerprints stored at training time, so a profile that has grown
     * since cannot leak trained sequences into the hold-out. Sequences recorded after training are
     * included — the model has never seen them, which makes them the best held-out data there is —
     * and counted separately so the caller can say so. Returns `null` for a model whose metadata
     * predates the stored split, which the caller answers with the legacy seed-split plus a
     * warning.
     */
    fun holdoutFor(sequences: List<AimSequence>, metadata: ModelMetadata): HoldoutSelection? {
        val validationKeys = metadata.validationKeys ?: return null
        val trainKeys = metadata.trainKeys ?: return null
        val tail = metadata.splitMode == ModelMetadata.SPLIT_TAIL

        val validation = validationKeys.toHashSet()
        val train = trainKeys.toHashSet()

        val holdout = mutableListOf<AimSequence>()
        val present = HashSet<Long>(sequences.size)
        var unseen = 0

        for (sequence in sequences) {
            val id = sequence.identity
            present.add(id)
            when {
                id in validation -> holdout.add(if (tail) tailOf(sequence) else sequence)
                id in train -> Unit
                else -> {
                    holdout.add(sequence)
                    unseen++
                }
            }
        }

        return HoldoutSelection(
            sequences = holdout,
            unseen = unseen,
            missing = validation.count { it !in present } + train.count { it !in present }
        )
    }

    class HoldoutSelection(
        val sequences: List<AimSequence>,
        /** Sequences recorded after training — never seen by the model, fair and said so. */
        val unseen: Int,
        /** Training-time sequences whose files are no longer on disk. */
        val missing: Int
    )

    /** One training window: the sequence it is cut from, where it starts, and that sequence's marks. */
    private class Slice(val tensor: SequenceTensor, val disengaged: FloatArray, val start: Int)

    @Suppress("LongParameterList")
    private fun buildWindows(
        tensors: List<SequenceTensor>,
        marks: CloneDisengagement.Marks,
        normalization: FeatureSchema.Normalization,
        weighting: CloneTickWeights,
        stride: Int,
        random: Random
    ): WindowSet {
        val starts = mutableListOf<Slice>()
        for ((index, tensor) in tensors.withIndex()) {
            var start = 0
            while (start + WINDOW <= tensor.rowCount) {
                starts.add(Slice(tensor, marks.perTick[index], start))
                start += stride
            }
        }

        val dropped = max(0, starts.size - MAX_WINDOWS)
        val selected = if (dropped > 0) starts.shuffled(random).take(MAX_WINDOWS) else starts
        val count = selected.size

        val features = FloatArray(count * WINDOW * FEATURES)
        val labels = FloatArray(count * WINDOW * LABELS)
        val weight = FloatArray(count * WINDOW)

        for ((window, slice) in selected.withIndex()) {
            val tensor = slice.tensor
            val start = slice.start

            for (t in 0 until WINDOW) {
                val source = start + t
                val featureOffset = (window * WINDOW + t) * FEATURES
                val labelOffset = (window * WINDOW + t) * LABELS

                tensor.featureRows.copyInto(
                    features,
                    featureOffset,
                    source * FEATURES,
                    (source + 1) * FEATURES
                )
                normalization.applyFeatures(features, featureOffset)

                // No perturbation of the previous-action channel here — the dataset holds clean
                // rows, and the training loop draws fresh noise per batch instead, see
                // [perturbPreviousActions]. Written into the tensor once it would be the same
                // offset every epoch: a memorisable bias, not an augmentation.

                labels[labelOffset + L_DX] =
                    normalization.normalizeAction(tensor.actionRows[source * 2], 0)
                labels[labelOffset + L_DX + 1] =
                    normalization.normalizeAction(tensor.actionRows[source * 2 + 1], 1)
                labels[labelOffset + L_IS_ZERO_X] = tensor.zeroRows[source * 2]
                labels[labelOffset + L_IS_ZERO_X + 1] = tensor.zeroRows[source * 2 + 1]
                labels[labelOffset + L_ATTACKED] = tensor.attackRows[source]

                // The first ticks of a window exist only to give the GRU a state to start from;
                // scoring them would teach the model to guess from nothing. Every other tick counts
                // for as much as its angle off the target is worth learning — the loss divides by the
                // sum of this channel, so a weight written here makes the objective a weighted mean.
                //
                // Read off the tensor, in degrees: the copy in `features` has been standardized by
                // now, and a bucket edge in standard deviations is not an angle.
                //
                // The angle says what a tick is worth in principle; the second factor says whether
                // the player was still fighting when it happened. Only the two together can tell a
                // 150° flick from a 150° back turned, and they are as good as the same tick to
                // anything that looks at one tick at a time.
                weight[window * WINDOW + t] = if (t < WARMUP) {
                    0f
                } else {
                    weighting.weightFor(abs(tensor.featureRows[source * FEATURES + F_DELTA_YAW])) *
                        slice.disengaged[source]
                }
            }
        }

        CloneTickWeights.normalizeMean(weight, scored = count * (WINDOW - WARMUP))

        return WindowSet(features, labels, weight, count, dropped)
    }

    /**
     * The 99th percentile of some per-tick quantity, ignoring the sentinel `-1` that marks ticks
     * with no target. A percentile rather than the maximum, so one freak moment does not claim the
     * profile covers ground it saw exactly once.
     */
    private fun percentile(
        tensors: List<SequenceTensor>,
        select: (SequenceTensor) -> FloatArray
    ): Float {
        val values = tensors.flatMap { tensor -> select(tensor).filter { it >= 0f } }
        if (values.isEmpty()) {
            return 0f
        }

        val sorted = values.sorted()
        return sorted[((sorted.size - 1) * COVERAGE_PERCENTILE).toInt()]
    }

    private const val COVERAGE_PERCENTILE = 0.99

    private fun maxStep(tensors: List<SequenceTensor>): FloatArray {
        val result = FloatArray(2)
        for (tensor in tensors) {
            for (i in 0 until tensor.rowCount) {
                result[0] = max(result[0], abs(tensor.actionRows[i * 2]))
                result[1] = max(result[1], abs(tensor.actionRows[i * 2 + 1]))
            }
        }
        return result
    }

    /** Share of ticks that carried a swing. */
    private fun attackRate(tensors: List<SequenceTensor>): Float {
        var attacks = 0L
        var total = 0L

        for (tensor in tensors) {
            for (i in 0 until tensor.rowCount) {
                attacks += tensor.attackRows[i].toLong()
            }
            total += tensor.rowCount
        }

        return if (total == 0L) 0f else attacks.toFloat() / total
    }

    private fun zeroFraction(tensors: List<SequenceTensor>): FloatArray {
        val counts = LongArray(2)
        var total = 0L

        for (tensor in tensors) {
            for (i in 0 until tensor.rowCount) {
                counts[0] += tensor.zeroRows[i * 2].toLong()
                counts[1] += tensor.zeroRows[i * 2 + 1].toLong()
            }
            total += tensor.rowCount
        }

        if (total == 0L) {
            return FloatArray(2)
        }
        return floatArrayOf(counts[0].toFloat() / total, counts[1].toFloat() / total)
    }

    /**
     * Median degrees of angle closed per tick, bucketed by how far the target was. Used to answer
     * "how many ticks until this rotation lands", which callers ask before committing to an attack.
     *
     * Disengaged stretches are excluded through [marks]: a player idling with their back turned
     * closes a fraction of a degree per tick, and folding those ticks in dragged the high-angle
     * medians far below what the same player's committed turns actually cover — so the estimate
     * said "this flick takes thirty ticks" about a hand that does it in five.
     */
    private fun approachSpeed(
        tensors: List<SequenceTensor>,
        marks: CloneDisengagement.Marks
    ): FloatArray {
        val buckets = List(ModelMetadata.APPROACH_BUCKETS) { mutableListOf<Float>() }

        for ((index, tensor) in tensors.withIndex()) {
            val engaged = marks.perTick[index]
            for (i in 0 until tensor.rowCount - 1) {
                if (engaged[i] < 1f || engaged[i + 1] < 1f) {
                    continue
                }

                val angle = tensor.targetAngle[i]
                val next = tensor.targetAngle[i + 1]
                if (angle < 0f || next < 0f) {
                    continue
                }

                val progress = angle - next
                if (progress <= 0f) {
                    continue
                }

                val bucket = (angle / ModelMetadata.APPROACH_BUCKET).toInt()
                    .coerceIn(0, ModelMetadata.APPROACH_BUCKETS - 1)
                buckets[bucket].add(progress)
            }
        }

        return FloatArray(ModelMetadata.APPROACH_BUCKETS) { index ->
            val samples = buckets[index]
            if (samples.isEmpty()) {
                0f
            } else {
                samples.sort()
                samples[samples.size / 2]
            }
        }
    }

    const val DEFAULT_SEED = 0x1BADB002L
}
