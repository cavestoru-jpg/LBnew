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
package net.ccbluex.liquidbounce.features.command.commands.deeplearn

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import net.ccbluex.liquidbounce.deeplearn.DeepLearningEngine
import net.ccbluex.liquidbounce.deeplearn.DeepLearningEngine.datasetsFolder
import net.ccbluex.liquidbounce.deeplearn.DeepLearningEngine.modelsFolder
import net.ccbluex.liquidbounce.deeplearn.clone.CloneModel
import net.ccbluex.liquidbounce.deeplearn.clone.CloneModels
import net.ccbluex.liquidbounce.deeplearn.clone.CloneTrainer
import net.ccbluex.liquidbounce.deeplearn.clone.ModelMetadata
import net.ccbluex.liquidbounce.deeplearn.clone.data.AimSequence
import net.ccbluex.liquidbounce.deeplearn.clone.eval.CloneEval
import net.ccbluex.liquidbounce.deeplearn.clone.eval.HitboxHits
import net.ccbluex.liquidbounce.deeplearn.clone.eval.ShardSimulation
import net.ccbluex.liquidbounce.deeplearn.clone.eval.SmoothAimSource
import net.ccbluex.liquidbounce.features.command.Command
import net.ccbluex.liquidbounce.features.command.CommandException
import net.ccbluex.liquidbounce.features.command.CommandExecutor.suspendHandler
import net.ccbluex.liquidbounce.features.command.builder.CommandBuilder
import net.ccbluex.liquidbounce.features.command.builder.ParameterBuilder
import net.ccbluex.liquidbounce.features.module.modules.combat.killaura.KillAuraRotationsValueGroup
import net.ccbluex.liquidbounce.utils.client.chat
import net.ccbluex.liquidbounce.utils.client.clickablePath
import net.ccbluex.liquidbounce.utils.client.markAsError
import net.ccbluex.liquidbounce.utils.client.mc
import net.ccbluex.liquidbounce.utils.client.regular
import net.ccbluex.liquidbounce.utils.client.variable
import net.ccbluex.liquidbounce.utils.text.asPlainText
import net.ccbluex.liquidbounce.utils.text.asText
import net.ccbluex.liquidbounce.utils.text.textOf
import net.minecraft.ChatFormatting
import net.minecraft.util.Util
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlin.time.DurationUnit
import kotlin.time.measureTime

/**
 * `.clone ...` — train, inspect and stress-test aim clones.
 *
 * The workflow is: record yourself with the CloneRecorder module, `train` a model from that
 * profile, then `eval` it. The evaluation is not a formality — it trains a classifier to separate
 * the clone's output from the recording, which is the same thing a machine-learning anticheat
 * does, so its verdict is the only real answer to "does this pass".
 */
object CommandClone : Command.Factory {

    private val TIMESTAMP: DateTimeFormatter = DateTimeFormatter
        .ofPattern("yyyy-MM-dd HH:mm")
        .withZone(ZoneId.systemDefault())

    private val NAME_PATTERN = Regex("[^a-zA-Z0-9-]")

    private const val TICKS_PER_MINUTE = 20 * 60

    /** Range inside which a swing could still have reached the box the crosshair was on. */
    private const val HITBOX_REACH = 4

    override fun createCommand(): Command = CommandBuilder
        .begin("clone")
        .alias("models")
        .hub()
        .subcommand(trainCommand())
        .subcommand(improveCommand())
        .subcommand(evalCommand())
        .subcommand(evalModeCommand())
        .subcommand(infoCommand())
        .subcommand(listCommand())
        .subcommand(deleteCommand())
        .subcommand(reloadCommand())
        .subcommand(browseCommand())
        .build()

    private fun trainCommand(): Command = CommandBuilder
        .begin("train")
        .parameter(modelParameter(existing = false))
        .parameter(profileParameter())
        .parameter(
            ParameterBuilder
                .begin<Int>("epochs")
                .verifiedBy(ParameterBuilder.POSITIVE_INTEGER_VALIDATOR)
                .optional(CloneTrainer.DEFAULT_EPOCHS)
                .build()
        )
        .parameter(
            ParameterBuilder
                .begin<Int>("hidden")
                .verifiedBy(ParameterBuilder.POSITIVE_INTEGER_VALIDATOR)
                .optional(CloneTrainer.DEFAULT_HIDDEN)
                .build()
        )
        .suspendHandler {
            val name = args[0] as String
            val profile = args[1] as String
            val epochs = (args.getOrNull(2) as? Int) ?: CloneTrainer.DEFAULT_EPOCHS
            val hidden = (args.getOrNull(3) as? Int) ?: CloneTrainer.DEFAULT_HIDDEN

            if (NAME_PATTERN.containsMatchIn(name)) {
                throw CommandException("Model name must be alphanumeric with dashes only.".asText())
            }
            if (CloneModels.folderOf(name).exists()) {
                throw CommandException("Model '$name' already exists — use improve instead.".asText())
            }

            runTraining(name, profile, epochs, hidden, continueTraining = false)
        }
        .build()

    private fun improveCommand(): Command = CommandBuilder
        .begin("improve")
        .parameter(modelParameter(existing = true))
        .parameter(
            ParameterBuilder
                .begin<Int>("epochs")
                .verifiedBy(ParameterBuilder.POSITIVE_INTEGER_VALIDATOR)
                .optional(CloneTrainer.DEFAULT_EPOCHS)
                .build()
        )
        .suspendHandler {
            val name = args[0] as String
            val epochs = (args.getOrNull(1) as? Int) ?: CloneTrainer.DEFAULT_EPOCHS

            val metadata = ModelMetadata.load(CloneModels.folderOf(name))
                ?: throw CommandException("Model '$name' not found.".asText())

            // The existing model's width, not the default. DJL loads parameters by name without
            // checking their shape, so a mismatch does not throw — it quietly trains the old,
            // narrower network while reporting the default size everywhere.
            runTraining(name, metadata.profile, epochs, metadata.hidden, continueTraining = true)
        }
        .build()

    private fun evalCommand(): Command = CommandBuilder
        .begin("eval")
        .parameter(modelParameter(existing = true))
        .suspendHandler {
            val name = args[0] as String
            val folder = CloneModels.folderOf(name)
            val metadata = ModelMetadata.load(folder)
                ?: throw CommandException("Model '$name' not found.".asText())

            requireEngine()
            chat(regular("Evaluating "), variable(name), regular(" against profile "),
                variable(metadata.profile), regular("..."))

            withContext(Dispatchers.Default) {
                runCatching { evaluate(name, folder, metadata) }
                    .onFailure { error ->
                        chat(markAsError("Evaluation failed: ${error.localizedMessage}"))
                    }
            }
        }
        .build()

    /**
     * The same measurement applied to a hand-written smoother, so "is the clone better than what
     * we already had" has an answer instead of an opinion.
     */
    private fun evalModeCommand(): Command = CommandBuilder
        .begin("evalmode")
        .parameter(smootherParameter())
        .parameter(profileParameter())
        .suspendHandler {
            val name = args[0] as String
            val profile = args[1] as String

            val smooth = smootherNamed(name)
                ?: throw CommandException(
                    "No aim smoother named '$name'. Known: ${smootherNames().joinToString(", ")}."
                        .asText()
                )

            if (smooth.derivesTargetFromEntity) {
                throw CommandException(
                    ("'${smooth.name}' takes its aim point from the live target rather than from the " +
                        "angle it is given, so it cannot be replayed over a recording. Score the " +
                        "model it drives with .clone eval instead.").asText()
                )
            }

            // Every smoother reads live client state as it runs — sensitivity, positions, the
            // player's own rotation — so the evaluation only means anything in a world, and
            // resolving this up front turns a stray null dereference deep in the rollout into an
            // answer the user can act on.
            val anchor = mc.player
                ?: throw CommandException("Join a world first — a smoother needs a live client.".asText())

            requireEngine()
            chat(regular("Evaluating smoother "), variable(smooth.name), regular(" against profile "),
                variable(profile), regular("..."))

            withContext(Dispatchers.Default) {
                runCatching { evaluateSmoother(SmoothAimSource(smooth, anchor), profile) }
                    .onFailure { error ->
                        chat(markAsError("Evaluation failed: ${error.localizedMessage}"))
                    }
            }
        }
        .build()

    private fun infoCommand(): Command = CommandBuilder
        .begin("info")
        .parameter(modelParameter(existing = true))
        .handler {
            val name = args[0] as String
            val metadata = ModelMetadata.load(CloneModels.folderOf(name))
                ?: throw CommandException("Model '$name' not found.".asText())

            chat(regular("Model "), variable(name), regular(":"))
            line("Profile", metadata.profile)
            line("Trained", TIMESTAMP.format(Instant.ofEpochMilli(metadata.createdAt)))
            line("Architecture", "GRU ${metadata.hidden}x${metadata.layers}, window ${metadata.window}")
            line("Data", "${metadata.sampleCount} ticks in ${metadata.sequenceCount} sequences")
            line(
                "Loss",
                "train ${formatLoss(metadata.trainLoss)}, validation ${formatLoss(metadata.validationLoss)}"
            )
            line(
                "Kept epoch",
                if (metadata.bestEpoch > 0) {
                    "${metadata.bestEpoch} of ${metadata.epochs}"
                } else {
                    "last (${metadata.epochs}) — no validation data to choose by"
                }
            )
            line(
                "Still ticks",
                "yaw %.1f%%, pitch %.1f%%".format(
                    metadata.zeroFraction[0] * 100f,
                    metadata.zeroFraction[1] * 100f
                )
            )
            line(
                "Swing rate",
                "%.1f%% of ticks (%.1f cps)".format(
                    metadata.attackRate * 100f,
                    metadata.attackRate * 20f
                )
            )
            line("Max step", "yaw %.2f°, pitch %.2f°".format(metadata.maxStep[0], metadata.maxStep[1]))
            line(
                "Covers",
                "angles up to %.0f°, ranges up to %.1f blocks".format(
                    metadata.coverageAngle,
                    metadata.coverageDistance
                )
            )
            line("Sensitivity", "%.3f (gcd %.4f°)".format(metadata.sensitivity, metadata.trainGcd))
            line("Discriminator", metadata.evalAuc?.let { "AUC %.3f".format(it) } ?: "not evaluated")
        }
        .build()

    private fun listCommand(): Command = CommandBuilder
        .begin("list")
        .handler {
            val folders = modelsFolder.listFiles { file -> CloneModel.isModelFolder(file) }
                ?.sortedBy { it.name }
                .orEmpty()

            if (folders.isEmpty()) {
                chat(regular("No models yet. Record a profile, then run "), variable(".clone train"), regular("."))
            } else {
                chat(regular("Models:"))
                for (folder in folders) {
                    val metadata = ModelMetadata.load(folder)
                    val loaded = if (CloneModels[folder.name] != null) "loaded" else "on disk"
                    line(
                        folder.name,
                        "profile ${metadata?.profile ?: "?"}, ${metadata?.sampleCount ?: 0} ticks, $loaded"
                    )
                }
            }

            val profiles = AimSequence.profiles()
            if (profiles.isEmpty()) {
                chat(regular("No recorded profiles. Enable the "), variable("CloneRecorder"), regular(" module."))
                return@handler
            }

            chat(regular("Profiles:"))
            for (name in profiles) {
                val parsed = AimSequence.parseDetailed(name)
                val files = AimSequence.folderOf(name)
                    .listFiles { file -> file.isFile && file.extension == "json" }
                    ?.size ?: 0

                // Dropped recordings are called out by name: a shared dataset made with a
                // different build is silently unusable otherwise, and "it just did not train on
                // it" is a hard thing to notice.
                val dropped = buildList {
                    if (parsed.wrongVersion > 0) {
                        add("${parsed.wrongVersion} from a different build")
                    }
                    if (parsed.tooShort > 0) {
                        add("${parsed.tooShort} too short")
                    }
                }

                val ticks = parsed.sequences.sumOf { it.ticks.size }
                val withTarget = parsed.sequences.sumOf { s -> s.ticks.count { it.hasTarget } }

                line(
                    name,
                    "%d files, %d sequences, %d ticks, %.0f%% with a target%s".format(
                        files,
                        parsed.sequences.size,
                        ticks,
                        if (ticks == 0) 0f else withTarget.toFloat() / ticks * 100f,
                        if (dropped.isEmpty()) "" else " — dropped: ${dropped.joinToString(", ")}"
                    )
                )
            }
        }
        .build()

    private fun deleteCommand(): Command = CommandBuilder
        .begin("delete")
        .parameter(modelParameter(existing = true))
        .handler {
            val name = args[0] as String
            val folder = CloneModels.folderOf(name)
            if (!folder.isDirectory) {
                throw CommandException("Model '$name' not found.".asText())
            }

            CloneModels.unload()
            folder.deleteRecursively()
            CloneModels.load()

            chat(regular("Deleted model "), variable(name), regular("."))
        }
        .build()

    private fun reloadCommand(): Command = CommandBuilder
        .begin("reload")
        .handler {
            CloneModels.reload()
            chat(regular("Reloaded "), variable("${CloneModels.names.size}"), regular(" model(s)."))
        }
        .build()

    private fun browseCommand(): Command = CommandBuilder
        .begin("browse")
        .handler {
            Util.getPlatform().openFile(modelsFolder)
            chat(regular("Models: "), clickablePath(modelsFolder))
            chat(regular("Datasets: "), clickablePath(datasetsFolder))
        }
        .build()

    private suspend fun runTraining(
        name: String,
        profile: String,
        epochs: Int,
        hidden: Int = CloneTrainer.DEFAULT_HIDDEN,
        continueTraining: Boolean
    ) {
        requireEngine()

        chat(regular("Training "), variable(name), regular(" on profile "), variable(profile), regular("..."))

        withContext(Dispatchers.Default) {
            runCatching {
                val progress = CloneTrainer.Progress(
                    onMessage = { message -> chat(regular(message)) },
                    onProgress = ::showProgress
                )

                var result: CloneTrainer.Result? = null
                val time = measureTime {
                    result = CloneTrainer.train(
                        name = name,
                        profile = profile,
                        epochs = epochs,
                        hidden = hidden,
                        continueFrom = CloneModels.folderOf(name).takeIf { continueTraining },
                        progress = progress
                    )
                }
                result!! to time
            }.onFailure { error ->
                chat(markAsError("Training failed: ${error.localizedMessage}"))
            }.onSuccess { (result, time) ->
                CloneModels.reload()

                chat(
                    regular("Trained "),
                    variable(name),
                    regular(" on "),
                    variable("${result.windows}"),
                    regular(" windows in "),
                    variable(time.toString(DurationUnit.MINUTES, decimals = 2)),
                    regular(".")
                )
                chat(regular("Now run "), variable(".clone eval $name"), regular(" to see if it holds up."))
            }
        }
    }

    /**
     * Splits the profile the same way training did — same seed, same fractions — so the sequences
     * used here are the ones the model never saw. Evaluating on training data would report a clone
     * that memorized the recording as a perfect one.
     */
    private fun evaluate(name: String, folder: java.io.File, metadata: ModelMetadata) {
        val sequences = AimSequence.parse(metadata.profile)
        if (sequences.isEmpty()) {
            chat(markAsError("Profile '${metadata.profile}' has no usable recordings."))
            return
        }

        val holdout = CloneTrainer.split(sequences, metadata.seed).validation
        if (holdout.isEmpty()) {
            chat(markAsError("Profile '${metadata.profile}' is too short to hold anything out."))
            chat(regular("Record at least a few minutes in one go, then train again."))
            return
        }

        val model = CloneModel.load(folder)
        if (model == null) {
            chat(markAsError("Model '$name' could not be loaded."))
            return
        }

        model.use {
            val report = CloneEval.evaluate(model, holdout)
            if (report == null) {
                chat(markAsError("Not enough held-out data to evaluate."))
                return
            }

            chat(regular("Evaluated on "), variable("${report.ticks}"), regular(" ticks from "),
                variable("${report.sequences}"), regular(" held-out sequences."))
            printReport(report, sequences.sumOf { it.ticks.size })

            val auc = report.discriminator?.auc
            if (auc != null && !auc.isNaN()) {
                metadata.evalAuc = auc
                metadata.save(folder)
            }
        }
    }

    /**
     * The whole profile, not a held-out slice of it: nothing about a hand-written smoother was
     * fitted to this recording, so every tick of it is unseen data and the adversaries want all of
     * them.
     */
    private fun evaluateSmoother(source: SmoothAimSource, profile: String) {
        val sequences = AimSequence.parse(profile)
        if (sequences.isEmpty()) {
            chat(markAsError("Profile '$profile' has no usable recordings."))
            return
        }

        val report = CloneEval.evaluate(source, sequences)
        if (report == null) {
            chat(markAsError("Not enough recorded data to evaluate."))
            return
        }

        chat(regular("Evaluated "), variable(report.source), regular(" on "),
            variable("${report.ticks}"), regular(" ticks from "), variable("${report.sequences}"),
            regular(" sequences."))
        line(
            "Reproducibility",
            "the classifiers are seeded, the smoother's own draws are not — repeat runs move a little"
        )
        line(
            "Replayed geometry",
            "the target's range and hitbox are the recording's, so a smoother that modulates by " +
                "range is scored on the ranges the player actually fought at. The attack cooldown " +
                "is not: it comes off your own weapon as the run goes past, so whatever a smoother " +
                "does with it here is not a measurement"
        )
        printReport(report, sequences.sumOf { it.ticks.size })
    }

    /**
     * @param profileTicks everything the profile holds, used only to say how far short it falls
     *   when the classifier cannot run.
     */
    private fun printReport(report: CloneEval.Report, profileTicks: Int) {
        printMotion(report)
        printClicks(report)
        line(
            "Ray in hitbox",
            "player %.1f%%, clone %.1f%% of %d tracked ticks; inside %d blocks %.1f%% / %.1f%%".format(
                report.realHitbox.overall * 100f,
                report.cloneHitbox.overall * 100f,
                report.realHitbox.samples,
                HITBOX_REACH,
                report.realHitbox.within(HITBOX_REACH) * 100f,
                report.cloneHitbox.within(HITBOX_REACH) * 100f
            )
        )
        line("Ray in hitbox by range", HitboxHits.byRange(report.realHitbox, report.cloneHitbox))
        line(
            "Path efficiency",
            "player %.2f, clone %.2f (travel per degree closed; 1.0 = a straight line)".format(
                report.realPathEfficiency,
                report.clonePathEfficiency
            )
        )
        line("Off-grid steps", "${report.offGridSteps} (must be 0)")
        printAdversaries(report, profileTicks)
    }

    private fun printMotion(report: CloneEval.Report) {
        line(
            "Still ticks",
            "player %.1f%% / %.1f%%, clone %.1f%% / %.1f%%".format(
                report.realYaw.zeroFraction * 100f,
                report.realPitch.zeroFraction * 100f,
                report.cloneYaw.zeroFraction * 100f,
                report.clonePitch.zeroFraction * 100f
            )
        )
        line(
            "Mean step",
            "player %.3f° / %.3f°, clone %.3f° / %.3f°".format(
                report.realYaw.meanAbsStep,
                report.realPitch.meanAbsStep,
                report.cloneYaw.meanAbsStep,
                report.clonePitch.meanAbsStep
            )
        )
        line("Step distribution", "KS yaw %.3f, pitch %.3f (lower is closer)"
            .format(report.ksYaw, report.ksPitch))
        line(
            "Momentum (lag 1)",
            "player %.3f / %.3f, clone %.3f / %.3f".format(
                report.realYaw.autocorrelation[0],
                report.realPitch.autocorrelation[0],
                report.cloneYaw.autocorrelation[0],
                report.clonePitch.autocorrelation[0]
            )
        )
        line("Axis coupling", "player %.3f, clone %.3f"
            .format(report.realAxisCorrelation, report.cloneAxisCorrelation))
    }

    /**
     * Click rate belongs to whoever decided the swings. When that was not the generator, saying so
     * is the whole point — a zero here would read as "never swings", which is a measurement, and
     * this is the absence of one.
     */
    private fun printClicks(report: CloneEval.Report) {
        if (report.decidesAttacks) {
            line(
                "Click rate",
                "player %.1f cps, clone %.1f cps".format(
                    report.realClicks.clicksPerSecond,
                    report.cloneClicks.clicksPerSecond
                )
            )
        } else {
            line(
                "Click rate",
                "not measured — this source only moves the crosshair. The recording's own swings " +
                    "were replayed onto its aim, so the two figures below say where its crosshair " +
                    "sat when the player clicked, not when it would have"
            )
        }

        line(
            "Angle at click",
            "player %.2f°, clone %.2f° (median)".format(
                report.realClicks.medianAngleAtClick,
                report.cloneClicks.medianAngleAtClick
            )
        )
        line(
            "Swings off target",
            "player %.1f%%, clone %.1f%%".format(
                report.realClicks.missRate * 100f,
                report.cloneClicks.missRate * 100f
            )
        )
        line(
            "Aim point at swing",
            "player %+.2f/%+.2f ±%.2f/%.2f, clone %+.2f/%+.2f ±%.2f/%.2f (hitbox fractions)"
                .format(
                    report.realAimPoint.meanX, report.realAimPoint.meanY,
                    report.realAimPoint.spreadX, report.realAimPoint.spreadY,
                    report.cloneAimPoint.meanX, report.cloneAimPoint.meanY,
                    report.cloneAimPoint.spreadX, report.cloneAimPoint.spreadY
                )
        )
    }

    private fun printAdversaries(report: CloneEval.Report, profileTicks: Int) {
        val auc = report.discriminator?.auc
        line("Discriminator", auc?.let { "AUC %.3f".format(it) } ?: "not enough held-out data")
        chat(regular("Verdict: "), variable(report.verdict))

        report.trees?.let { trees ->
            line("Tree ensemble", "AUC %.3f over %d windows".format(trees.auc, trees.windows))
            if (trees.topFeatures.isNotEmpty()) {
                line(
                    "Most telling",
                    trees.topFeatures.joinToString(", ") {
                        "%s %.0f%%".format(it.first, it.second * 100f)
                    }
                )
            }
            chat(regular("Tree verdict: "), variable(trees.verdict))
        }

        reportShard(report.shardV1, "rotation deltas only, 40-tick sliding windows")
        reportShard(report.shardV2, "attack-centred 32+32 windows, aim in mouse counts")

        if (auc == null) {
            // The discriminator is the only part of this that answers the real question, so say
            // plainly what it would take to run it rather than leaving a blank line.
            val needed = CloneEval.ticksNeededForDiscriminator()
            chat(
                regular("The classifier needs about "),
                variable("$needed"),
                regular(" recorded ticks (~"),
                variable("${needed / TICKS_PER_MINUTE} min"),
                regular(") to run; this profile has "),
                variable("$profileTicks"),
                regular(".")
            )
        }
    }

    private fun requireEngine() {
        if (!DeepLearningEngine.isInitialized) {
            throw CommandException("Deep learning engine is not available.".asText())
        }
    }

    private fun line(label: String, value: String) {
        chat(regular("  $label: "), variable(value))
    }

    private fun formatLoss(value: Float?) = value?.let { "%.4f".format(it) } ?: "n/a"

    private fun reportShard(report: ShardSimulation.Report?, description: String) {
        if (report == null) {
            return
        }

        chat(regular("Against Shard "), variable(report.version.label), regular(" ($description):"))
        line("Classifier", "AUC %.3f over %d windows".format(report.auc, report.windows))
        line(
            "Over their threshold",
            "%.1f%% of windows, longest run %d".format(
                report.thresholdFraction * 100f,
                report.longestRun
            )
        )
        line(
            "Violation level",
            "peaked at %.1f of %.0f%s".format(
                report.peakBuffer,
                ShardSimulation.FLAG,
                report.secondsToFirstFlag?.let { " — flagged after ~%.1fs".format(it) } ?: ""
            )
        )
        chat(regular("Shard ${report.version.label} verdict: "), variable(report.verdict))
    }

    private fun showProgress(epoch: Int, epochs: Int, fraction: Float) {
        val percent = (fraction * 100f).toInt().coerceIn(0, 100)
        val filled = percent / 4

        val bar = textOf(
            regular("Training epoch "),
            variable("$epoch/$epochs"),
            regular(" — "),
            variable("$percent%"),
            regular("\n"),
            "[".asPlainText(ChatFormatting.GRAY),
            "█".repeat(filled).asPlainText(ChatFormatting.GREEN),
            "░".repeat(25 - filled).asPlainText(ChatFormatting.DARK_GRAY),
            "]".asPlainText(ChatFormatting.GRAY)
        )

        mc.execute {
            mc.gui.setOverlayMessage(bar, false)
        }
    }

    private fun modelParameter(existing: Boolean) = ParameterBuilder
        .begin<String>("name")
        .verifiedBy(ParameterBuilder.STRING_VALIDATOR)
        .autocompletedFrom {
            if (existing) {
                modelsFolder.listFiles { file -> CloneModel.isModelFolder(file) }?.map { it.name }
            } else {
                emptyList()
            }
        }
        .required()
        .build()

    private fun profileParameter() = ParameterBuilder
        .begin<String>("profile")
        .verifiedBy(ParameterBuilder.STRING_VALIDATOR)
        .autocompletedFrom { AimSequence.profiles() }
        .required()
        .build()

    private fun smootherParameter() = ParameterBuilder
        .begin<String>("smoother")
        .verifiedBy(ParameterBuilder.STRING_VALIDATOR)
        .autocompletedFrom { smootherNames() }
        .required()
        .build()

    /**
     * KillAura's rotation config, because it is the one built with `combatSpecific` and therefore
     * the only one carrying every smoother the client has. Its live instance rather than a fresh
     * one: the sliders the user tuned in the menu are part of what is being scored, and a smoother
     * evaluated at its defaults would answer a question nobody asked.
     */
    private fun smoothers() = KillAuraRotationsValueGroup.angleSmoothModes

    private fun smootherNames() = smoothers().map { it.name }

    private fun smootherNamed(name: String) = smoothers().firstOrNull { smooth ->
        smooth.tag.equals(name, ignoreCase = true) ||
            smooth.tagAliases.any { it.equals(name, ignoreCase = true) }
    }
}
