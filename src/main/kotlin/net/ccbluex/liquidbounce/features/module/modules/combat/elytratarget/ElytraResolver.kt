/*
 * Elytra Resolver - Escape logic for elytra combat
 * Adapted from Elysium's ElytraResolver for LiquidBounce
 */
package net.ccbluex.liquidbounce.features.module.modules.combat.elytratarget

import net.ccbluex.liquidbounce.config.types.group.ToggleableValueGroup
import net.ccbluex.liquidbounce.event.EventListener
import net.ccbluex.liquidbounce.event.tickHandler
import net.ccbluex.liquidbounce.utils.client.Chronometer
import net.ccbluex.liquidbounce.utils.client.player
import net.ccbluex.liquidbounce.utils.inventory.Slots
import net.ccbluex.liquidbounce.utils.inventory.useHotbarSlotOrOffhand
import net.minecraft.world.item.Items
import net.minecraft.world.phys.BlockHitResult
import net.minecraft.world.phys.HitResult
import net.minecraft.world.phys.Vec3
import net.minecraft.world.level.ClipContext
import kotlin.math.abs

/**
 * Handles escape/resolver logic for elytra combat.
 * When triggered, finds the best escape direction and flies away.
 */
internal object ElytraResolver : ToggleableValueGroup(ModuleElytraTarget, "Resolver", false) {

    private val escapeDistance by float("EscapeDistance", 6.0f, 4.0f..8.0f, "blocks")
    private val autoFirework by boolean("AutoFirework", true)
    private val minHeight by float("MinHeight", 4.0f, 2.0f..10.0f, "blocks")

    private var escaping: Boolean = false
    private var escapePos: Vec3? = null
    private var escapeStartTime: Long = 0
    private var returnFireworkTicks: Int = -1
    private var lastEscapeDirection: Vec3? = null

    override val running: Boolean
        get() = super.running && ModuleElytraTarget.target != null

    /**
     * Triggers an escape when aura attacks
     */
    fun onAuraAttack() {
        if (!enabled || !player.isFallFlying) return

        val bestPos = calculateSmartEscape(player.position(), escapeDistance)
        if (bestPos != null) {
            escapePos = bestPos
            escaping = true
            escapeStartTime = System.currentTimeMillis()

            if (autoFirework) {
                useFirework()
            }
        }
    }

    @Suppress("unused")
    private val tickHandler = tickHandler {
        if (!player.isFallFlying) {
            escaping = false
            returnFireworkTicks = -1
            return@tickHandler
        }

        if (returnFireworkTicks > 0) {
            returnFireworkTicks--
        } else if (returnFireworkTicks == 0) {
            if (autoFirework) {
                useFirework()
            }
            returnFireworkTicks = -1
        }

        if (escaping && escapePos != null) {
            val dist = player.position().distanceTo(escapePos!!)
            if (dist < 2.0 || (System.currentTimeMillis() - escapeStartTime > 1000)) {
                escaping = false
                if (autoFirework) {
                    returnFireworkTicks = 2
                }
            }
        }
    }

    fun isEscaping(): Boolean {
        return enabled && escaping && escapePos != null && player.isFallFlying
    }

    fun getEscapePos(): Vec3? {
        return escapePos
    }

    private fun calculateSmartEscape(pPos: Vec3, d: Float): Vec3? {
        val playerLook = player.lookAngle
        val playerVelocity = player.deltaMovement

        val directions = generateSmartDirections(playerLook, playerVelocity)
        val validPoints = mutableListOf<EscapePoint>()

        for (dir in directions) {
            val target = pPos.add(dir.multiply(d.toDouble(), d.toDouble(), d.toDouble()))

            if (target.y < pPos.y + minHeight) {
                continue
            }

            val context = ClipContext(
                pPos, target,
                ClipContext.Block.COLLIDER,
                ClipContext.Fluid.NONE,
                player
            )

            val hit = player.level().clip(context)
            var actualDistance = d.toDouble()
            var finalPos = target

            if (hit.type != HitResult.Type.MISS) {
                val hitDist = hit.location.distanceTo(pPos)
                if (hitDist > 2.0) {
                    actualDistance = hitDist
                    finalPos = hit.location.add(dir.multiply(-1.0, -1.0, -1.0))
                } else {
                    continue
                }
            }

            val score = calculateEscapeScore(dir, playerLook, playerVelocity, actualDistance, finalPos)
            validPoints.add(EscapePoint(finalPos, actualDistance, score))
        }

        if (validPoints.isEmpty()) return null

        validPoints.sortByDescending { it.score }
        lastEscapeDirection = validPoints[0].pos.subtract(pPos).normalize()
        return validPoints[0].pos
    }

    private fun generateSmartDirections(playerLook: Vec3, velocity: Vec3): Array<Vec3> {
        val back = Vec3(-playerLook.x, 0.0, -playerLook.z).normalize()
        val right = Vec3(-playerLook.z, 0.0, playerLook.x).normalize()
        val left = right.multiply(-1.0, -1.0, -1.0)
        val up = Vec3(0.0, 1.0, 0.0)

        val dirs = mutableListOf<Vec3>()

        dirs.add(back.add(up).normalize())
        dirs.add(back.add(right).add(up).normalize())
        dirs.add(back.add(left).add(up).normalize())
        dirs.add(right.add(up).normalize())
        dirs.add(left.add(up).normalize())
        dirs.add(back.add(right.multiply(0.5, 0.5, 0.5)).add(up.multiply(1.5, 1.5, 1.5)).normalize())
        dirs.add(back.add(left.multiply(0.5, 0.5, 0.5)).add(up.multiply(1.5, 1.5, 1.5)).normalize())
        dirs.add(back.add(up.multiply(2.0, 2.0, 2.0)).normalize())
        dirs.add(right.add(up.multiply(1.5, 1.5, 1.5)).normalize())
        dirs.add(left.add(up.multiply(1.5, 1.5, 1.5)).normalize())
        dirs.add(
            back.multiply(0.7, 0.7, 0.7)
                .add(right.multiply(0.3, 0.3, 0.3))
                .add(up.multiply(1.2, 1.2, 1.2))
                .normalize()
        )
        dirs.add(
            back.multiply(0.7, 0.7, 0.7)
                .add(left.multiply(0.3, 0.3, 0.3))
                .add(up.multiply(1.2, 1.2, 1.2))
                .normalize()
        )
        dirs.add(
            back.multiply(0.5, 0.5, 0.5)
                .add(up.multiply(1.8, 1.8, 1.8))
                .normalize()
        )
        dirs.add(
            right.multiply(0.8, 0.8, 0.8)
                .add(up.multiply(1.3, 1.3, 1.3))
                .normalize()
        )
        dirs.add(
            left.multiply(0.8, 0.8, 0.8)
                .add(up.multiply(1.3, 1.3, 1.3))
                .normalize()
        )

        if (velocity.lengthSqr() > 0.01) {
            val perpendicular = Vec3(-velocity.z, 0.0, velocity.x).normalize()
            dirs.add(perpendicular.add(up).normalize())
            dirs.add(perpendicular.multiply(-1.0, -1.0, -1.0).add(up).normalize())
            dirs.add(perpendicular.add(up.multiply(1.5, 1.5, 1.5)).normalize())
            dirs.add(perpendicular.multiply(-1.0, -1.0, -1.0).add(up.multiply(1.5, 1.5, 1.5)).normalize())
        }

        return dirs.toTypedArray()
    }

    private fun calculateEscapeScore(
        direction: Vec3,
        playerLook: Vec3,
        velocity: Vec3,
        distance: Double,
        finalPos: Vec3
    ): Double {
        var score = 0.0

        val backwardBonus = -direction.dot(Vec3(playerLook.x, 0.0, playerLook.z).normalize())
        score += backwardBonus * 30.0

        score += direction.y * 25.0

        score += distance * 2.0

        if (velocity.lengthSqr() > 0.01) {
            val velNorm = velocity.normalize()
            val perpendicular = abs(direction.dot(Vec3(-velNorm.z, 0.0, velNorm.x)))
            score += perpendicular * 15.0
        }

        if (lastEscapeDirection != null) {
            val similarity = direction.dot(lastEscapeDirection!!)
            if (similarity > 0.7) {
                score -= 20.0
            }
        }

        val groundDistance = finalPos.y
        if (groundDistance < 10.0) {
            score -= (10.0 - groundDistance) * 5.0
        }

        return score
    }

    private fun useFirework() {
        Slots.OffhandWithHotbar.findSlot(Items.FIREWORK_ROCKET)?.let {
            useHotbarSlotOrOffhand(it, 0)
        }
    }

    fun onDisable() {
        escaping = false
        escapePos = null
        returnFireworkTicks = -1
        lastEscapeDirection = null
    }

    private data class EscapePoint(
        val pos: Vec3,
        val distance: Double,
        val score: Double
    )
}
