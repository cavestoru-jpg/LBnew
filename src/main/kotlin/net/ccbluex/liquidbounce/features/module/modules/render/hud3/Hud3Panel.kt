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
package net.ccbluex.liquidbounce.features.module.modules.render.hud3

import net.ccbluex.liquidbounce.config.types.group.ToggleableValueGroup
import net.ccbluex.liquidbounce.config.types.list.Tagged
import net.ccbluex.liquidbounce.event.EventListener
import net.ccbluex.liquidbounce.event.events.OverlayRenderEvent
import net.ccbluex.liquidbounce.utils.client.mc

/**
 * Where a panel sticks when the window is resized. The design's positions were authored on a
 * 1920x1080 frame (`<1:117>`); each panel states the nearest sensible anchor plus the design's own
 * offset in native pixels, so the layout still holds together at other resolutions.
 */
internal enum class Hud3Anchor(
    override val tag: String,
    /** Horizontal anchor fraction: 0 left, 0.5 centre, 1 right. */
    val fractionX: Float,
    /** Vertical anchor fraction: 0 top, 0.5 centre, 1 bottom. */
    val fractionY: Float,
) : Tagged {
    TOP_LEFT("TopLeft", 0f, 0f),
    TOP_CENTER("TopCenter", 0.5f, 0f),
    TOP_RIGHT("TopRight", 1f, 0f),
    CENTER("Center", 0.5f, 0.5f),
    BOTTOM_LEFT("BottomLeft", 0f, 1f),
    BOTTOM_CENTER("BottomCenter", 0.5f, 1f),
    BOTTOM_RIGHT("BottomRight", 1f, 1f),
}

/**
 * A gui coordinate pulled onto the physical pixel grid.
 *
 * One local unit here is one native screen pixel, so a card whose origin sits at a fractional gui
 * coordinate puts the 1.5 px rim and the 2 px progress bars halfway across two device pixels and
 * each of them renders as a pair of half-bright rows. The layout is correct either way; this is
 * the difference between it reading as crisp and as soft.
 */
internal fun snapToPixel(guiCoordinate: Float, guiScale: Float): Float =
    Math.round(guiCoordinate * guiScale) / guiScale

/**
 * Everything a panel needs to place itself for one frame.
 *
 * [x] / [y] are the card's top-left corner in gui units, [unit] is how many gui units one native
 * pixel is worth, and [density] is physical pixels per local unit — which is what the font atlas
 * and the antialiasing feather are sized from. [grow] is the appear animation's scale about the
 * card's own centre.
 */
@Suppress("LongParameterList")
internal class Hud3Frame(
    val x: Float,
    val y: Float,
    val unit: Float,
    val density: Float,
    val alpha: Float,
    val grow: Float,
    val width: Float,
    val height: Float,
) {
    /** Gui units per native pixel including the appear animation. */
    val guiUnit: Float get() = unit * grow

    /** Physical pixels per gui unit, recovered from the two scales the frame already carries. */
    val guiScale: Float get() = if (unit > 0f) density / unit else 1f

    /** [guiCoordinate] pulled onto the physical pixel grid; see [snapToPixel]. */
    fun snap(guiCoordinate: Float): Float = snapToPixel(guiCoordinate, guiScale)

    /** Maps a local (native-pixel) x to gui space, for out-of-pose draws. */
    fun guiX(localX: Float): Float = x + (width * 0.5f + (localX - width * 0.5f) * grow) * unit

    /** Maps a local (native-pixel) y to gui space, for out-of-pose draws. */
    fun guiY(localY: Float): Float = y + (height * 0.5f + (localY - height * 0.5f) * grow) * unit
}

/**
 * Dragging for the Hud3 panels, active only while a screen (chat or a container) is open.
 *
 * This is a separate object from `HudTestInput` on purpose: drag state is per-HUD, and a single
 * shared one would let a grab in one module move a panel of the other while both are enabled.
 * There are no clickable affordances in this design, so unlike HudTest there is no hit list.
 */
internal object Hud3Input {

    /** The panel currently being dragged, if any. */
    var dragging: Hud3Panel? = null
        private set

    /** Cursor offset inside the dragged panel, so it does not jump on grab. */
    var grabX = 0f
        private set
    var grabY = 0f
        private set

    /** Cursor position in gui units. */
    fun mouseX(): Float = (mc.mouseHandler.xpos() / mc.window.guiScale).toFloat()

    fun mouseY(): Float = (mc.mouseHandler.ypos() / mc.window.guiScale).toFloat()

    /** Grabs [panel] for dragging with the cursor at ([mouseX], [mouseY]) in gui units. */
    fun startDrag(panel: Hud3Panel, mouseX: Float, mouseY: Float) {
        dragging = panel
        grabX = mouseX - panel.guiLeft
        grabY = mouseY - panel.guiTop
    }

    /** Releases any active drag. */
    fun endDrag() {
        dragging = null
    }
}

/**
 * Base class of every Hud3 panel: the anchor + offset placement, the drag hit box and the
 * appear/disappear fade.
 *
 * Panels do **not** register event handlers of their own — [ModuleHud3] drives them in one render
 * pass so the stacking order is exact.
 *
 * [defaultOffsetX] / [defaultOffsetY] are the design's own coordinates inside `<1:117>`.
 */
internal abstract class Hud3Panel(
    parent: EventListener,
    name: String,
    defaultAnchor: Hud3Anchor,
    defaultOffsetX: Float,
    defaultOffsetY: Float,
) : ToggleableValueGroup(parent, name, true) {

    private val anchor by enumChoice("Anchor", defaultAnchor)
    private var offsetX by float("OffsetX", defaultOffsetX, -4000f..4000f)
    private var offsetY by float("OffsetY", defaultOffsetY, -4000f..4000f)

    /**
     * Default 2, not 1.
     *
     * One local unit is one **physical** pixel, and the design was authored in physical pixels on a
     * 1920x1080 frame — so at a scale of 1 the whole HUD comes out half the size of everything the
     * game draws at a gui scale of 2, and its 10 px labels bake a 10 px glyph atlas, which is where
     * the soft text came from. At 2 the pills match the rest of the interface and the atlas is baked
     * at 20 / 24 px.
     *
     * Everything a panel positions itself with — the anchor offsets, the gaps, the paddings — is in
     * the same local units, so the whole layout scales together and the design's arrangement is
     * preserved rather than pulled apart.
     */
    private val scale by float("Scale", 2f, 0.4f..4f)

    /** Gui-space hit box of the last rendered frame, and when it was last refreshed. */
    private var boundsX = 0f
    private var boundsY = 0f
    private var boundsWidth = 0f
    private var boundsHeight = 0f
    private var boundsAt = 0L

    /** 0 = fully faded out (and not drawn at all), 1 = fully present. */
    private var visibility = 0f

    /** Physical pixels per local unit of the last drawn frame. */
    val frameDensity: Float get() = scale

    /**
     * Draws the panel for this frame. Implementations bail out early when they have nothing to
     * show; [dt] is the frame time in seconds and is used for every animation.
     */
    abstract fun render(event: OverlayRenderEvent, dt: Float)

    /**
     * Advances the fade towards [present] and returns the eased alpha, or `0` when the panel is
     * fully hidden and should not be drawn at all.
     */
    protected fun fade(present: Boolean, dt: Float): Float {
        val step = dt * 1000f / Hud3Theme.FADE_MS
        visibility = (visibility + if (present) step else -step).coerceIn(0f, 1f)
        return Hud3Theme.easeOutCubic(visibility)
    }

    /**
     * Places a card of [width] x [height] native pixels for this frame: applies the drag, resolves
     * the anchor, clamps the card onto the screen and refreshes the hit box.
     *
     * [width] / [height] are the design's **fill box**. The pill rim is aligned OUTSIDE, so the
     * screen clamp keeps [Hud3Theme.RIM] of slack on every side — otherwise a panel pushed into a
     * corner would have its rim cut off, which reads as a flat edge on a rounded card.
     */
    protected fun frame(width: Float, height: Float, alpha: Float): Hud3Frame {
        val guiScale = mc.window.guiScale.toFloat().coerceAtLeast(1f)
        val unit = scale / guiScale
        val screenWidth = mc.window.guiScaledWidth.toFloat()
        val screenHeight = mc.window.guiScaledHeight.toFloat()
        val cardWidth = width * unit
        val cardHeight = height * unit
        val rim = Hud3Theme.RIM * unit

        val baseX = (screenWidth - cardWidth) * anchor.fractionX
        val baseY = (screenHeight - cardHeight) * anchor.fractionY

        val minX = rim
        val minY = rim
        val maxX = (screenWidth - cardWidth - rim).coerceAtLeast(minX)
        val maxY = (screenHeight - cardHeight - rim).coerceAtLeast(minY)
        if (Hud3Input.dragging === this) {
            // The offset is stored already clamped, so a drag past the edge does not build up a
            // hidden overshoot the cursor would then have to travel back through
            offsetX = ((Hud3Input.mouseX() - Hud3Input.grabX).coerceIn(minX, maxX) - baseX) / unit
            offsetY = ((Hud3Input.mouseY() - Hud3Input.grabY).coerceIn(minY, maxY) - baseY) / unit
        }

        val x = snapToPixel((baseX + offsetX * unit).coerceIn(minX, maxX), guiScale)
        val y = snapToPixel((baseY + offsetY * unit).coerceIn(minY, maxY), guiScale)

        boundsX = x
        boundsY = y
        boundsWidth = cardWidth
        boundsHeight = cardHeight
        boundsAt = System.currentTimeMillis()

        return Hud3Frame(
            x = x,
            y = y,
            unit = unit,
            density = scale,
            alpha = alpha,
            grow = APPEAR_SCALE + (1f - APPEAR_SCALE) * alpha,
            width = width,
            height = height,
        )
    }

    /** Whether the gui-space point is inside the panel's freshly drawn card. */
    fun containsGui(mouseX: Float, mouseY: Float): Boolean =
        System.currentTimeMillis() - boundsAt < BOUNDS_TTL_MS &&
            mouseX >= boundsX && mouseX <= boundsX + boundsWidth &&
            mouseY >= boundsY && mouseY <= boundsY + boundsHeight

    /** Gui-space left edge of the last drawn card. */
    val guiLeft: Float get() = boundsX

    /** Gui-space top edge of the last drawn card. */
    val guiTop: Float get() = boundsY

    private companion object {
        /** A hit box goes stale when the panel stops drawing, so it cannot be grabbed blindly. */
        const val BOUNDS_TTL_MS = 500L

        /** How small a card starts before it grows into place. */
        const val APPEAR_SCALE = 0.94f
    }
}
