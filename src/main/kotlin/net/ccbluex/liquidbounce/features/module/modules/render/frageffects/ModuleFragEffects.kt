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
package net.ccbluex.liquidbounce.features.module.modules.render.frageffects

import it.unimi.dsi.fastutil.objects.Object2LongOpenHashMap
import net.ccbluex.liquidbounce.LiquidBounce
import net.ccbluex.liquidbounce.config.types.group.ToggleableValueGroup
import net.ccbluex.liquidbounce.event.events.AttackEntityEvent
import net.ccbluex.liquidbounce.event.events.GameTickEvent
import net.ccbluex.liquidbounce.event.events.OverlayRenderEvent
import net.ccbluex.liquidbounce.event.events.PacketEvent
import net.ccbluex.liquidbounce.event.events.WorldChangeEvent
import net.ccbluex.liquidbounce.event.events.WorldEntityRemoveEvent
import net.ccbluex.liquidbounce.event.events.WorldRenderEvent
import net.ccbluex.liquidbounce.event.handler
import net.ccbluex.liquidbounce.features.module.ClientModule
import net.ccbluex.liquidbounce.features.module.ModuleCategories
import net.ccbluex.liquidbounce.render.ClientRenderPipelines
import net.ccbluex.liquidbounce.render.drawQuad
import net.ccbluex.liquidbounce.render.drawTexQuad
import net.ccbluex.liquidbounce.render.engine.type.Color4b
import net.ccbluex.liquidbounce.render.renderEnvironmentForWorld
import net.ccbluex.liquidbounce.utils.aiming.RotationManager
import net.ccbluex.liquidbounce.utils.aiming.RotationsValueGroup
import net.ccbluex.liquidbounce.utils.aiming.data.Rotation
import net.ccbluex.liquidbounce.utils.kotlin.Priority
import net.ccbluex.liquidbounce.utils.render.asTexture
import net.ccbluex.liquidbounce.utils.render.readNativeImage
import net.ccbluex.liquidbounce.utils.render.textureSetup
import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.client.resources.sounds.SimpleSoundInstance
import net.minecraft.network.protocol.game.ClientboundEntityEventPacket
import net.minecraft.sounds.SoundEvent
import net.minecraft.world.entity.Entity
import net.minecraft.world.entity.EntityEvent
import net.minecraft.world.entity.LivingEntity
import net.minecraft.world.entity.player.Player
import net.minecraft.world.phys.Vec3
import java.util.UUID
import java.util.concurrent.ConcurrentLinkedQueue
import kotlin.math.min
import kotlin.random.Random

/**
 * FragEffects
 *
 * A kill confirmation: the screen flashes, a red vignette slams in, the world desaturates and the
 * body bursts into a ring of debris. Popping a totem plays a quieter, orange-tinted variant.
 *
 * Ported from the veganew client. Two things could not come across as-is:
 *
 * - The original forced the game timer to 0.12 on a frag for a slow-motion punch. There is no
 *   render-only timer in Minecraft — the timer scales `deltaTicks`, which decides how many game
 *   ticks run and therefore how often movement packets are sent. Instead the effect keeps its own
 *   clock, and [HitStop] dilates only that: the flash, vignette and debris slow down, the world does
 *   not, and nothing reaches the server.
 * - It loaded the vanilla `desaturate.json` / `blobs2.json` post-effects, which no longer ship with
 *   the game. [FragEffectsShader] replaces them with a client shader.
 */
@Suppress("TooManyFunctions")
object ModuleFragEffects : ClientModule("FragEffects", ModuleCategories.RENDER) {

    /** Window in which an entity's removal still counts as our kill. */
    private const val ATTACK_TTL_TICKS = 40L

    private val playersOnly by boolean("PlayersOnly", true)
    private val totemEffects by boolean("TotemEffects", true)

    private object Flash : ToggleableValueGroup(this, "Flash", true) {
        val strength by float("Strength", 0.6f, 0f..1f)
    }

    private object Vignette : ToggleableValueGroup(this, "Vignette", true) {
        val strength by float("Strength", 1f, 0f..1f)
    }

    private object Particles : ToggleableValueGroup(this, "Particles", true) {
        /**
         * The original spawned ~7500 particles per frag. That is one mesh either way, but it is
         * rebuilt every frame, so the default is scaled down and left to taste.
         */
        val density by float("Density", 0.35f, 0.05f..1f)
        val darkColor by color("DarkColor", Color4b(0, 0, 0, 255))
        val brightColor by color("BrightColor", Color4b(255, 255, 255, 255))
        val totemColor by color("TotemColor", Color4b(255, 155, 70, 255))
    }

    private object Desaturate : ToggleableValueGroup(this, "Desaturate", true) {
        val strength by float("Strength", 1f, 0f..1f)
    }

    private object FovPunch : ToggleableValueGroup(this, "FovPunch", true) {
        val strength by float("Strength", 0.18f, 0f..1f)
    }

    /**
     * Stretches this module's own clock right after a frag, so the effect reads as a hit-stop.
     * Purely visual — see the class docs.
     */
    private object HitStop : ToggleableValueGroup(this, "HitStop", true) {
        val scale by float("Scale", 0.35f, 0.05f..1f)
        val duration by int("Duration", 160, 0..600, "ms")
    }

    private object Sounds : ToggleableValueGroup(this, "Sounds", true) {
        val volume by float("Volume", 0.55f, 0f..1f)
    }

    /**
     * Turns the view towards whatever just died. Off by default: unlike everything else here this
     * moves the real rotation, so it goes out in movement packets.
     */
    private val flickToVictim by boolean("FlickToVictim", false)

    private val rotations = tree(RotationsValueGroup(this))

    init {
        tree(Flash)
        tree(Vignette)
        tree(Particles)
        tree(Desaturate)
        tree(FovPunch)
        tree(HitStop)
        tree(Sounds)
    }

    private val vignetteTexture by lazy(LazyThreadSafetyMode.NONE) {
        LiquidBounce.resource("textures/frageffects/vignette.png")
            .readNativeImage().asTexture { "FragEffects Vignette" }
    }

    // -- Animation state -------------------------------------------------------------------------

    /**
     * A one-shot envelope: a fast attack from a non-zero starting point, then a slower release.
     * The original drove these by adding a fixed step every frame, which made the effect run at the
     * framerate; here the phases are wall-clock so a 30 fps and a 240 fps client see the same thing.
     */
    private class Envelope(
        private val attackMs: Float,
        private val releaseMs: Float,
        private val attackFrom: Float,
    ) {
        private var startedAt = Float.NEGATIVE_INFINITY

        /** Set once the attack finishes, so the peak can be reacted to exactly once. */
        var peaked: Boolean = false
            private set

        fun trigger(now: Float) {
            startedAt = now
            peaked = false
        }

        fun reset() {
            startedAt = Float.NEGATIVE_INFINITY
            peaked = false
        }

        /** True while the envelope is still climbing towards 1. */
        fun isRising(now: Float): Boolean = now - startedAt < attackMs

        fun value(now: Float): Float {
            val elapsed = now - startedAt
            if (elapsed < 0f) {
                return 0f
            }

            if (elapsed < attackMs) {
                return attackFrom + (1f - attackFrom) * (elapsed / attackMs)
            }

            peaked = true
            val released = (elapsed - attackMs) / releaseMs
            return (1f - released).coerceAtLeast(0f)
        }
    }

    private val strike = Envelope(attackMs = 135f, releaseMs = 480f, attackFrom = 0.5f)
    private val totem = Envelope(attackMs = 150f, releaseMs = 620f, attackFrom = 0.1f)

    private val particles = FragParticles(capacity = MAX_PARTICLES)
    private val random = Random(0x5EED)

    /** Dilated effect time in ms. Everything the module animates is measured against this. */
    private var effectClock = 0f
    private var lastFrameNanos = 0L
    private var hitStopUntilRealMs = 0L

    /** Guards [onStrikePeak] so the follow-up burst fires once per frag, not once per frame. */
    private var strikeHandled = true

    /** Position of the most recent victim, used for the burst and the optional flick. */
    private var lastVictimPos: Vec3? = null
    private var flickUntilRealMs = 0L

    /** UUID -> tick after which a removal no longer counts as our kill. */
    private val attackedEntities = Object2LongOpenHashMap<UUID>().apply { defaultReturnValue(-1L) }

    private val pendingTotemPops = ConcurrentLinkedQueue<ClientboundEntityEventPacket>()

    // -- Detection -------------------------------------------------------------------------------

    @Suppress("unused")
    private val attackHandler = handler<AttackEntityEvent> { event ->
        attackedEntities.put(event.entity.uuid, player.tickCount.toLong() + ATTACK_TTL_TICKS)
    }

    @Suppress("unused")
    private val entityRemoveHandler = handler<WorldEntityRemoveEvent> { event ->
        if (event.reason != Entity.RemovalReason.KILLED) {
            return@handler
        }

        val entity = event.entity
        val expireAt = attackedEntities.removeLong(entity.uuid)
        if (expireAt < 0L || expireAt < player.tickCount.toLong()) {
            return@handler
        }

        if (playersOnly && entity !is Player) {
            return@handler
        }

        onFrag(entity)
    }

    @Suppress("unused")
    private val packetHandler = handler<PacketEvent> { event ->
        val packet = event.packet as? ClientboundEntityEventPacket ?: return@handler

        if (totemEffects && packet.eventId == EntityEvent.PROTECTED_FROM_DEATH) {
            pendingTotemPops += packet
        }
    }

    @Suppress("unused")
    private val tickHandler = handler<GameTickEvent> {
        while (true) {
            val packet = pendingTotemPops.poll() ?: break
            val level = mc.level ?: continue
            val victim = packet.getEntity(level) as? LivingEntity ?: continue

            // Only pops we caused are interesting; a pop across the map is noise.
            if (attackedEntities.getLong(victim.uuid) >= player.tickCount.toLong()) {
                onTotemPop(victim)
            }
        }

        // Forget attacks that aged out, otherwise the map grows for the whole session.
        val now = player.tickCount.toLong()
        attackedEntities.object2LongEntrySet().removeIf { it.longValue < now }
    }

    private fun onFrag(entity: Entity) {
        strike.trigger(effectClock)
        strikeHandled = false
        lastVictimPos = entity.position().add(0.0, entity.bbHeight * 0.5, 0.0)

        beginHitStop()
        beginFlick()
        playSound(FragEffectsSounds.strike, Sounds.volume)

        // Two overlapping bursts: a dense short-lived shell and a sparser lingering one.
        spawnBurst(2400, 150f)
        spawnBurst(3600, 450f)
    }

    private fun onTotemPop(entity: LivingEntity) {
        totem.trigger(effectClock)
        lastVictimPos = entity.position().add(0.0, entity.bbHeight * 0.5, 0.0)

        beginFlick()
        playSound(FragEffectsSounds.totem, Sounds.volume * TOTEM_VOLUME_RATIO)

        spawnBurst(800, 900f)
        spawnBurst(250, 3500f)
    }

    /** The second, wider wave the original threw once the flash reached its peak. */
    private fun onStrikePeak() {
        spawnBurst(360, 2400f)
        spawnBurst(1200, 300f)
    }

    private fun spawnBurst(count: Int, lifetimeMs: Float) {
        if (!Particles.enabled) {
            return
        }

        val center = lastVictimPos ?: return
        val scaled = (count * Particles.density).toInt()

        particles.spawnRing(
            center = center,
            count = scaled,
            lifetimeMs = lifetimeMs,
            now = effectClock,
            // The ring starts wider while a totem is flaring, which is what pushes that burst out.
            startDistance = 0.5f + totem.value(effectClock),
            random = random::nextFloat,
        )
    }

    private fun beginHitStop() {
        if (HitStop.enabled) {
            hitStopUntilRealMs = System.currentTimeMillis() + HitStop.duration
        }
    }

    private fun beginFlick() {
        if (flickToVictim) {
            flickUntilRealMs = System.currentTimeMillis() + FLICK_DURATION_MS
        }
    }

    private fun playSound(sound: SoundEvent?, volume: Float) {
        if (sound != null && Sounds.enabled && volume > 0f) {
            mc.soundManager.play(SimpleSoundInstance.forUI(sound, 1f, volume))
        }
    }

    // -- Rotation --------------------------------------------------------------------------------

    @Suppress("unused")
    private val flickHandler = handler<GameTickEvent> {
        if (!flickToVictim || System.currentTimeMillis() > flickUntilRealMs) {
            return@handler
        }

        val victim = lastVictimPos ?: return@handler

        RotationManager.setRotationTarget(
            Rotation.lookingAt(victim, player.eyePosition),
            considerInventory = false,
            valueGroup = rotations,
            // Deliberately the lowest priority: a cosmetic flourish must never outrank the aura or
            // the crystal placer fighting for the same rotation.
            priority = Priority.NOT_IMPORTANT,
            provider = this,
        )
    }

    // -- Clock -----------------------------------------------------------------------------------

    /**
     * Advances the effect clock. Called from the overlay pass, which runs once per frame whether or
     * not there is anything to draw.
     */
    private fun advanceClock() {
        val now = System.nanoTime()
        val previous = lastFrameNanos
        lastFrameNanos = now

        if (previous == 0L) {
            return
        }

        val realDeltaMs = ((now - previous) / 1_000_000.0).toFloat().coerceIn(0f, MAX_FRAME_DELTA_MS)
        val dilation = if (HitStop.enabled && System.currentTimeMillis() < hitStopUntilRealMs) {
            HitStop.scale
        } else {
            1f
        }

        effectClock += realDeltaMs * dilation

        // A float loses sub-millisecond resolution after a few hours of uptime, which would make the
        // envelopes step instead of ramp. Rebasing is safe only while nothing holds a timestamp.
        if (effectClock > CLOCK_REBASE_MS &&
            particles.isEmpty &&
            strike.value(effectClock) <= 0f &&
            totem.value(effectClock) <= 0f
        ) {
            effectClock = 0f
            strike.reset()
            totem.reset()
        }
    }

    // -- Rendering -------------------------------------------------------------------------------

    @Suppress("unused")
    private val overlayHandler = handler<OverlayRenderEvent> { event ->
        advanceClock()

        val strikeValue = strike.value(effectClock)
        if (!strikeHandled && strike.peaked) {
            strikeHandled = true
            onStrikePeak()
        }

        if (strikeValue <= 0.004f) {
            return@handler
        }

        val width = mc.window.guiScaledWidth.toFloat()
        val height = mc.window.guiScaledHeight.toFloat()

        with(event.context) {
            if (Flash.enabled && strike.isRising(effectClock)) {
                // Peaks halfway through the attack and is gone by the time it ends.
                val flashAlpha = wave((strikeValue - 0.5f).coerceAtLeast(0f) * 2f) * Flash.strength
                if (flashAlpha > 0.004f) {
                    drawQuad(
                        0f, 0f, width, height,
                        fillColor = Color4b.WHITE.with(a = (255f * flashAlpha).toInt().coerceIn(0, 255)),
                    )
                }
            }

            if (Vignette.enabled) {
                drawVignette(width, height, strikeValue * Vignette.strength)
            }
        }
    }

    /**
     * The vignette starts oversized and zooms in as it saturates from white to red, so the frame
     * appears to close in on the kill.
     */
    private fun GuiGraphicsExtractor.drawVignette(
        width: Float,
        height: Float,
        progress: Float,
    ) {
        if (progress <= 0.004f) {
            return
        }

        val inverse = 1f - progress
        val overshootX = width * 0.5f * inverse * inverse
        val overshootY = height * 0.5f * inverse * inverse

        val tint = (255f * (1f - progress / VIGNETTE_DESATURATION)).toInt().coerceIn(0, 255)
        val alpha = (VIGNETTE_PEAK_ALPHA * progress).toInt().coerceIn(0, 255)

        drawTexQuad(
            vignetteTexture.textureSetup,
            -overshootX, -overshootY, width + overshootX, height + overshootY,
            argb = Color4b(255, tint, tint, alpha).argb,
            pipeline = ClientRenderPipelines.GUI.TexQuadAdditiveNoCull,
        )
    }

    @Suppress("unused")
    private val worldRenderHandler = handler<WorldRenderEvent> { event ->
        if (!Particles.enabled || particles.isEmpty) {
            return@handler
        }

        particles.prune(effectClock)
        if (particles.isEmpty) {
            return@handler
        }

        val totemValue = totem.value(effectClock)
        val brightColor = Particles.brightColor
            .interpolateTo(Particles.totemColor, min(totemValue * TOTEM_TINT_SHARPNESS, 1f).toDouble())

        renderEnvironmentForWorld(event.matrixStack) {
            particles.render(
                env = this,
                now = effectClock,
                globalAlpha = 1f,
                darkColor = Particles.darkColor,
                brightColor = brightColor,
                // The cloud shatters into a mesh once the flash is past its peak, exactly as the
                // original's switch from GL_POINTS to GL_TRIANGLES did.
                web = !strike.isRising(effectClock),
            )
        }
    }

    // -- Hooks -----------------------------------------------------------------------------------

    /**
     * Multiplier applied to the camera FOV, called from `MixinCamera`.
     * Returns [original] untouched when the module is off or idle.
     */
    @JvmStatic
    fun applyFovPunch(original: Float): Float {
        if (!running || !FovPunch.enabled) {
            return original
        }

        val punch = strike.value(effectClock) + quadInOut(totem.value(effectClock)) / 6f
        return original * (1f + punch.coerceIn(0f, 1f) * FovPunch.strength)
    }

    /** Desaturation strength for [FragEffectsShader], 0 when nothing is happening. */
    @JvmStatic
    fun desaturationStrength(): Float {
        if (!running || !Desaturate.enabled) {
            return 0f
        }

        val strikeValue = strike.value(effectClock)
        val totemValue = totem.value(effectClock)

        // The original only enabled the post-effect past the halfway point of the flash; below that
        // the screen is already washed out by the flash itself.
        val fromStrike = ((strikeValue - 0.5f) * 2f).coerceAtLeast(0f)
        return (fromStrike + totemValue * TOTEM_DESATURATION_RATIO).coerceIn(0f, 1f) * Desaturate.strength
    }

    // -- Lifecycle -------------------------------------------------------------------------------

    @Suppress("unused")
    private val worldChangeHandler = handler<WorldChangeEvent> {
        reset()
    }

    override fun onDisabled() {
        reset()
        super.onDisabled()
    }

    private fun reset() {
        attackedEntities.clear()
        pendingTotemPops.clear()
        particles.clear()
        strike.reset()
        totem.reset()
        strikeHandled = true
        lastVictimPos = null
        hitStopUntilRealMs = 0L
        flickUntilRealMs = 0L
        lastFrameNanos = 0L
    }

    // -- Math ------------------------------------------------------------------------------------

    private fun quadInOut(x: Float): Float = 2f * (1f - x) * x * x + x * x

    /** 0 -> 1 -> 0 across [0, 1], eased at both ends. */
    private fun wave(x: Float): Float {
        val clamped = x.coerceIn(0f, 1f)
        return quadInOut(if (clamped > 0.5f) (1f - clamped) * 2f else clamped * 2f)
    }

    private const val MAX_PARTICLES = 12000
    private const val MAX_FRAME_DELTA_MS = 100f
    private const val CLOCK_REBASE_MS = 600_000f
    private const val FLICK_DURATION_MS = 350L
    private const val TOTEM_VOLUME_RATIO = 0.55f
    private const val TOTEM_TINT_SHARPNESS = 18f
    private const val TOTEM_DESATURATION_RATIO = 0.6f
    private const val VIGNETTE_PEAK_ALPHA = 190f
    private const val VIGNETTE_DESATURATION = 1.25f

}
