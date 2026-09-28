/*
 * This file is part of LiquidBounce (https://github.com/CCBlueX/LiquidBounce)
 *
 * Copyright (c) 2015 - 2026 CCBlueX
 *
 * LiquidBounce is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 */
package net.ccbluex.liquidbounce.deeplearn.clone

import ai.djl.Model
import ai.djl.engine.Engine
import ai.djl.ndarray.NDArray
import ai.djl.ndarray.NDList
import ai.djl.ndarray.types.Shape
import ai.djl.nn.Activation
import ai.djl.training.DefaultTrainingConfig
import ai.djl.training.optimizer.Adam
import ai.djl.training.tracker.Tracker
import net.ccbluex.liquidbounce.deeplearn.clone.FeatureSchema.FEATURES
import net.ccbluex.liquidbounce.deeplearn.clone.FeatureSchema.HEADS
import net.ccbluex.liquidbounce.deeplearn.clone.FeatureSchema.LABELS
import net.ccbluex.liquidbounce.deeplearn.clone.FeatureSchema.L_ATTACKED
import net.ccbluex.liquidbounce.deeplearn.clone.FeatureSchema.L_DX
import net.ccbluex.liquidbounce.deeplearn.clone.FeatureSchema.L_MOVE_STATE
import net.ccbluex.liquidbounce.deeplearn.clone.FeatureSchema.L_PREV_DX
import net.ccbluex.liquidbounce.deeplearn.clone.FeatureSchema.L_PREV_DY
import net.ccbluex.liquidbounce.deeplearn.clone.data.AimSequence
import net.ccbluex.liquidbounce.deeplearn.clone.eval.CloneEval
import net.ccbluex.liquidbounce.deeplearn.clone.eval.HitboxHits
import net.ccbluex.liquidbounce.utils.aiming.data.Rotation
import java.io.File
import kotlin.math.roundToInt
import kotlin.math.sqrt
import kotlin.random.Random
import kotlin.random.asJavaRandom

/**
 * Fine-tunes an imitation clone to HIT, while a KL penalty keeps it the player's hand.
 *
 * Imitation alone has no notion of a hit: every recorded step, landing or not, is simply "what the
 * player did", and the clone falls short of the player because its own small errors compound into
 * states the recording never shows. This adds the missing signal the way RLHF does for language
 * models - a reward, and a penalty on drifting from the reference policy:
 *
 * - The environment is the evaluation rollout ([CloneEval.fillFeatures]): the target moves as
 *   recorded, the clone aims on its own, and a tick's reward is whether the NEXT row's box is on
 *   the crosshair ([HitboxHits.entersBox], the recorder's own test). The recorded opponent does not
 *   react to the clone - a limit shared with every offline score in this package.
 * - Per tick the reward is `hit - klWeight * (log pi(a) - log pi_ref(a))`, the sampled KL estimate
 *   against the imitation model the run started from; returns are discounted with [Options.discount]
 *   and standardized into advantages, and the policy gradient is `advantage * NLL(own step)`.
 * - The click head gets no reward at all (a hit is an aim property) and is held where imitation
 *   left it by the exact Bernoulli KL to the reference's click probability on the same states.
 *
 * Rollouts sample at Temperature 1 - the policy-gradient estimate is only unbiased for the
 * distribution it samples from - so what this optimizes is the clone as deployed at Temperature 1.
 *
 * Headless like [CloneTrainer.trainOn]: needs DJL only, never the client.
 */
object CloneReinforce {

    /** 150 iterations of 64 x 128 ticks: about five minutes on a desktop CPU, measured. */
    const val DEFAULT_ITERATIONS = 150

    /**
     * β. Measured 2026-09-29 on the `default` profile (h48 reference, 35 held-out fights, Temperature
     * 1): 0.1 without the frozen move/still choice ended at 75 % hits but 10.7 % still ticks and
     * tree AUC 0.96; with the choice frozen, 0.3 gave 67.4 % hits at 19.0 % still (the player 19.2)
     * and 1.0 gave 59.7 % at momentum 0.645 (the player 0.649), both with adversary AUCs within
     * noise of the reference's. The user picks where on that line to sit; this is the middle.
     */
    const val DEFAULT_KL_WEIGHT = 0.3f

    class Options(
        val iterations: Int = DEFAULT_ITERATIONS,
        val lanes: Int = 64,
        /** Ticks per rollout window; one reward per tick. */
        val window: Int = 128,
        val learningRate: Float = 1e-4f,
        /** Reward lost per nat the policy moved away from the reference on a tick. */
        val klWeight: Float = DEFAULT_KL_WEIGHT,
        /** Weight of the exact click KL that keeps the swings where imitation put them. */
        val attackKlWeight: Float = 1f,
        /** Return discount; 0.9 is a horizon of about ten ticks, half a second. */
        val discount: Float = 0.9f,
        /**
         * Leave the move/still choice to imitation: it gets no reward, only the exact categorical
         * KL to the reference. Measured on the first run (hit reward on everything): the clone's
         * still ticks fell from ~19.5 % to 13.6 % within 50 iterations - standing still never earns
         * a hit - and the share of still ticks is one of the features the adversaries separate
         * clones on first.
         */
        val freezeStateChoice: Boolean = true,
        /** Weight of that categorical KL. */
        val stateKlWeight: Float = 1f,
        val seed: Long = CloneTrainer.DEFAULT_SEED
    )

    class Iteration(
        val index: Int,
        /** Share of rollout ticks whose next row was on the box. */
        val hitRate: Float,
        /** Mean sampled `log pi - log pi_ref` of the rewarded part, nats per tick. */
        val kl: Float,
        val attackKl: Float,
        val loss: Float,
        /** Mean exact KL of the move/still choice; 0 when it is not frozen. */
        val stateKl: Float = 0f
    )

    /**
     * Fine-tunes the model in [reference] on [sequences] and writes the result into [folder].
     *
     * [onIteration] sees every iteration together with a live view of the policy, so a caller can
     * score it mid-run; the view samples from the current weights and must not be kept.
     */
    @Suppress("LongMethod")
    fun train(
        reference: File,
        sequences: List<AimSequence>,
        folder: File,
        options: Options = Options(),
        onIteration: (Iteration, CloneModel) -> Unit = { _, _ -> }
    ): ModelMetadata {
        val metadata = checkNotNull(ModelMetadata.load(reference)) { "No compatible model in $reference" }
        val normalization = metadata.normalization()
        val objective = CloneLoss(stepMemory = metadata.stepMemory)
        val lanes = options.lanes
        val window = options.window

        val eligible = sequences.filter { it.ticks.size > window }
        require(eligible.isNotEmpty()) { "No sequence is longer than a $window-tick window" }

        Engine.getInstance().setRandomSeed(options.seed.toInt())
        val random = Random(options.seed)
        val sampling = random.asJavaRandom()

        val referenceModel = checkNotNull(CloneModel.load(reference))
        val net = CloneNet(metadata.hidden, metadata.layers)
        val policy = Model.newInstance("reinforce")
        policy.block = net

        try {
            policy.load(reference.toPath(), CloneModel.PARAMETER_PREFIX)
            val config = DefaultTrainingConfig(objective).optOptimizer(
                Adam.builder().optLearningRateTracker(Tracker.fixed(options.learningRate)).build()
            )

            policy.newTrainer(config).use { trainer ->
                // Parameters loaded above are already initialized, so this only sets up the trainer.
                trainer.initialize(Shape(lanes.toLong(), window.toLong(), FEATURES.toLong()))
                val view = CloneModel.wrapping("reinforce", metadata, policy, net)

                val rows = FloatArray(lanes * window * FEATURES)
                val labels = FloatArray(lanes * window * LABELS)
                val rewards = FloatArray(lanes * window)

                for (iteration in 1..options.iterations) {
                    labels.fill(0f)
                    for (lane in 0 until lanes) {
                        val sequence = eligible[random.nextInt(eligible.size)]
                        val start = random.nextInt(sequence.ticks.size - window)
                        rollout(view, sequence, start, lane, window, normalization, sampling, rows, labels, rewards)
                    }

                    val referenceHeads = referenceModel.forwardHeads(rows, lanes, window)
                    val report = trainer.manager.newSubManager().use { scratch ->
                        val batch = Shape(lanes.toLong(), window.toLong())
                        val input = scratch.create(rows, Shape(lanes.toLong(), window.toLong(), FEATURES.toLong()))
                        val target = scratch.create(labels, Shape(lanes.toLong(), window.toLong(), LABELS.toLong()))
                        val refHeads = scratch.create(
                            referenceHeads,
                            Shape(lanes.toLong(), window.toLong(), HEADS.toLong())
                        )
                        val refNll = rewardedNll(objective, refHeads, target, options).toFloatArray()
                        val refAttack = objective.attackLogit(refHeads, target)
                        val refStates = objective.stateLogProbabilities(refHeads)

                        var result: Iteration? = null
                        trainer.newGradientCollector().use { collector ->
                            val heads = trainer.forward(NDList(input))[0]
                            val nll = rewardedNll(objective, heads, target, options)
                            val ownNll = nll.toFloatArray()

                            // log pi(a) - log pi_ref(a), per tick: the sampled KL estimate.
                            val kl = FloatArray(ownNll.size) { refNll[it] - ownNll[it] }
                            val advantage = advantages(rewards, kl, lanes, window, options)
                            val policyGradient = scratch.create(advantage, batch).mul(nll).mean()

                            val attackKl = bernoulliKl(refAttack, objective.attackLogit(heads, target)).mean()
                            var loss = policyGradient.add(attackKl.mul(options.attackKlWeight))
                            var stateKlValue = 0f
                            if (options.freezeStateChoice) {
                                // Exact KL(pi_ref || pi) of the four-way choice on the states visited.
                                val stateKl = refStates.exp()
                                    .mul(refStates.sub(objective.stateLogProbabilities(heads)))
                                    .sum(intArrayOf(-1))
                                    .mean()
                                stateKlValue = stateKl.getFloat()
                                loss = loss.add(stateKl.mul(options.stateKlWeight))
                            }
                            val lossValue = loss.getFloat()
                            if (lossValue.isFinite()) {
                                collector.backward(loss)
                            }
                            result = Iteration(
                                iteration,
                                rewards.average().toFloat(),
                                kl.average().toFloat(),
                                attackKl.getFloat(),
                                lossValue,
                                stateKlValue
                            )
                        }
                        checkNotNull(result)
                    }
                    if (!report.loss.isFinite()) {
                        // Nothing was back-propagated; the weights are the last finite ones.
                        onIteration(report, view)
                        break
                    }
                    trainer.step()
                    onIteration(report, view)
                }

                folder.mkdirs()
                policy.setProperty("Epoch", "0")
                policy.save(folder.toPath(), CloneModel.PARAMETER_PREFIX)
                val result = metadata.copy(createdAt = System.currentTimeMillis())
                result.save(folder)
                return result
            }
        } finally {
            referenceModel.close()
            policy.close()
        }
    }

    /**
     * Rolls the current policy over [window] rows of [sequence] from [start], writing the standardized
     * rows it saw, its own steps as labels, and one reward per tick into [lane] of the batch.
     */
    @Suppress("LongParameterList")
    private fun rollout(
        policy: CloneModel,
        sequence: AimSequence,
        start: Int,
        lane: Int,
        window: Int,
        normalization: FeatureSchema.Normalization,
        sampling: java.util.Random,
        rows: FloatArray,
        labels: FloatArray,
        rewards: FloatArray
    ) {
        val ticks = sequence.ticks
        val gcd = sequence.gcd
        val anchors = CloneEval.anchors(sequence, CloneEval.CENTRE_AIM_POINT)
        val state = CloneEval.RolloutState(ticks[start].ownYaw, ticks[start].ownPitch)
        val raw = FloatArray(FEATURES)

        policy.newSession().use { session ->
            for (t in 0 until window) {
                val index = start + t
                val cell = lane * window + t
                CloneEval.fillFeatures(raw, ticks, index, state, Rotation(state.yaw, state.pitch), gcd.toFloat(), anchors)

                raw.copyInto(rows, cell * FEATURES)
                normalization.applyFeatures(rows, cell * FEATURES)

                val step = session.step(raw, gcd, 1f, sampling)
                val dx = ((step.deltaYaw / gcd).roundToInt() * gcd).toFloat()
                val dy = ((step.deltaPitch / gcd).roundToInt() * gcd).toFloat()

                // Labelled exactly as CloneBptt labels the player's own steps, so the NLL the
                // gradient pushes on is the one imitation training fitted.
                val offset = cell * LABELS
                labels[offset + L_DX] = if (dx == 0f) 0f else normalization.normalizeAction(dx, 0)
                labels[offset + L_DX + 1] = if (dy == 0f) 0f else normalization.normalizeAction(dy, 1)
                val movementState = when {
                    dx == 0f && dy == 0f -> 0
                    dy == 0f -> 1
                    dx == 0f -> 2
                    else -> 3
                }
                labels[offset + L_MOVE_STATE + movementState] = 1f
                labels[offset + L_ATTACKED] = if (step.attack) 1f else 0f
                labels[offset + L_PREV_DX] =
                    if (state.previousDx == 0f) 0f else normalization.normalizeAction(state.previousDx, 0)
                labels[offset + L_PREV_DY] =
                    if (state.previousDy == 0f) 0f else normalization.normalizeAction(state.previousDy, 1)

                state.advance(dx, dy, step.attack)
                rewards[cell] = if (HitboxHits.entersBox(ticks[index + 1], Rotation(state.yaw, state.pitch))) 1f else 0f
            }
        }
    }

    class ClickCalibration(
        val bias: Float,
        /** Share of ticks the clone swung on with the bias it had before. */
        val rateBefore: Float,
        val rateAfter: Float,
        /** Share of the same ticks the player swung on. */
        val target: Float
    ) {
        fun describe() = "Closed-loop click calibration: bias %.2f, swinging on %.2f%% of ticks -> %.2f%%, the player %.2f%%"
            .format(bias, rateBefore * 100f, rateAfter * 100f, target * 100f)
    }

    /**
     * Sets the click bias of the model in [folder] so that, aiming on its OWN over [sequences], it
     * swings on as many ticks as the player did on those ticks, and writes it into the metadata.
     *
     * [CloneCalibration] fits the same bias teacher-forced - on the player's crosshair - which is right
     * for a clone that aims like the player. A clone that hits more than the player (a reinforced one,
     * or any with a hit-aware sampler) sits on the box more often, and the click head, conditioned on
     * being on target, then swings more: measured 1.75-2.0 swings a second against the player's 1.19,
     * which the tree adversary ranked among its most telling features. Matching the rate in the closed
     * loop is what puts the swing count back on the player's.
     *
     * Bisection on the bias with the same random stream every probe, so the rate is close to
     * monotonic in it.
     */
    fun calibrateClicks(folder: File, sequences: List<AimSequence>, seed: Long = CloneTrainer.DEFAULT_SEED): ClickCalibration? {
        val model = CloneModel.load(folder) ?: return null
        model.use {
            val ticks = sequences.sumOf { it.ticks.size }
            val target = sequences.sumOf { sequence -> sequence.ticks.count { it.attacked } }.toFloat() / ticks
            if (ticks == 0 || target <= 0f) {
                return null
            }

            fun rate(bias: Float): Float {
                model.attackBiasOverride = bias
                return swingRate(model, sequences, seed)
            }

            val start = model.metadata.attackBias ?: 0f
            val before = rate(start)
            var low = start - BIAS_BRACKET
            var high = start + BIAS_BRACKET
            repeat(BIAS_ITERATIONS) {
                val middle = (low + high) / 2f
                if (rate(middle) > target) high = middle else low = middle
            }
            val bias = (low + high) / 2f
            val after = rate(bias)
            model.attackBiasOverride = null

            ModelMetadata.patch(folder) { root ->
                root.addProperty("attackBias", bias)
                root.addProperty("attackBiasRate", before)
                root.addProperty("attackBiasTarget", target)
            }
            return ClickCalibration(bias, before, after, target)
        }
    }

    /** Share of ticks the clone swings on, rolled out from each sequence's start at Temperature 1. */
    private fun swingRate(model: CloneModel, sequences: List<AimSequence>, seed: Long): Float {
        val random = Random(seed).asJavaRandom()
        val raw = FloatArray(FEATURES)
        var swings = 0
        var counted = 0
        for (sequence in sequences) {
            val ticks = sequence.ticks
            val gcd = sequence.gcd
            val anchors = CloneEval.anchors(sequence, CloneEval.CENTRE_AIM_POINT)
            val state = CloneEval.RolloutState(ticks[0].ownYaw, ticks[0].ownPitch)
            model.newSession().use { session ->
                for (index in ticks.indices) {
                    CloneEval.fillFeatures(raw, ticks, index, state, Rotation(state.yaw, state.pitch), gcd.toFloat(), anchors)
                    val step = session.step(raw, gcd, 1f, random)
                    if (step.attack) {
                        swings++
                    }
                    counted++
                    state.advance(
                        ((step.deltaYaw / gcd).roundToInt() * gcd).toFloat(),
                        ((step.deltaPitch / gcd).roundToInt() * gcd).toFloat(),
                        step.attack
                    )
                }
            }
        }
        return if (counted == 0) 0f else swings.toFloat() / counted
    }

    /** How far either side of the current bias the closed-loop search looks, in logits. */
    private const val BIAS_BRACKET = 4f

    /** Halvings of the bracket: 8 / 2^11 is well under a hundredth of a logit. */
    private const val BIAS_ITERATIONS = 11

    /** The part of the step's NLL the reward acts on: the step size alone, or also the move/still choice. */
    private fun rewardedNll(objective: CloneLoss, heads: NDArray, target: NDArray, options: Options): NDArray =
        if (options.freezeStateChoice) objective.stepNll(heads, target) else objective.movementNll(heads, target)

    /** Discounted, KL-shaped returns per lane, standardized over the whole batch. */
    private fun advantages(
        rewards: FloatArray,
        kl: FloatArray,
        lanes: Int,
        window: Int,
        options: Options
    ): FloatArray {
        val returns = FloatArray(rewards.size)
        for (lane in 0 until lanes) {
            var running = 0f
            for (t in window - 1 downTo 0) {
                val cell = lane * window + t
                running = rewards[cell] - options.klWeight * kl[cell] + options.discount * running
                returns[cell] = running
            }
        }
        val mean = returns.average().toFloat()
        val std = sqrt(returns.sumOf { ((it - mean) * (it - mean)).toDouble() } / returns.size).toFloat()
        val scale = if (std > 1e-6f) 1f / std else 1f
        return FloatArray(returns.size) { (returns[it] - mean) * scale }
    }

    /** `KL(Bernoulli(sigmoid(reference)) || Bernoulli(sigmoid(policy)))` per element, from logits. */
    private fun bernoulliKl(reference: NDArray, policy: NDArray): NDArray {
        val p = Activation.sigmoid(reference)
        val logP = Activation.softPlus(reference.neg()).neg()
        val log1mP = Activation.softPlus(reference).neg()
        val logQ = Activation.softPlus(policy.neg()).neg()
        val log1mQ = Activation.softPlus(policy).neg()
        return p.mul(logP.sub(logQ)).add(p.neg().add(1f).mul(log1mP.sub(log1mQ)))
    }
}
