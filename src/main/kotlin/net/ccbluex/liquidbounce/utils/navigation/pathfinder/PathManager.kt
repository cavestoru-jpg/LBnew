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

package net.ccbluex.liquidbounce.utils.navigation.pathfinder

import kotlinx.coroutines.*
import net.ccbluex.liquidbounce.event.EventListener
import net.ccbluex.liquidbounce.event.events.MovementInputEvent
import net.ccbluex.liquidbounce.event.events.SprintEvent
import net.ccbluex.liquidbounce.event.events.WorldChangeEvent
import net.ccbluex.liquidbounce.event.handler
import net.ccbluex.liquidbounce.event.tickHandler
import net.ccbluex.liquidbounce.features.module.modules.movement.pathfinder.ModulePathFinder
import net.ccbluex.liquidbounce.utils.client.chat
import net.ccbluex.liquidbounce.utils.client.mc
import net.ccbluex.liquidbounce.utils.client.player
import net.ccbluex.liquidbounce.utils.navigation.pathfinder.movement.MovementKind
import net.ccbluex.liquidbounce.utils.navigation.pathfinder.movement.isChunkLoaded
import net.ccbluex.liquidbounce.utils.kotlin.EventPriorityConvention.CRITICAL_MODIFICATION
import net.ccbluex.liquidbounce.utils.navigation.pathfinder.calc.CalculationContext
import net.ccbluex.liquidbounce.utils.navigation.pathfinder.calc.Path
import net.ccbluex.liquidbounce.utils.navigation.pathfinder.calc.PathCalculator
import net.ccbluex.liquidbounce.utils.navigation.pathfinder.calc.PathNode
import net.ccbluex.liquidbounce.utils.navigation.pathfinder.exec.PathExecutor
import net.ccbluex.liquidbounce.utils.navigation.pathfinder.goal.Goal
import net.ccbluex.liquidbounce.utils.navigation.pathfinder.goal.GoalBlock
import net.minecraft.core.BlockPos
import net.minecraft.world.phys.BlockHitResult
import java.util.concurrent.atomic.AtomicBoolean

data class PathConfig(
    val allowParkour: Boolean = false,
    val allowFallDamage: Boolean = false,
    val maxFallBlocks: Int = 3,
    val canSprint: Boolean = true,
    val allowBreak: Boolean = false,
    val allowPlace: Boolean = false,
    val smoothing: Boolean = true,
    /**
     * Weighted-A* heuristic multiplier (>= 1.0). Higher = greedier toward the goal: reaches the
     * loaded-chunk frontier sooner and with fewer iterations (better beyond render, faster calc),
     * at the cost of slightly less optimal paths.
     */
    val heuristicWeight: Double = 1.3,
    /** Iteration budget for the pure-navigation pass. */
    val walkMaxIterations: Int = 6000,
    /** Iteration budget for the dig/place fallback pass (more, since those edges are costly). */
    val mutateMaxIterations: Int = 20000,
    val replanCooldownTicks: Int = 5,
)

/**
 * Central pathfinding service. Consumed by ModulePathFinder, CommandGoto, autofarms.
 *
 * All public methods are called on the MAIN THREAD.
 * A* calculation runs off-thread via [PathCalculator] (Dispatchers.Default).
 */
object PathManager : EventListener {

    enum class Status { IDLE, CALCULATING, FOLLOWING, ARRIVED, FAILED, UNREACHABLE }

    @Volatile var status: Status = Status.IDLE
        private set

    @Volatile var currentGoal: Goal? = null
        private set

    @Volatile var currentPath: Path? = null
        private set

    private var config: PathConfig = PathConfig()

    // Callbacks
    private var onArrive: (() -> Unit)? = null
    private var onFailed: ((Status) -> Unit)? = null

    // Coroutine scope for background calculation. Recreated on stop() so cancelled coroutines
    // from a previous world/session cannot leak or interfere with new path requests.
    private var calcScope = CoroutineScope(Dispatchers.Default + SupervisorJob() + CoroutineName("PathManager"))
    private var calcJob: Job? = null
    private val calcInFlight = AtomicBoolean(false)

    // Executor — recreated for each new path
    @Volatile private var executor: PathExecutor? = null

    // Replan throttling
    private var replanCooldownRemaining = 0
    private var replanRequested = false

    // Segment-replan progress tracking (unbounded range + stuck detection)
    private var lastBestHeuristic = Double.POSITIVE_INFINITY
    private var failedReplans = 0
    private val maxFailedReplans = 5

    // Beyond-render handling: when a partial path stops at the loaded-chunk boundary we are not
    // stuck — we just need the next chunks to stream in. These waits are tracked separately and
    // throttled more loosely so we don't falsely declare UNREACHABLE while walking off the map.
    private var frontierWaits = 0
    private val maxFrontierWaits = 60
    private val frontierReplanCooldownTicks = 20
    @Volatile private var waitingForChunks = false

    // Diagnostics — announce path composition / unreachable once per goto()
    private var announcedPath = false

    // ---- PUBLIC API ----

    fun goto(
        goal: Goal,
        config: PathConfig = PathConfig(),
        onArrive: (() -> Unit)? = null,
        onFailed: ((Status) -> Unit)? = null,
    ) {
        this.currentGoal = goal
        this.config = config
        this.onArrive = onArrive
        this.onFailed = onFailed
        announcedPath = false
        lastBestHeuristic = Double.POSITIVE_INFINITY
        failedReplans = 0
        frontierWaits = 0
        waitingForChunks = false
        startCalculation(goal, config)
    }

    fun setGoal(goal: Goal) {
        currentGoal = goal
        startCalculation(goal, config)
    }

    fun stop() {
        cancelCalc()
        // Cancel the entire old calculation scope and replace it so any in-flight or queued
        // coroutines from the previous session cannot keep running after stop().
        calcScope.cancel()
        calcScope = CoroutineScope(Dispatchers.Default + SupervisorJob() + CoroutineName("PathManager"))
        executor = null
        currentPath = null
        currentGoal = null
        transitionTo(Status.IDLE)
        replanRequested = false
        waitingForChunks = false
        frontierWaits = 0
    }

    fun pause() {
        if (status == Status.FOLLOWING) {
            executor = null
            transitionTo(Status.CALCULATING)
        }
    }

    fun resume() {
        val path = currentPath ?: return
        val goal = currentGoal ?: return
        rebuildExecutor(path)
        transitionTo(Status.FOLLOWING)
    }

    suspend fun gotoAndAwait(goal: Goal, config: PathConfig = PathConfig()): Status {
        goto(goal, config)
        // Poll until terminal state
        while (status == Status.CALCULATING || status == Status.FOLLOWING) {
            delay(50)
        }
        return status
    }

    /** For .goto with no args: returns goal for the block under the crosshair. */
    fun crosshairBlockGoal(): Goal? {
        val hit = mc.hitResult as? BlockHitResult ?: return null
        return GoalBlock(hit.blockPos)
    }

    // ---- INTERNAL ----

    private fun startCalculation(goal: Goal, cfg: PathConfig) {
        cancelCalc()
        transitionTo(Status.CALCULATING)

        // Snapshot start position on the main thread
        val startPos = player.blockPosition()

        calcJob = calcScope.launch {
            calcInFlight.set(true)
            try {
                val baseCtx = CalculationContext(
                    allowParkour = cfg.allowParkour,
                    allowFallDamage = cfg.allowFallDamage,
                    maxFallBlocks = cfg.maxFallBlocks,
                    canSprint = cfg.canSprint,
                    allowBreak = cfg.allowBreak,
                    allowPlace = cfg.allowPlace,
                    smoothing = cfg.smoothing,
                )

                // Pass 1: pure navigation — walk/jump/climb only, no world mutation.
                // Best-effort: returns a partial path toward the goal even if it can't reach it.
                val walkPath = PathCalculator.calculate(
                    start = startPos,
                    goal = goal,
                    ctx = baseCtx.copy(canMutate = false),
                    maxIterations = cfg.walkMaxIterations,
                    heuristicWeight = cfg.heuristicWeight,
                )

                // If the walk path stops at the loaded-chunk boundary, the goal is simply beyond
                // render — don't burn the (much larger) dig/place iteration budget trying to mine
                // toward a region we can't even see yet. Walk to the frontier and re-plan once the
                // next chunks have streamed in.
                val walkFrontier = walkPath != null &&
                    !walkPath.reachedGoal &&
                    isFrontierLimited(walkPath.nodes.last())

                // Pass 2: if walking doesn't fully reach the goal AND mutation is permitted,
                // try the shortest dig/pillar/place route. Prefer it only when it actually
                // reaches the goal (or walking found nothing at all).
                var path = walkPath
                if (walkPath?.reachedGoal != true && !walkFrontier && (cfg.allowBreak || cfg.allowPlace)) {
                    val mutatePath = PathCalculator.calculate(
                        start = startPos,
                        goal = goal,
                        ctx = baseCtx.copy(canMutate = true),
                        maxIterations = cfg.mutateMaxIterations,
                        heuristicWeight = cfg.heuristicWeight,
                    )
                    if (mutatePath != null && (walkPath == null || mutatePath.reachedGoal)) {
                        path = mutatePath
                    }
                }

                // Hand off to the Minecraft main thread
                mc.execute { onPathReady(path) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                // Surface off-thread failures instead of hanging forever in CALCULATING.
                mc.execute {
                    transitionTo(Status.FAILED)
                    if (!announcedPath) {
                        announcedPath = true
                        chat("§b[PathFinder] §cОшибка расчёта: §f${e.javaClass.simpleName}: ${e.message}")
                    }
                    onFailed?.invoke(Status.FAILED)
                }
            } finally {
                calcInFlight.set(false)
            }
        }
    }

    private fun onPathReady(path: Path?) {
        if (status == Status.IDLE) return  // was stopped while calculating

        if (path == null || path.isEmpty) {
            clearActivePath()
            transitionTo(Status.UNREACHABLE)
            if (!announcedPath) {
                announcedPath = true
                chat("§b[PathFinder] §cНет пути до цели (UNREACHABLE)")
            }
            onFailed?.invoke(Status.UNREACHABLE)
            return
        }

        // Stuck guard for segment replanning: if a partial path stops bringing us closer to
        // the goal across several consecutive replans, treat the goal as unreachable.
        // A partial path that ends at the loaded-chunk boundary is a "waiting for chunks" case,
        // not a stuck case — it gets a separate, much more lenient budget.
        val goal = currentGoal
        if (!path.reachedGoal && goal != null) {
            val endNode = path.nodes.last()
            val endHeuristic = goal.heuristic(endNode.x, endNode.y, endNode.z)
            val frontier = isFrontierLimited(endNode)
            waitingForChunks = frontier
            when {
                endHeuristic < lastBestHeuristic - 0.5 -> {
                    // Real progress toward the goal — reset both budgets.
                    lastBestHeuristic = endHeuristic
                    failedReplans = 0
                    frontierWaits = 0
                }
                frontier -> {
                    // Parked at the render boundary; let chunks stream in and keep trying.
                    frontierWaits++
                    if (frontierWaits >= maxFrontierWaits) {
                        clearActivePath()
                        transitionTo(Status.UNREACHABLE)
                        chat("§b[PathFinder] §cНе удаётся прогрузить чанки по пути к цели")
                        onFailed?.invoke(Status.UNREACHABLE)
                        return
                    }
                }
                else -> {
                    failedReplans++
                    if (failedReplans >= maxFailedReplans) {
                        clearActivePath()
                        transitionTo(Status.UNREACHABLE)
                        chat("§b[PathFinder] §cЗастрял — цель недостижима")
                        onFailed?.invoke(Status.UNREACHABLE)
                        return
                    }
                }
            }
        } else {
            lastBestHeuristic = Double.POSITIVE_INFINITY
            failedReplans = 0
            frontierWaits = 0
            waitingForChunks = false
        }

        currentPath = path
        rebuildExecutor(path)
        transitionTo(Status.FOLLOWING)

        if (!announcedPath) {
            announcedPath = true
            val dig = path.movements.count { it.kind == MovementKind.DIG }
            val pillar = path.movements.count { it.kind == MovementKind.PILLAR }
            val place = path.movements.count { it.kind == MovementKind.PLACE }
            if (dig + pillar + place == 0) {
                chat("§b[PathFinder] §aПуть пешком: §f${path.movements.size}§a шагов")
            } else {
                chat(
                    "§b[PathFinder] §eПуть с изменением мира: §f${path.movements.size}§e шагов " +
                        "(dig=§f$dig§e, pillar=§f$pillar§e, place=§f$place§e)"
                )
            }
        }
    }

    private fun rebuildExecutor(path: Path) {
        if (!ModulePathFinder.enabled) return
        val execCtx = CalculationContext(
            allowParkour = config.allowParkour,
            allowFallDamage = config.allowFallDamage,
            maxFallBlocks = config.maxFallBlocks,
            canSprint = config.canSprint,
            allowBreak = config.allowBreak,
            allowPlace = config.allowPlace,
            canMutate = config.allowBreak || config.allowPlace,
            smoothing = config.smoothing,
        )
        executor = PathExecutor(
            path = path,
            ctx = execCtx,
            owner = ModulePathFinder,
            rotations = ModulePathFinder.rotations,
            canSprint = config.canSprint,
            onReplan = { scheduleReplan() },
            onFinished = { onArrived() },
        )
    }

    private fun scheduleReplan() {
        replanRequested = true
    }

    private fun tryFastRepair(): Boolean {
        val path = currentPath ?: return false
        val exec = executor ?: return false
        val repaired = PathRepair.tryRepair(path, exec.currentMovementIndex, config) ?: return false
        currentPath = repaired
        rebuildExecutor(repaired)
        failedReplans = 0
        frontierWaits = 0
        waitingForChunks = false
        lastBestHeuristic = Double.POSITIVE_INFINITY
        return true
    }

    private fun onArrived() {
        val goal = currentGoal ?: run { clearActivePath(); transitionTo(Status.ARRIVED); return }
        val pos = player.blockPosition()
        if (goal.isInGoal(pos)) {
            clearActivePath()
            transitionTo(Status.ARRIVED)
            onArrive?.invoke()
        } else {
            // End of a best-effort segment (or stuck) — continue planning from here.
            // This is what gives unbounded range: walk a segment, re-plan, repeat.
            failedReplans = 0
            scheduleReplan()
        }
    }

    /** Drops the active path + executor so the comet trail stops rendering, but keeps the goal/status. */
    private fun clearActivePath() {
        executor = null
        currentPath = null
        replanRequested = false
    }

    private fun cancelCalc() {
        calcJob?.cancel()
        calcJob = null
        calcInFlight.set(false)
    }

    private fun transitionTo(newStatus: Status) {
        status = newStatus
    }

    /**
     * True if [node] sits on the loaded-chunk boundary, i.e. at least one cardinal neighbour lies
     * in a chunk that hasn't been received from the server yet. Such a node is the legitimate end
     * of a best-effort segment when travelling past the render distance — we walk there and wait
     * for the next chunks instead of declaring the goal unreachable.
     */
    private fun isFrontierLimited(node: PathNode): Boolean =
        !isChunkLoaded(node.x + 1, node.z) ||
            !isChunkLoaded(node.x - 1, node.z) ||
            !isChunkLoaded(node.x, node.z + 1) ||
            !isChunkLoaded(node.x, node.z - 1)

    // ---- EVENT HANDLERS ----

    @Suppress("unused")
    private val tickHandler = tickHandler {
        if (status == Status.IDLE) return@tickHandler

        // Dynamic goal tracking (items, entities)
        val goal = currentGoal
        if (goal != null && goal.isDynamic() && status == Status.FOLLOWING) {
            val newTarget = goal.currentTargetPos()
            if (newTarget == null) {
                // Entity gone — consider arrived (item was picked up or despawned)
                onArrived()
                return@tickHandler
            }
        }

        if (replanCooldownRemaining > 0) {
            replanCooldownRemaining--
        } else if (replanRequested && !calcInFlight.get()) {
            replanRequested = false
            val g = currentGoal ?: return@tickHandler

            if (tryFastRepair()) {
                replanCooldownRemaining = config.replanCooldownTicks
                return@tickHandler
            }

            replanCooldownRemaining =
                if (waitingForChunks) frontierReplanCooldownTicks else config.replanCooldownTicks
            startCalculation(g, config)
        }
    }

    @Suppress("unused")
    private val moveInputHandler = handler<MovementInputEvent>(priority = CRITICAL_MODIFICATION) { event ->
        if (status != Status.FOLLOWING) return@handler
        executor?.onMovementInput(event)
    }

    @Suppress("unused")
    private val sprintHandler = handler<SprintEvent>(priority = CRITICAL_MODIFICATION) { event ->
        if (status != Status.FOLLOWING) return@handler
        executor?.onSprint(event)
    }

    @Suppress("unused")
    private val worldChangeHandler = handler<WorldChangeEvent> {
        stop()
    }
}
