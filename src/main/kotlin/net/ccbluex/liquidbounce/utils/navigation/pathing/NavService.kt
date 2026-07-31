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

package net.ccbluex.liquidbounce.utils.navigation.pathing

import kotlinx.coroutines.CoroutineName
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import net.ccbluex.liquidbounce.event.EventListener
import net.ccbluex.liquidbounce.event.events.MovementInputEvent
import net.ccbluex.liquidbounce.event.events.SprintEvent
import net.ccbluex.liquidbounce.event.events.WorldChangeEvent
import net.ccbluex.liquidbounce.event.handler
import net.ccbluex.liquidbounce.event.tickHandler
import net.ccbluex.liquidbounce.features.module.ClientModule
import net.ccbluex.liquidbounce.utils.aiming.RotationsValueGroup
import net.ccbluex.liquidbounce.utils.client.logger
import net.ccbluex.liquidbounce.utils.client.mc
import net.ccbluex.liquidbounce.utils.client.player
import net.ccbluex.liquidbounce.utils.kotlin.EventPriorityConvention.CRITICAL_MODIFICATION
import net.ccbluex.liquidbounce.utils.kotlin.Priority
import net.ccbluex.liquidbounce.utils.navigation.pathing.cost.NavCaps
import net.ccbluex.liquidbounce.utils.navigation.pathing.exec.GroundExecutor
import net.ccbluex.liquidbounce.utils.navigation.pathing.exec.NavExecStatus
import net.ccbluex.liquidbounce.utils.navigation.pathing.exec.NavPath
import net.ccbluex.liquidbounce.utils.navigation.pathing.goal.NavGoal
import net.ccbluex.liquidbounce.utils.navigation.pathing.move.NavMove
import net.ccbluex.liquidbounce.utils.navigation.pathing.plan.GroundPlanner
import net.ccbluex.liquidbounce.utils.navigation.pathing.plan.NavBlockSource
import net.ccbluex.liquidbounce.utils.navigation.pathing.plan.NavStandingSpot
import net.ccbluex.liquidbounce.utils.navigation.pathing.plan.asBlockSource
import net.ccbluex.liquidbounce.utils.navigation.pathing.search.NavSearch
import net.ccbluex.liquidbounce.utils.navigation.pathing.search.NavSearchLimits
import net.ccbluex.liquidbounce.utils.navigation.pathing.search.NavSearchResult
import net.ccbluex.liquidbounce.utils.navigation.pathing.search.NavSearchWorkspace
import net.ccbluex.liquidbounce.utils.navigation.pathing.world.NavBlockClass
import net.ccbluex.liquidbounce.utils.navigation.pathing.world.NavWorld
import net.minecraft.core.BlockPos
import net.minecraft.world.phys.BlockHitResult
import java.util.concurrent.atomic.AtomicBoolean

/** What the navigation service is currently doing. */
enum class NavStatus {
    /** Nothing requested. */
    IDLE,

    /** A search is running off-thread. */
    CALCULATING,

    /** Walking a route. */
    FOLLOWING,

    /** The goal was reached. */
    ARRIVED,

    /** Something went wrong; see the chat or the debug overlay. */
    FAILED,

    /** No route to the goal exists from here. */
    UNREACHABLE,
}

/**
 * A consumer's handle on its navigation request.
 *
 * Held by whoever asked to go somewhere, so it can retarget or cancel without knowing whether it is
 * still the active request. A handle whose owner was preempted simply reports [isActive] false.
 */
class NavHandle internal constructor(
    val owner: ClientModule,
    internal val priority: Priority,
) {
    /** True while this handle is the one the service is acting on. */
    val isActive: Boolean get() = NavService.isActiveHandle(this)

    /** Current status, or [NavStatus.IDLE] if this handle was preempted. */
    val status: NavStatus get() = if (isActive) NavService.status else NavStatus.IDLE

    /** Points the same request at a new goal without restarting it. */
    fun retarget(goal: NavGoal) {
        if (isActive) NavService.retarget(goal)
    }

    /** Gives up this request. Harmless if it was already preempted. */
    fun cancel() {
        if (isActive) NavService.stop()
    }
}

/**
 * The engine's front door: everything that wants to walk somewhere goes through here.
 *
 * The previous engine's `PathManager` was a singleton wired directly to one module — it refused to
 * build an executor unless that module was enabled and always used that module's rotation settings,
 * which is why AutoMine, autofarms and combat following could never use it. Here a request carries
 * its own owner, capabilities and rotation group, and requests are arbitrated by [Priority], so a
 * combat module can preempt a long-distance travel command and hand control back afterwards.
 *
 * All public methods are main-thread. Searching happens on [Dispatchers.Default] and the result is
 * handed back through `mc.execute`.
 */
object NavService : EventListener {

    @Volatile
    var status: NavStatus = NavStatus.IDLE
        private set

    /** The route currently being followed, exposed for rendering and diagnostics. */
    @Volatile
    var currentPath: NavPath? = null
        private set

    /** Where we are trying to get to. */
    @Volatile
    var currentGoal: NavGoal? = null
        private set

    /** Statistics from the most recent search, for the debug overlay. */
    @Volatile
    var lastSearch: NavSearchResult? = null
        private set

    private var activeHandle: NavHandle? = null

    /**
     * Whether we are currently holding a reference on [NavWorld].
     *
     * Tracked explicitly rather than inferred from [activeHandle]: the two are cleared at different
     * points, and inferring it leaked the reference every time [stop] ran, leaving the chunk cache
     * subscribed and updating forever.
     */
    private var worldAcquired = false

    private var caps: NavCaps = NavCaps.TRAVEL
    private var rotations: RotationsValueGroup? = null
    private var onArrive: (() -> Unit)? = null
    private var onFailed: ((NavStatus) -> Unit)? = null

    private var executor: GroundExecutor? = null

    private var searchScope = newScope()
    private var searchJob: Job? = null
    private val searching = AtomicBoolean(false)

    /** One workspace, reused by every search. This is what keeps replanning allocation-free. */
    private val workspace = NavSearchWorkspace()

    private var replanRequested = false
    private var replanCooldown = 0

    /** Consecutive replans that failed to bring us closer, before we call the goal unreachable. */
    private var stalledReplans = 0

    /** Replans spent waiting for chunks to stream in, which get a far more generous budget. */
    private var frontierWaits = 0
    private var waitingForChunks = false
    private var bestHeuristicSoFar = Double.POSITIVE_INFINITY

    /** Weighted-A* multiplier, taken from the requesting module's settings. */
    private var heuristicWeight = DEFAULT_HEURISTIC_WEIGHT

    /** Consecutive attempts deferred because the block cache was not filled in yet. */
    private var cacheWaits = 0

    // -----------------------------------------------------------------------
    //  Public API
    // -----------------------------------------------------------------------

    /**
     * Asks to walk to [goal].
     *
     * Preempts any request of lower priority; a request of lower priority than the active one is
     * rejected and comes back as a handle that is already inactive.
     */
    @Suppress("LongParameterList")
    fun request(
        owner: ClientModule,
        goal: NavGoal,
        caps: NavCaps = NavCaps.TRAVEL,
        rotations: RotationsValueGroup,
        priority: Priority = Priority.NORMAL,
        heuristicWeight: Double = DEFAULT_HEURISTIC_WEIGHT,
        onArrive: (() -> Unit)? = null,
        onFailed: ((NavStatus) -> Unit)? = null,
    ): NavHandle {
        val handle = NavHandle(owner, priority)

        val active = activeHandle
        if (active != null && active.priority.priority > priority.priority) return handle

        acquireWorld()
        activeHandle = handle
        this.caps = caps
        this.rotations = rotations
        this.onArrive = onArrive
        this.onFailed = onFailed
        this.heuristicWeight = heuristicWeight.coerceAtLeast(1.0)

        currentGoal = goal
        resetProgressTracking()
        startSearch(goal)
        return handle
    }

    /** Retargets the active request. */
    fun retarget(goal: NavGoal) {
        currentGoal = goal
        resetProgressTracking()
        startSearch(goal)
    }

    /** Stops navigating and releases the world cache. */
    fun stop() {
        cancelSearch()
        searchScope.cancel()
        searchScope = newScope()

        releaseWorld()
        activeHandle = null
        executor = null
        currentPath = null
        currentGoal = null
        onArrive = null
        onFailed = null
        replanRequested = false
        waitingForChunks = false
        status = NavStatus.IDLE
    }

    internal fun isActiveHandle(handle: NavHandle): Boolean = activeHandle === handle

    /** Block the player is looking at, for a bare `.nav goto`. */
    fun crosshairBlock(): BlockPos? = (mc.hitResult as? BlockHitResult)?.blockPos

    /**
     * Why the planner would or would not let the player stand at a position.
     *
     * A search that cannot reach its goal has to exhaust everything reachable before it can say so,
     * which looks identical whether the goal is walled off or simply not a place a body fits. This
     * answers that question directly instead of leaving it to be inferred from expansion counts.
     */
    fun describeOccupancy(pos: BlockPos, caps: NavCaps = this.caps): String =
        NavStandingSpot.describe(worldSource, pos.x, pos.y, pos.z, caps)

    /** True when the body described by [caps] could hold this position, as the planner sees it. */
    fun isOccupiable(pos: BlockPos, caps: NavCaps = this.caps): Boolean =
        NavStandingSpot.canOccupy(worldSource, pos.x, pos.y, pos.z, caps)

    /**
     * Moves a requested position to the nearest one a player can actually occupy.
     *
     * Pointing at the ground resolves upward onto it; pointing into mid-air resolves downward onto
     * whatever is holding weight. A goal the planner cannot satisfy is worse than a slightly moved
     * one, because the search can only reject it after exhausting everything reachable.
     */
    fun resolveStandingSpot(target: BlockPos, caps: NavCaps = this.caps): BlockPos =
        NavStandingSpot.resolve(worldSource, target, caps)

    /** Reads the shared cache directly; the one-chunk cursor is not worth it for occasional lookups. */
    private val worldSource = NavBlockSource { x, y, z -> NavWorld.packedAt(x, y, z) }

    // -----------------------------------------------------------------------
    //  Searching
    // -----------------------------------------------------------------------

    private fun startSearch(goal: NavGoal) {
        cancelSearch()
        status = NavStatus.CALCULATING

        // The block cache fills on background workers after we subscribe. Searching before the
        // player's own surroundings are in it reads unloaded space in every direction and concludes
        // we are walled in — which looks exactly like a perfectly ordinary destination being
        // rejected as unreachable.
        if (!isCacheReadyAroundPlayer()) {
            cacheWaits++
            if (cacheWaits > MAX_CACHE_WAITS) {
                cacheWaits = 0
                finishUnreachable()
                return
            }
            replanRequested = true
            replanCooldown = CACHE_WAIT_COOLDOWN
            return
        }
        cacheWaits = 0

        // Snapshot everything the search needs while we are still on the main thread.
        val start = player.blockPosition().asLong()
        val snapshotCaps = caps
        val weight = heuristicWeight

        searchJob = searchScope.launch {
            searching.set(true)
            try {
                val result = runSearch(start, goal, snapshotCaps, weight)
                mc.execute { onSearchFinished(result) }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Throwable) {
                mc.execute { onSearchFailed(e) }
            } finally {
                searching.set(false)
            }
        }
    }

    private fun runSearch(start: Long, goal: NavGoal, caps: NavCaps, weight: Double): NavSearchResult {
        val result = searchWith(start, goal, caps, weight)
        if (!caps.allowPlace) return result

        // Capabilities only decide whether placing is allowed at all, not how much of it a whole
        // route adds up to. Setting off across a two-hundred-block bridge with a stack of sixty-four
        // strands the player halfway over; planning again without placing at least produces a route
        // that can be finished.
        val required = NavMove.placementsIn(result.moves)
        if (required <= caps.placeableBlocks) return result

        logger.debug("Nav: route needs $required blocks but only ${caps.placeableBlocks} are carried; replanning")
        return searchWith(start, goal, caps.copy(allowPlace = false, placeableBlocks = 0), weight)
    }

    private fun searchWith(start: Long, goal: NavGoal, caps: NavCaps, weight: Double): NavSearchResult {
        val planner = GroundPlanner(NavWorld.reader().asBlockSource(), caps)

        return NavSearch.search(
            start = start,
            goal = goal,
            neighbors = planner,
            workspace = workspace,
            limits = NavSearchLimits(
                maxIterations = MAX_ITERATIONS,
                heuristicWeight = weight,
                // Goals estimate in walking time; anything faster has to scale them down or the
                // estimate becomes an overestimate and the search stops being optimal.
                heuristicScale = caps.heuristicScale,
                timeoutNanos = SEARCH_TIMEOUT_NANOS,
            ),
            isFrontier = ::isOnLoadedFrontier,
        )
    }

    /**
     * Is the cache filled in far enough around the player to plan from?
     *
     * Checks the player's own chunk and its four neighbours. That is enough to tell a cache that is
     * still filling from one that genuinely ends at the edge of the loaded world.
     */
    private fun isCacheReadyAroundPlayer(): Boolean {
        val position = player.blockPosition()
        val x = position.x
        val z = position.z
        return NavWorld.isLoaded(x, z) &&
            NavWorld.isLoaded(x + CHUNK, z) &&
            NavWorld.isLoaded(x - CHUNK, z) &&
            NavWorld.isLoaded(x, z + CHUNK) &&
            NavWorld.isLoaded(x, z - CHUNK)
    }

    /**
     * A node sits on the frontier when a neighbouring column has not been received yet.
     *
     * Ending a best-effort segment here is what makes travel past the render distance work: we walk
     * to the edge of what we know, the next chunks arrive on the way, and the replan sees further.
     */
    private fun isOnLoadedFrontier(node: Long): Boolean {
        val x = BlockPos.getX(node)
        val z = BlockPos.getZ(node)
        return !NavWorld.isLoaded(x + 1, z) ||
            !NavWorld.isLoaded(x - 1, z) ||
            !NavWorld.isLoaded(x, z + 1) ||
            !NavWorld.isLoaded(x, z - 1)
    }

    private fun onSearchFinished(result: NavSearchResult) {
        if (status == NavStatus.IDLE) return

        lastSearch = result
        val goal = currentGoal ?: return

        val path = NavPath.of(result)
        if (path.isEmpty) {
            finishUnreachable()
            return
        }

        if (!path.reachedGoal && !trackPartialProgress(path, goal)) return

        // The request can be cancelled or preempted while its search is in flight, in which case
        // there is nobody left to walk the route we just computed.
        val owner = activeHandle?.owner
        val rotationGroup = rotations
        if (owner == null || rotationGroup == null) {
            status = NavStatus.IDLE
            return
        }

        currentPath = path
        executor = GroundExecutor(path, caps, owner, rotationGroup)
        status = NavStatus.FOLLOWING
    }

    /**
     * Decides whether a partial route represents progress worth walking.
     *
     * Returns false when the request has been given up on, in which case the caller stops.
     */
    private fun trackPartialProgress(path: NavPath, goal: NavGoal): Boolean {
        val end = path.size - 1
        val heuristic = goal.heuristic(path.xAt(end), path.yAt(end), path.zAt(end))
        waitingForChunks = isOnLoadedFrontier(path.positions[end])

        when {
            heuristic < bestHeuristicSoFar - PROGRESS_EPSILON -> {
                bestHeuristicSoFar = heuristic
                stalledReplans = 0
                frontierWaits = 0
            }

            waitingForChunks -> {
                // Parked at the edge of the loaded world. Not stuck — just waiting for the server.
                frontierWaits++
                if (frontierWaits >= MAX_FRONTIER_WAITS) {
                    finishUnreachable()
                    return false
                }
            }

            else -> {
                stalledReplans++
                if (stalledReplans >= MAX_STALLED_REPLANS) {
                    finishUnreachable()
                    return false
                }
            }
        }
        return true
    }

    private fun onSearchFailed(error: Throwable) {
        logger.error("Navigation search failed", error)
        currentPath = null
        executor = null
        status = NavStatus.FAILED
        onFailed?.invoke(NavStatus.FAILED)
    }

    private fun finishUnreachable() {
        currentPath = null
        executor = null
        status = NavStatus.UNREACHABLE
        onFailed?.invoke(NavStatus.UNREACHABLE)
        releaseWorld()
        activeHandle = null
    }

    private fun onArrivedAtRouteEnd() {
        val goal = currentGoal
        val position = player.blockPosition()

        if (goal == null || goal.isGoal(position)) {
            currentPath = null
            executor = null
            status = NavStatus.ARRIVED
            onArrive?.invoke()
            releaseWorld()
            activeHandle = null
            return
        }

        // End of a best-effort segment. Plan the next one from here — this is what gives the engine
        // unbounded range. Drop the finished executor and leave FOLLOWING, or the movement handler
        // would re-run the completed route every tick until the replan lands.
        executor = null
        status = NavStatus.CALCULATING
        stalledReplans = 0
        replanRequested = true
    }

    private fun resetProgressTracking() {
        bestHeuristicSoFar = Double.POSITIVE_INFINITY
        stalledReplans = 0
        frontierWaits = 0
        waitingForChunks = false
    }

    private fun cancelSearch() {
        searchJob?.cancel()
        searchJob = null
        searching.set(false)
    }

    private fun acquireWorld() {
        if (worldAcquired) return
        NavWorld.acquire()
        worldAcquired = true
    }

    private fun releaseWorld() {
        if (!worldAcquired) return
        NavWorld.release()
        worldAcquired = false
    }

    private fun newScope() =
        CoroutineScope(Dispatchers.Default + SupervisorJob() + CoroutineName("NavService"))

    // -----------------------------------------------------------------------
    //  Event handlers
    // -----------------------------------------------------------------------

    @Suppress("unused")
    private val replanHandler = tickHandler {
        if (status == NavStatus.IDLE) return@tickHandler

        if (replanCooldown > 0) {
            replanCooldown--
            return@tickHandler
        }
        if (!replanRequested || searching.get()) return@tickHandler

        replanRequested = false
        val goal = currentGoal ?: return@tickHandler
        replanCooldown = if (waitingForChunks) FRONTIER_REPLAN_COOLDOWN else REPLAN_COOLDOWN
        startSearch(goal)
    }

    @Suppress("unused")
    private val movementHandler = handler<MovementInputEvent>(priority = CRITICAL_MODIFICATION) { event ->
        if (status != NavStatus.FOLLOWING) return@handler
        val active = executor ?: return@handler

        when (active.tick(event)) {
            NavExecStatus.RUNNING -> Unit
            NavExecStatus.FINISHED -> onArrivedAtRouteEnd()
            NavExecStatus.NEEDS_REPLAN -> replanRequested = true
        }
    }

    @Suppress("unused")
    private val sprintHandler = handler<SprintEvent>(priority = CRITICAL_MODIFICATION) { event ->
        if (status != NavStatus.FOLLOWING) return@handler
        executor?.onSprint(event)
    }

    @Suppress("unused")
    private val worldChangeHandler = handler<WorldChangeEvent> {
        stop()
    }

    // -----------------------------------------------------------------------
    //  Tuning
    // -----------------------------------------------------------------------

    /** Slightly greedy by default: much faster searches for barely longer routes. */
    const val DEFAULT_HEURISTIC_WEIGHT = 1.3

    private const val MAX_ITERATIONS = 50_000

    /** Keep a search well under a tick's worth of wall clock even though it runs off-thread. */
    private const val SEARCH_TIMEOUT_NANOS = 200_000_000L

    private const val REPLAN_COOLDOWN = 5
    private const val FRONTIER_REPLAN_COOLDOWN = 20

    /** Replans that brought us no closer before the goal is declared unreachable. */
    private const val MAX_STALLED_REPLANS = 5

    /** Far more generous, because waiting for chunks is not failing. */
    private const val MAX_FRONTIER_WAITS = 60

    /** Ticks of improvement that count as real progress. */
    private const val PROGRESS_EPSILON = 0.5

    /** Ticks between checks while the block cache is still filling. */
    private const val CACHE_WAIT_COOLDOWN = 2

    /** Roughly five seconds of waiting before accepting that the cache is not going to fill. */
    private const val MAX_CACHE_WAITS = 50

    private const val CHUNK = 16
}
