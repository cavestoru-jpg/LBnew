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
package net.ccbluex.liquidbounce.features.module.modules.render.clickgui

import com.mojang.blaze3d.platform.InputConstants
import com.mojang.blaze3d.systems.RenderSystem
import com.mojang.blaze3d.textures.FilterMode
import net.ccbluex.liquidbounce.LiquidBounce
import net.ccbluex.liquidbounce.config.types.BindValue
import net.ccbluex.liquidbounce.config.types.RangedValue
import net.ccbluex.liquidbounce.config.types.Value
import net.ccbluex.liquidbounce.config.types.ValueType
import net.ccbluex.liquidbounce.config.types.group.ModeValueGroup
import net.ccbluex.liquidbounce.config.types.group.ToggleableValueGroup
import net.ccbluex.liquidbounce.config.types.group.ValueGroup
import net.ccbluex.liquidbounce.config.types.list.ChoiceListValue
import net.ccbluex.liquidbounce.config.types.list.MultiChoiceListValue
import net.ccbluex.liquidbounce.config.types.list.Tagged
import net.ccbluex.liquidbounce.features.module.ClientModule
import net.ccbluex.liquidbounce.features.module.ModuleCategories
import net.ccbluex.liquidbounce.features.module.ModuleCategory
import net.ccbluex.liquidbounce.features.module.ModuleManager
import net.ccbluex.liquidbounce.features.module.modules.render.WatermarkFont
import net.ccbluex.liquidbounce.render.drawCircle
import net.ccbluex.liquidbounce.render.drawCustomElement
import net.ccbluex.liquidbounce.render.drawQuad
import net.ccbluex.liquidbounce.render.drawRoundedRect
import net.ccbluex.liquidbounce.render.drawSweepRoundedRect
import net.ccbluex.liquidbounce.render.drawTexQuad
import net.ccbluex.liquidbounce.render.drawTriangle
import net.ccbluex.liquidbounce.render.getBoundsXYWH
import net.ccbluex.liquidbounce.render.engine.type.Color4b
import net.ccbluex.liquidbounce.utils.client.logger
import net.ccbluex.liquidbounce.utils.client.mc
import net.ccbluex.liquidbounce.utils.input.InputBind
import net.ccbluex.liquidbounce.utils.render.asTexture
import net.ccbluex.liquidbounce.utils.render.readNativeImage
import net.ccbluex.liquidbounce.utils.text.asPlainText
import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.client.gui.navigation.ScreenRectangle
import net.minecraft.client.gui.render.TextureSetup
import net.minecraft.client.gui.screens.Screen
import net.minecraft.client.input.CharacterEvent
import net.minecraft.client.input.KeyEvent
import net.minecraft.client.input.MouseButtonEvent
import net.minecraft.util.ARGB
import org.lwjgl.glfw.GLFW
import java.awt.Color
import java.util.Collections
import java.util.IdentityHashMap
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.roundToInt

/**
 * Native (OpenGL, no browser) ClickGUI in the "Leet" design language.
 *
 * Layout: a dedicated logo slot in the top-left corner, a header row (category name +
 * search) to its right, one continuous vertical category strip below the logo, and two
 * fixed columns of module cards (a module never changes its column when expanding).
 *
 * Enabled modules are shown with a lighter card instead of a checkbox. Nested setting
 * groups live in subtle rounded containers without shifting the text X axis. Single-choice
 * settings collapse into a small field and expand with RMB. Colors get a full HSV+alpha
 * picker. The GUI animates on open/close and when expanding/collapsing a card.
 *
 * Text uses the bundled Inter faces ([WatermarkFont.BRAND]/[WatermarkFont.TEXT]) drawn
 * 1:1 device-pixel-snapped. Ctrl+wheel zoom keeps text crisp because the zoom translation
 * is snapped to the device pixel grid (glyph quads then land exactly on device pixels).
 *
 * A virtual, UNREGISTERED "gui" category is pinned to the bottom of the category rail; its
 * content pane hosts settings of the native GUI itself (see [LeetClickGuiSettings], e.g. the
 * per-category Solar icon style). Being unregistered, it never leaks into the browser GUI.
 * Pane settings render as compact full-width cards in the module-card design language
 * (see [guiSettingCard]): the icon-style rows pair a lavender live icon + dimmed category
 * name with a fixed-width style dropdown whose option list previews every style's icon.
 */
class LeetClickGuiScreen : Screen("ClickGUI".asPlainText()) {

    // - Theme -
    private object Theme {
        val overlayRgb = intArrayOf(11, 11, 13)
        val backdrop = Color4b(15, 15, 18, 252)
        val backdropBorder = Color4b(28, 28, 34, 255)
        val card = Color4b(19, 19, 22, 255)
        val cardHover = Color4b(22, 22, 26, 255)
        val cardOpen = Color4b(23, 23, 28, 255)
        val cardOpenHover = Color4b(26, 26, 32, 255)
        val cardEnabled = Color4b(27, 27, 33, 255)
        val cardEnabledHover = Color4b(30, 30, 37, 255)
        val cardEnabledOpen = Color4b(32, 32, 40, 255)
        val cardEnabledOpenHover = Color4b(35, 35, 44, 255)
        val group = Color4b(22, 22, 26, 255)
        val groupHead = Color4b(25, 25, 30, 255)
        val stripActive = Color4b(30, 30, 37, 255)
        val rowBorder = Color4b(31, 31, 38, 255)
        val field = Color4b(16, 16, 19, 255)
        val badge = Color4b(30, 30, 36, 255)
        val track = Color4b(38, 38, 46, 255)
        val listBg = Color4b(22, 22, 27, 255)
        val listActive = Color4b(31, 31, 40, 255)

        val lav = Color4b(168, 163, 245, 255)
        val lavDark = Color4b(27, 27, 42, 255)
        val knob = Color4b(214, 212, 250, 255)

        val white = Color4b(236, 236, 241, 255)
        val desc = Color4b(143, 143, 151, 255)
        val dim = Color4b(98, 98, 107, 255)
    }

    // - Layout constants (gui units) -
    private companion object {
        const val WINDOW_W = 640f
        const val WINDOW_H = 340f
        const val RAIL = 30f
        const val RAIL_RADIUS = 8f
        const val RAIL_CELL = 30f
        const val GAP = 7f
        const val HEADER_H = 30f
        const val SEARCH_W = 130f
        const val CARD_RADIUS = 5f
        const val CARD_PAD = 10f
        const val COL_GAP = 8f
        const val CTRL_W = 110f

        /** Virtual GUI pane: compact setting-card metrics and the FIXED dropdown field width. */
        const val GUI_ROW_H = 20f
        const val GUI_PAD = 6f
        const val GUI_ROW_GAP = 4f
        const val GUI_FIELD_W = 104f

        const val FONT_TITLE = 10.5f
        const val FONT_SEARCH = 7.5f
        const val FONT_NAME = 8.5f
        const val FONT_DESC = 7f
        const val FONT_SET = 7.5f
        const val FONT_CTRL = 7f

        // One timing for every animation (GUI open/close, module expand/collapse)
        const val OPEN_MS = 200f
        const val CLOSE_MS = 200f
        const val EXPAND_SEC = 0.2f
        const val COLLAPSE_SEC = 0.2f

        // Widget animation timings (ALL eased with easeInOutCubic): height reveals
        // 150-200 ms, micro-interactions (hover, checkbox, borders, icons) 100-150 ms
        const val REVEAL_SEC = 0.15f    // dropdown open/close
        const val PICKER_SEC = 0.18f    // color picker open/close
        const val GROUP_SEC = 0.15f     // ToggleableValueGroup box reveal
        const val CHECK_SEC = 0.12f     // checkbox toggle
        const val PICK_SEC = 0.12f      // multi-choice selection feedback
        const val HOVER_SEC = 0.10f     // dropdown item hover
        const val CAT_ICON_SEC = 0.12f  // category icon color + cell highlight
        const val FOCUS_SEC = 0.12f     // search focus border
        const val BIND_SEC = 0.12f      // bind-capture badge
        const val COLOR_LERP_MS = 150f  // resolved-color watcher (card fill, name/desc text)
        const val INTRO_MS = 150f       // category switch content intro
        const val SCROLL_TAU = 0.03f    // smooth scroll time constant (~150 ms settle)

        /** One uniform vertical gap: between settings, above/below setting blocks, etc. */
        const val SET_GAP = 6f

        val CATEGORY_DESC = mapOf(
            "Combat" to "Advanced modules for total battlefield control.",
            "Player" to "Automation for the player itself.",
            "Movement" to "Modules that enhance the way you move.",
            "Render" to "See more than everyone else.",
            "World" to "Interact with the world around you.",
            "Misc" to "Everything that fits nowhere else.",
            "Exploit" to "Abuse server-side quirks and bugs.",
            "Fun" to "Just for fun.",
            "gui" to "Native GUI settings.",
        )

        /**
         * Virtual category pinned to the bottom of the rail: the native GUI's own settings.
         * Deliberately UNREGISTERED (not in [ModuleCategories.entries]) - the browser GUI
         * only learns categories from module serialization, so this sentinel can never
         * appear there.
         */
        val GUI_CATEGORY = ModuleCategory("gui")

        // UI state persisted between openings (in-memory)
        var selectedCategory: ModuleCategory = ModuleCategories.COMBAT
        val expandedModules = mutableSetOf<String>()
        val expandProgress = HashMap<String, Float>()
        // keyed by Value identity for module settings, by stable row-key strings for the
        // virtual GUI pane (it has no owning Value objects)
        val openDropdowns: MutableSet<Any> = Collections.newSetFromMap(IdentityHashMap())
        val openPickers: MutableSet<Value<*>> = Collections.newSetFromMap(IdentityHashMap())
        val pickerState = IdentityHashMap<Value<*>, FloatArray>()
        var scrollY = 0f
        var searchQuery = ""
        var searchFocused = false
        var uiScale = 1f

        // - Persistent animation state (advanced ONCE per frame, never in measure/draw) -
        val dropdownProgress = IdentityHashMap<Any, Float>()
        val pickerProgress = IdentityHashMap<Value<*>, Float>()
        val groupProgress = IdentityHashMap<Value<*>, Float>()
        val checkboxProgress = IdentityHashMap<Value<*>, Float>()
        val listHoverProgress = HashMap<String, Float>()   // key: "identityHash(value):tag"
        val listPickProgress = HashMap<String, Float>()    // key: "identityHash(value):tag"
        val categoryIconProgress = HashMap<ModuleCategory, Float>()
        val colorLerps = HashMap<String, ColorLerp>()      // resolved-color watchers
        var searchFocusT = 0f
        var bindCaptureT = 0f
        var scrollTarget = 0f
        var categorySwitchedAt = 0L
    }

    /** Resolved-color watcher state: lerps from the on-screen color to the new target. */
    private class ColorLerp(var from: Color4b, var to: Color4b, var startMs: Long)

    /**
     * Solar icon set (CC BY 4.0, 480 Design) rasterized to white 64px PNGs at build time.
     * Loaded lazily as GPU textures; tinted at draw time via vertex color.
     */
    private object Icons {
        private val setups = HashMap<String, TextureSetup?>()

        /** Resource-existence probe results, kept SEPARATE from [setups] (which negative-caches permanently). */
        private val existence = HashMap<String, Boolean>()

        fun get(name: String): TextureSetup? {
            if (name in setups) return setups[name]
            val setup = try {
                val image = LiquidBounce.resource("textures/clickgui/$name.png").readNativeImage()
                val texture = image.asTexture { "LeetClickGui-$name" }
                TextureSetup.singleTexture(
                    texture.textureView,
                    RenderSystem.getSamplerCache().getClampToEdge(FilterMode.LINEAR),
                )
            } catch (e: Throwable) {
                logger.error("LeetClickGui: failed to load icon $name", e)
                null
            }
            setups[name] = setup
            return setup
        }

        /**
         * Whether `textures/clickgui/$name.png` exists on the classpath. Probed once per
         * name via the same resource lookup as [get] and cached separately, so a missing
         * styled variant never poisons the texture cache with a load attempt.
         */
        fun has(name: String): Boolean = existence.getOrPut(name) {
            runCatching { LiquidBounce.resource("textures/clickgui/$name.png").close() }.isSuccess
        }
    }

    /**
     * Icon name for [assetTag] (e.g. "combat", "settings") honoring the per-category style
     * chosen under [styleKey] in [LeetClickGuiSettings]: `<assetTag>/<style>` when that file
     * exists, the flat `<assetTag>` (bold) otherwise.
     */
    private fun styledIconName(assetTag: String, styleKey: String): String =
        styledIconNameFor(assetTag, LeetClickGuiSettings.styleFor(styleKey))

    /** Icon name for [assetTag] in a specific [styleId] (flat `<assetTag>` fallback). */
    private fun styledIconNameFor(assetTag: String, styleId: String): String {
        val styled = "$assetTag/$styleId"
        return if (Icons.has(styled)) styled else assetTag
    }

    private fun drawIcon(ctx: GuiGraphicsExtractor, name: String, cx: Float, cy: Float, size: Float, color: Color4b) {
        val setup = Icons.get(name) ?: return
        val half = size / 2f
        ctx.drawTexQuad(setup, cx - half, cy - half, cx + half, cy + half, argb = color.argb)
    }

    // - Fonts (crisp Inter, device-pixel-snapped) -
    private val dpr: Float get() = mc.window.guiScale.toFloat()

    private val density: Float get() = dpr * uiScale

    private fun textWidth(font: WatermarkFont, text: String, px: Float): Float = font.width(text, px, density)

    private fun lineHeight(font: WatermarkFont, px: Float): Float = font.lineHeight(px, density)

    private fun drawText(
        ctx: GuiGraphicsExtractor, font: WatermarkFont,
        text: String, x: Float, y: Float, px: Float, color: Color4b,
    ) {
        val argb = color.argb
        font.submit(ctx, text, x, y, px, density) { argb }
    }

    // - Per-frame interaction state -
    private class Hit(
        val x0: Float, val y0: Float, val x1: Float, val y1: Float,
        val inScroll: Boolean,
        val onClick: (button: Int) -> Boolean,
    ) {
        /** Virtual-Y cutoff while the collapse animation scissors the card (see bug fix 4). */
        var clipBottom: Float = Float.MAX_VALUE

        fun contains(mx: Float, my: Float) = mx >= x0 && mx <= x1 && my >= y0 && my <= y1
    }

    private class SliderDrag(val trackX: Float, val trackW: Float, val apply: (frac: Float) -> Unit) {
        /** Last fraction actually applied - repeat frames with an unchanged fraction are skipped. */
        var lastFrac = Float.NaN

        fun update(frac: Float) {
            if (frac == lastFrac) return
            lastFrac = frac
            apply(frac)
        }
    }

    /** Generic pointer capture (color picker areas): receives virtual mouse coords while held. */
    private class PointerDrag(val apply: (x: Float, y: Float) -> Unit) {
        /** Last coords actually applied - repeat frames with an unchanged position are skipped. */
        var lastX = Float.NaN
        var lastY = Float.NaN

        fun update(x: Float, y: Float) {
            if (x == lastX && y == lastY) return
            lastX = x
            lastY = y
            apply(x, y)
        }
    }

    private val hits = ArrayList<Hit>(256)
    private var activeSlider: SliderDrag? = null
    private var pointerDrag: PointerDrag? = null
    /** Bind capture target: a module's `Bind` value or any [BindValue] setting. */
    private var pendingBind: Value<InputBind>? = null
    private var pendingKey: Value<InputConstants.Key>? = null

    /** Text editing happens in a buffer and is committed on Enter/click-away (Regex-safe). */
    private var focusedField: Value<*>? = null
    private var editBuffer = ""

    private var viewTop = 0f
    private var viewBottom = 0f
    private var contentHeight = 0f

    // - Per-frame animation feed (collected during the passes, consumed by the next
    //   frame's advanceUiAnimations - progress maps themselves are never touched there) -
    private val groupTargets = Collections.newSetFromMap(IdentityHashMap<Value<*>, Boolean>())
    private val checkboxTargets = Collections.newSetFromMap(IdentityHashMap<Value<*>, Boolean>())
    private var hoveredListKey: String? = null
    private var hoveredCategory: ModuleCategory? = null
    private var frameDt = 1f / 60f
    private var introE = 1f

    // - Open/close + expand animation state -
    private val openedAt = System.currentTimeMillis()
    private var closingAt = 0L
    private var lastFrameMs = 0L

    /** Effective transform of the current frame: virtual = (real - tx) / scale. */
    private var curScale = 1f
    private var curTx = 0f
    private var curTy = 0f

    // - Rendering -

    private fun toVirtualX(mx: Float): Float = (mx - curTx) / curScale

    private fun toVirtualY(my: Float): Float = (my - curTy) / curScale

    private fun toRealX(vx: Float): Float = vx * curScale + curTx

    private fun toRealY(vy: Float): Float = vy * curScale + curTy

    /** The single easing used by ALL animations: gentle at both ends (no abrupt finish). */
    private fun easeInOutCubic(t: Float): Float {
        val x = t.coerceIn(0f, 1f)
        return if (x < 0.5f) {
            4f * x * x * x
        } else {
            val inv = -2f * x + 2f
            1f - inv * inv * inv / 2f
        }
    }

    /** Channel-wise color lerp - THE color interpolation used by every animated widget. */
    private fun lerpColor(a: Color4b, b: Color4b, t: Float): Color4b {
        val f = t.coerceIn(0f, 1f)
        fun ch(x: Int, y: Int) = (x + (y - x) * f).roundToInt().coerceIn(0, 255)
        return Color4b(ch(a.r, b.r), ch(a.g, b.g), ch(a.b, b.b), ch(a.a, b.a))
    }

    /** Premultiplies the alpha channel (category intro fade, hover/dot fades). */
    private fun Color4b.alphaMul(f: Float): Color4b = with(a = (a * f).roundToInt().coerceIn(0, 255))

    /**
     * Resolved-color watcher: widgets resolve their target color from state every frame;
     * when it changes, the color currently on screen is captured and lerped to the new
     * target over COLOR_LERP_MS. Covers every state combination with one mechanism.
     */
    private fun watchColor(key: String, target: Color4b): Color4b {
        val now = System.currentTimeMillis()
        val lerp = colorLerps.getOrPut(key) { ColorLerp(target, target, now) }
        var shown = lerpColor(lerp.from, lerp.to, easeInOutCubic((now - lerp.startMs) / COLOR_LERP_MS))
        if (lerp.to.argb != target.argb) {
            lerp.from = shown
            lerp.to = target
            lerp.startMs = now
            shown = lerp.from
        }
        return shown
    }

    private fun moveToward(cur: Float, target: Float, step: Float): Float = when {
        cur < target -> (cur + step).coerceAtMost(target)
        cur > target -> (cur - step).coerceAtLeast(target)
        else -> cur
    }

    val isClosing: Boolean get() = closingAt != 0L

    private fun startClose() {
        if (closingAt == 0L) {
            closingAt = System.currentTimeMillis()
            activeSlider = null
            pointerDrag = null
            commitEdit()
        }
    }

    override fun tick() {
        if (closingAt != 0L && System.currentTimeMillis() - closingAt >= CLOSE_MS.toLong()) {
            super.onClose() // actually closes the screen
        }
    }

    override fun onClose() {
        // Intercept: play the closing animation first; tick() finishes the close.
        startClose()
    }

    private var prunedOnOpen = false

    override fun init() {
        super.init()
        if (!prunedOnOpen) {
            prunedOnOpen = true // init() also runs on resize; prune only once per open
            pruneStaleState()
        }
    }

    /**
     * The companion object keeps UI state across openings - drop entries whose module or
     * Value no longer exists. Module-keyed maps are pruned precisely; the Value-identity
     * maps are cleared wholesale (cheap, and a closed dropdown/picker is harmless).
     */
    private fun pruneStaleState() {
        val names = ModuleManager.mapTo(HashSet()) { it.name }
        expandedModules.retainAll(names)
        expandProgress.keys.retainAll(names)
        // watcher keys carry a "kind:ModuleName" prefix - prune by the module part
        colorLerps.keys.retainAll { it.substringAfter(':') in names }
        openDropdowns.clear()
        openPickers.clear()
        pickerState.clear()
        // these pair with the cleared sets above - a reopened widget must re-animate
        dropdownProgress.clear()
        pickerProgress.clear()
        listHoverProgress.clear()
        listPickProgress.clear()
        bindCaptureT = 0f
    }

    override fun extractRenderState(ctx: GuiGraphicsExtractor, mouseX: Int, mouseY: Int, partialTick: Float) {
        hits.clear()

        val now = System.currentTimeMillis()
        val dtSec = (if (lastFrameMs == 0L) 16L else (now - lastFrameMs).coerceIn(0L, 50L)) / 1000f
        lastFrameMs = now
        frameDt = dtSec
        advanceExpandAnimations(dtSec)
        advanceUiAnimations(dtSec)

        // open/close motion: 0 = hidden, 1 = fully open
        val openT = ((now - openedAt) / OPEN_MS).coerceIn(0f, 1f)
        val closeT = if (closingAt == 0L) 0f else ((now - closingAt) / CLOSE_MS).coerceIn(0f, 1f)
        val motion = easeInOutCubic(openT) * (1f - easeInOutCubic(closeT))

        // Leet page background: near-black + edge vignette (unscaled), faded by motion
        val (or, og, ob) = Theme.overlayRgb
        ctx.fill(0, 0, width, height, ARGB.color((238 * motion).toInt().coerceIn(0, 255), or, og, ob))
        drawVignette(ctx, motion)

        // Zoom transform. At rest the translation is snapped to the device pixel grid so
        // the pixel-snapped glyph quads keep landing exactly on device pixels (crisp text).
        val pop = 0.96f + 0.04f * motion
        curScale = uiScale * pop
        val slide = (1f - motion) * 10f
        val rawTx = width / 2f * (1f - curScale)
        val rawTy = height / 2f * (1f - curScale) + slide
        val atRest = motion >= 0.999f
        val d = dpr
        curTx = if (atRest && d > 0f) Math.round(rawTx * d) / d else rawTx
        curTy = if (atRest && d > 0f) Math.round(rawTy * d) / d else rawTy

        val vMouseX = toVirtualX(mouseX.toFloat())
        val vMouseY = toVirtualY(mouseY.toFloat())

        // Frame-driven drag: poll the physical button state instead of relying on drag
        // events. Captured slider/picker drags follow the mouse every frame and release
        // exactly when the button is up - no missed events, no stolen captures.
        val leftDown = GLFW.glfwGetMouseButton(mc.window.handle(), GLFW.GLFW_MOUSE_BUTTON_1) == GLFW.GLFW_PRESS
        if (!leftDown) {
            activeSlider = null
            pointerDrag = null
        } else {
            activeSlider?.let { it.update(((vMouseX - it.trackX) / it.trackW).coerceIn(0f, 1f)) }
            pointerDrag?.update(vMouseX, vMouseY)
        }

        ctx.pose().pushMatrix()
        ctx.pose().translate(curTx, curTy)
        ctx.pose().scale(curScale, curScale)
        try {
            drawGui(ctx, vMouseX, vMouseY)
        } finally {
            ctx.pose().popMatrix()
        }
    }

    private fun advanceExpandAnimations(dtSec: Float) {
        for (name in expandedModules) {
            expandProgress.putIfAbsent(name, 0f)
        }
        val iterator = expandProgress.entries.iterator()
        while (iterator.hasNext()) {
            val entry = iterator.next()
            val expanding = entry.key in expandedModules
            val next = if (expanding) {
                (entry.value + dtSec / EXPAND_SEC).coerceAtMost(1f)
            } else {
                (entry.value - dtSec / COLLAPSE_SEC).coerceAtLeast(0f)
            }
            if (!expanding && next <= 0f) {
                iterator.remove()
            } else if (next != entry.value) {
                // skip the write once settled (expanded at 1f) - nothing changes per frame
                entry.setValue(next)
            }
        }
    }

    /**
     * Generic progress-map driver: seeds [activeKeys] at 0 and advances every entry
     * toward its target (1 for active keys, 0 otherwise) at [durSec] full-range speed.
     * Entries settled back at 0 are dropped. Called ONCE per frame - the measure/draw
     * passes only read the maps, so both passes always see identical progress.
     */
    private fun <K> advanceSetProgress(
        map: MutableMap<K, Float>, activeKeys: Set<K>, dtSec: Float, durSec: Float,
    ) {
        for (key in activeKeys) map.putIfAbsent(key, 0f)
        val iterator = map.entries.iterator()
        while (iterator.hasNext()) {
            val entry = iterator.next()
            val next = moveToward(entry.value, if (entry.key in activeKeys) 1f else 0f, dtSec / durSec)
            if (entry.key !in activeKeys && next <= 0f) {
                iterator.remove()
            } else if (next != entry.value) {
                entry.setValue(next)
            }
        }
    }

    /** Category strip icon target: active = 1, hovered = 0.5, else 0. */
    private fun catIconTarget(category: ModuleCategory): Float = when {
        category == selectedCategory && searchQuery.isBlank() -> 1f
        category == hoveredCategory -> 0.5f
        else -> 0f
    }

    /** One per-frame advance for every widget animation (except the timestamp-based ones). */
    private fun advanceUiAnimations(dtSec: Float) {
        // height reveals: dropdown lists, color pickers, group boxes
        advanceSetProgress(dropdownProgress, openDropdowns, dtSec, REVEAL_SEC)
        advanceSetProgress(pickerProgress, openPickers, dtSec, PICKER_SEC)
        advanceSetProgress(groupProgress, groupTargets, dtSec, GROUP_SEC)
        advanceSetProgress(checkboxProgress, checkboxTargets, dtSec, CHECK_SEC)

        // multi-choice selection feedback, keyed by "identityHash(value):tag"
        val pickTargets = HashSet<String>()
        for (v in openDropdowns) {
            if (v is MultiChoiceListValue<*>) {
                val prefix = System.identityHashCode(v).toString() + ":"
                for (tagged in v.get()) pickTargets += prefix + tagged.tag
            }
        }
        advanceSetProgress(listPickProgress, pickTargets, dtSec, PICK_SEC)

        // dropdown item hover (only one item can be hovered at a time)
        val hoverKey = hoveredListKey
        advanceSetProgress(listHoverProgress, if (hoverKey == null) emptySet() else setOf(hoverKey),
            dtSec, HOVER_SEC)

        // category strip icons: seeded AT their target (no intro flash), never dropped
        for (category in ModuleCategories.entries) {
            categoryIconProgress.putIfAbsent(category, catIconTarget(category))
        }
        categoryIconProgress.putIfAbsent(GUI_CATEGORY, catIconTarget(GUI_CATEGORY))
        for (entry in categoryIconProgress) {
            val next = moveToward(entry.value, catIconTarget(entry.key), dtSec / CAT_ICON_SEC)
            if (next != entry.value) entry.setValue(next)
        }

        // scalar micro-lerps
        searchFocusT = moveToward(searchFocusT, if (searchFocused) 1f else 0f, dtSec / FOCUS_SEC)
        bindCaptureT = moveToward(bindCaptureT, if (pendingBind != null) 1f else 0f, dtSec / BIND_SEC)
    }

    private fun drawGui(ctx: GuiGraphicsExtractor, mouseX: Float, mouseY: Float) {
        // per-frame animation feed is rebuilt here (consumed by the NEXT frame's advance)
        groupTargets.clear()
        checkboxTargets.clear()
        hoveredListKey = null

        // category switch content intro: colors fade + cards rise 6 units (no crossfade)
        introE = easeInOutCubic((System.currentTimeMillis() - categorySwitchedAt) / INTRO_MS)

        // Fixed centered window - Leet look: the GUI is a rectangle, not fullscreen.
        // Clamped: on a tiny window the size must never go negative.
        val windowW = minOf(WINDOW_W, width - 16f).coerceAtLeast(1f)
        val windowH = minOf(WINDOW_H, height - 16f).coerceAtLeast(1f)
        val guiX = (width - windowW) / 2f
        val guiY = (height - windowH) / 2f
        val mainX = guiX + RAIL + GAP
        val mainW = windowW - RAIL - GAP

        // computed once per frame, shared by the header ("N modules found") and the cards
        val modules = visibleModules()
        // virtual GUI category: the content pane shows native GUI settings, not module cards
        val guiPane = selectedCategory === GUI_CATEGORY && searchQuery.isBlank()

        // neutral backdrop panel under the whole GUI window
        val pad = 9f
        ctx.drawRoundedRect(
            guiX - pad, guiY - pad,
            guiX + windowW + pad, guiY + windowH + pad,
            12f, Theme.backdrop, Theme.backdropBorder, 1f,
        )

        // Dedicated logo slot above the category strip (not part of it), beside the header.
        drawLogoSlot(ctx, guiX, guiY)
        drawHeader(ctx, mainX, guiY, mainW, modules.size)

        // The vertical category strip starts below the header line.
        val railTop = guiY + HEADER_H + GAP
        drawCategoryStrip(ctx, guiX, railTop, mouseX, mouseY)

        // - Scrollable columns (fixed-height viewport) -
        viewTop = railTop
        viewBottom = guiY + windowH
        val viewH = viewBottom - viewTop
        val colW = (mainW - COL_GAP) / 2f

        // Stable columns: even index - left, odd index - right. Expanding a card only
        // pushes the cards below it inside the same column.
        val count = modules.size
        val heights = FloatArray(count) { measureCard(modules[it], colW) }
        val placeX = FloatArray(count)
        val placeY = FloatArray(count)
        var leftY = 0f
        var rightY = 0f
        for (i in 0 until count) {
            if (i % 2 == 0) {
                placeX[i] = mainX
                placeY[i] = leftY
                leftY += heights[i] + COL_GAP
            } else {
                placeX[i] = mainX + colW + COL_GAP
                placeY[i] = rightY
                rightY += heights[i] + COL_GAP
            }
        }
        contentHeight = if (guiPane) {
            // measured at y=0; the draw pass re-lays the pane at its scrolled position
            layoutGuiPane(null, mainX, 0f, mainW, mouseX, mouseY)
        } else {
            maxOf(leftY, rightY)
        }
        val maxScroll = (contentHeight - viewH).coerceAtLeast(0f)
        scrollTarget = scrollTarget.coerceIn(0f, maxScroll)
        // Smooth scroll: exponential approach (~150 ms settle). Within one device pixel of
        // the target, scrollY snaps to the device-pixel grid so resting text stays crisp
        // (same atRest/1/dpr idea as the zoom translation snap above).
        scrollY = scrollY.coerceIn(0f, maxScroll)
        val scrollDiff = scrollTarget - scrollY
        val scrollGrid = dpr * curScale
        scrollY = if (abs(scrollDiff) * scrollGrid <= 1f) {
            if (scrollGrid > 0f) Math.round(scrollTarget * scrollGrid) / scrollGrid else scrollTarget
        } else {
            scrollY + scrollDiff * (1f - exp(-frameDt / SCROLL_TAU))
        }

        // Scissor operates in real (untransformed) screen coordinates. floor(origin) /
        // ceil(end) so no pixel row is lost to truncation at fractional boundaries.
        val sx0 = floor(toRealX(mainX).toDouble())
        val sy0 = floor(toRealY(viewTop).toDouble())
        val viewRect = ScreenRectangle(
            sx0.toInt(), sy0.toInt(),
            (ceil(toRealX(mainX + mainW).toDouble()) - sx0).toInt(),
            (ceil(toRealY(viewBottom).toDouble()) - sy0).toInt(),
        )
        ctx.scissorStack.push(viewRect)
        try {
            val introOff = (1f - introE) * 6f
            if (guiPane) {
                layoutGuiPane(ctx, mainX, viewTop - scrollY + introOff, mainW, mouseX, mouseY)
            } else {
                for (i in 0 until count) {
                    val y = viewTop + placeY[i] - scrollY
                    val h = heights[i]
                    if (y + h < viewTop - 8f || y > viewBottom + 8f) continue
                    drawCard(ctx, modules[i], placeX[i], y + introOff, colW, h, mouseX, mouseY)
                }
            }
        } finally {
            ctx.scissorStack.pop()
        }
    }

    private fun visibleModules(): List<ClientModule> {
        val q = searchQuery.trim()
        // NOTE: `hidden` only hides a module from the on-screen ArrayList - the ClickGUI
        // must list every module (HUD, HudTheme, ...), so no `hidden` filter here.
        return if (q.isNotEmpty()) {
            ModuleManager.filter { it.name.contains(q, ignoreCase = true) }
        } else {
            ModuleManager.filter { it.category == selectedCategory }
        }
    }

    // - Logo slot + vertical category strip -

    private fun drawLogoSlot(ctx: GuiGraphicsExtractor, x: Float, y: Float) {
        ctx.drawRoundedRect(x, y, x + RAIL, y + HEADER_H, RAIL_RADIUS, Theme.card, null)
        val text = "LB"
        val tw = textWidth(WatermarkFont.BRAND, text, FONT_NAME)
        val th = lineHeight(WatermarkFont.BRAND, FONT_NAME)
        drawText(
            ctx, WatermarkFont.BRAND, text,
            x + (RAIL - tw) / 2f, y + (HEADER_H - th) / 2f, FONT_NAME, Theme.lav,
        )
    }

    /** All category icons merged into ONE vertical strip; the icon (not the cell) carries the accent. */
    private fun drawCategoryStrip(ctx: GuiGraphicsExtractor, x: Float, y: Float, mx: Float, my: Float) {
        val entries = ModuleCategories.entries
        // +1: the virtual GUI category pinned to the bottom of the strip
        val stripH = (entries.size + 1) * RAIL_CELL
        ctx.drawRoundedRect(x, y, x + RAIL, y + stripH, RAIL_RADIUS, Theme.card, null)

        hoveredCategory = null
        var cy = y
        for (category in entries) {
            drawRailCell(ctx, category, styledIconName(category.tag.lowercase(), category.tag), x, cy, mx, my)
            cy += RAIL_CELL
        }
        // the gear follows the "gui" entry of the icon-style map (asset tag "settings")
        drawRailCell(ctx, GUI_CATEGORY, styledIconName("settings", GUI_CATEGORY.tag), x, cy, mx, my)
    }

    /** One rail cell: hover feed, animated highlight + icon tint, and the select hitbox. */
    private fun drawRailCell(
        ctx: GuiGraphicsExtractor, category: ModuleCategory, iconName: String,
        x: Float, cy: Float, mx: Float, my: Float,
    ) {
        val hovered = mx >= x && mx <= x + RAIL && my >= cy && my <= cy + RAIL_CELL
        if (hovered) hoveredCategory = category

        // icon color + cell highlight lerp: dim -> white (hover, 0.5) -> lav (active, 1)
        val e = easeInOutCubic(categoryIconProgress[category] ?: catIconTarget(category))
        if (e > 0.01f) {
            ctx.drawRoundedRect(
                x + 3f, cy + 3f, x + RAIL - 3f, cy + RAIL_CELL - 3f,
                6f, Theme.stripActive.alphaMul(e), null,
            )
        }
        val iconColor = if (e <= 0.5f) {
            lerpColor(Theme.dim, Theme.white, e * 2f)
        } else {
            lerpColor(Theme.white, Theme.lav, (e - 0.5f) * 2f)
        }
        drawIcon(ctx, iconName, x + RAIL / 2f, cy + RAIL_CELL / 2f, 16f, iconColor)

        hits += Hit(x, cy, x + RAIL, cy + RAIL_CELL, inScroll = false) { button ->
            if (button == 0) {
                selectedCategory = category
                searchQuery = ""
                searchFocused = false
                scrollY = 0f
                scrollTarget = 0f
                categorySwitchedAt = System.currentTimeMillis()
                true
            } else false
        }
    }

    /**
     * Edge vignette (Leet reference: the page darkens towards the borders).
     * Four gradient strips: opaque-ish dark at the screen edge - transparent inwards.
     */
    private fun drawVignette(ctx: GuiGraphicsExtractor, motion: Float) {
        val w = width.toFloat()
        val h = height.toFloat()
        val edge = ARGB.color((150 * motion).toInt().coerceIn(0, 255), 6, 6, 8)
        val mid = ARGB.color(0, 6, 6, 8)
        val sizeX = w * 0.18f
        val sizeY = h * 0.22f
        ctx.drawCustomElement(bounds = ScreenRectangle(0, 0, width, height)) { pose ->
            // top
            addVertexWith2DPose(pose, 0f, 0f).setColor(edge)
            addVertexWith2DPose(pose, 0f, sizeY).setColor(mid)
            addVertexWith2DPose(pose, w, sizeY).setColor(mid)
            addVertexWith2DPose(pose, w, 0f).setColor(edge)
            // bottom
            addVertexWith2DPose(pose, 0f, h - sizeY).setColor(mid)
            addVertexWith2DPose(pose, 0f, h).setColor(edge)
            addVertexWith2DPose(pose, w, h).setColor(edge)
            addVertexWith2DPose(pose, w, h - sizeY).setColor(mid)
            // left
            addVertexWith2DPose(pose, 0f, 0f).setColor(edge)
            addVertexWith2DPose(pose, 0f, h).setColor(edge)
            addVertexWith2DPose(pose, sizeX, h).setColor(mid)
            addVertexWith2DPose(pose, sizeX, 0f).setColor(mid)
            // right
            addVertexWith2DPose(pose, w - sizeX, 0f).setColor(mid)
            addVertexWith2DPose(pose, w - sizeX, h).setColor(mid)
            addVertexWith2DPose(pose, w, h).setColor(edge)
            addVertexWith2DPose(pose, w, 0f).setColor(edge)
        }
    }

    // - Top bar: category + search -
    private fun drawHeader(ctx: GuiGraphicsExtractor, x: Float, y: Float, w: Float, resultCount: Int) {
        val catW = w - SEARCH_W - GAP

        // category bar
        ctx.drawRoundedRect(x, y, x + catW, y + HEADER_H, RAIL_RADIUS, Theme.card, null)
        val name = when {
            searchQuery.isNotBlank() -> "Search"
            selectedCategory === GUI_CATEGORY -> "GUI"
            else -> selectedCategory.tag
        }
        val desc = if (searchQuery.isNotBlank()) {
            "$resultCount modules found."
        } else {
            CATEGORY_DESC[selectedCategory.tag] ?: ""
        }
        val nameH = lineHeight(WatermarkFont.BRAND, FONT_TITLE)
        drawText(
            ctx, WatermarkFont.BRAND, name,
            x + 12f, y + (HEADER_H - nameH) / 2f, FONT_TITLE, Theme.white.alphaMul(introE),
        )

        val descW = textWidth(WatermarkFont.TEXT, desc, FONT_DESC)
        val descH = lineHeight(WatermarkFont.TEXT, FONT_DESC)
        drawText(
            ctx, WatermarkFont.TEXT, desc,
            x + catW - 12f - descW, y + (HEADER_H - descH) / 2f, FONT_DESC, Theme.dim.alphaMul(introE),
        )

        // search bar (focus border lerps rowBorder -> lav)
        val sx = x + catW + GAP
        val outline = lerpColor(Theme.rowBorder, Theme.lav, easeInOutCubic(searchFocusT))
        ctx.drawRoundedRect(sx, y, sx + SEARCH_W, y + HEADER_H, RAIL_RADIUS, Theme.card, outline, 1f)

        val caret = if (searchFocused && System.currentTimeMillis() / 500 % 2 == 0L) "_" else ""
        val text = if (searchQuery.isEmpty() && !searchFocused) "Search" else searchQuery + caret
        val tColor = if (searchQuery.isEmpty() && !searchFocused) Theme.dim else Theme.white
        val tH = lineHeight(WatermarkFont.TEXT, FONT_SEARCH)
        drawIcon(ctx, "search", sx + 14f, y + HEADER_H / 2f, 11f, Theme.dim)
        drawText(ctx, WatermarkFont.TEXT, text, sx + 23f, y + (HEADER_H - tH) / 2f, FONT_SEARCH, tColor)

        hits += Hit(sx, y, sx + SEARCH_W, y + HEADER_H, inScroll = false) { button ->
            if (button == 0) {
                searchFocused = true
                commitEdit()
                pendingBind = null
                true
            } else false
        }
    }

    // - Module cards -

    private fun measureCard(module: ClientModule, w: Float): Float = layoutCard(null, module, 0f, 0f, w, 0f, 0f)

    private fun drawCard(
        ctx: GuiGraphicsExtractor, module: ClientModule,
        x: Float, y: Float, w: Float, h: Float, mx: Float, my: Float,
    ) {
        // h comes from drawGui's measure pass - no second measure walk here (P1)
        val expanded = module.name in expandedModules
        val hovered = mx >= x && mx <= x + w && my >= y && my <= y + h &&
            my >= viewTop && my <= viewBottom
        // four distinct states: disabled / disabled+expanded / enabled / enabled+expanded
        val fill = when {
            module.enabled && expanded -> if (hovered) Theme.cardEnabledOpenHover else Theme.cardEnabledOpen
            module.enabled -> if (hovered) Theme.cardEnabledHover else Theme.cardEnabled
            expanded -> if (hovered) Theme.cardOpenHover else Theme.cardOpen
            else -> if (hovered) Theme.cardHover else Theme.card
        }
        // universal fill lerp: whatever state change altered the resolved color (hover,
        // enable/disable, expand variants) is lerped channel-wise by the watcher
        val animatedFill = watchColor("fill:" + module.name, fill).alphaMul(introE)
        val border = if (expanded) Theme.rowBorder.alphaMul(introE) else null
        ctx.drawRoundedRect(x, y, x + w, y + h, CARD_RADIUS, animatedFill, border, 1f)

        // collapsed card: the WHOLE card is clickable - LMB toggle, RMB expand, MMB bind.
        // Added before the head hits so more specific areas (expand icon) still win.
        if (!expanded) {
            hits += Hit(x, y, x + w, y + h, inScroll = true) { button ->
                moduleCardClick(module, button)
            }
        }

        layoutCard(ctx, module, x, y, w, mx, my)
    }

    /** Shared card click behavior: LMB toggles, RMB expands/collapses, MMB (re)binds. */
    private fun moduleCardClick(module: ClientModule, button: Int): Boolean = when (button) {
        0 -> { module.enabled = !module.enabled; true }
        1 -> { toggleExpanded(module); true }
        2 -> {
            pendingBind = if (pendingBind === module.bindValue) null else module.bindValue
            pendingKey = null
            commitEdit()
            searchFocused = false
            true
        }
        else -> false
    }

    /**
     * Lays out (and optionally draws, when [ctx] != null) one module card.
     * @return the card height.
     */
    @Suppress("LongMethod")
    private fun layoutCard(
        ctx: GuiGraphicsExtractor?, module: ClientModule,
        x: Float, y: Float, w: Float, mx: Float, my: Float,
    ): Float {
        val expanded = module.name in expandedModules
        val rawProgress = expandProgress[module.name] ?: if (expanded) 1f else 0f
        val progress = easeInOutCubic(rawProgress)
        var cy = y + CARD_PAD

        // - Head: name + bind badge + expand icon -
        val nameH = lineHeight(WatermarkFont.BRAND, FONT_NAME)
        val headH = maxOf(nameH, 10f)
        if (ctx != null) {
            // enable/disable text lerp (dim <-> white), driven by the resolved-color watcher
            val nameColor = watchColor(
                "name:" + module.name,
                if (module.enabled || expanded) Theme.white else Theme.dim,
            )
            drawText(
                ctx, WatermarkFont.BRAND, module.name,
                x + CARD_PAD, cy + (headH - nameH) / 2f, FONT_NAME, nameColor,
            )

            // expand icon morph: 1 bar <-> 3 bars, driven by the card's eased expand
            // progress (middle bar fades in, outer bars spread +-2.5 from center)
            val ix = x + w - CARD_PAD - 8f
            val iy = cy + headH / 2f
            val ic = Theme.desc
            val spread = 2.5f * progress
            ctx.drawRoundedRect(ix, iy - spread - 0.5f, ix + 8f, iy - spread + 0.5f, 0.5f, ic, null)
            ctx.drawRoundedRect(ix + 1f, iy - 0.5f, ix + 8f, iy + 0.5f, 0.5f, ic.alphaMul(progress), null)
            ctx.drawRoundedRect(ix, iy + spread - 0.5f, ix + 8f, iy + spread + 0.5f, 0.5f, ic, null)

            // bind badge right before the expand icon ("..." while capturing a new bind)
            val bind = module.bind
            val capturing = pendingBind === module.bindValue
            if (capturing || !bind.isUnbound) {
                val keyText = if (capturing) "..." else bind.keyName
                val ktW = textWidth(WatermarkFont.TEXT, keyText, FONT_CTRL - 0.5f)
                val badgeW = ktW + 8f
                val badgeH = 11f
                val bdx = ix - 8f - badgeW
                val bdy = iy - badgeH / 2f
                // capture feedback: badge bg/fg lerp lavDark <-> lav
                val bindE = easeInOutCubic(bindCaptureT)
                val bg = lerpColor(Theme.lavDark, Theme.lav, bindE)
                val fg = lerpColor(Theme.lav, Theme.lavDark, bindE)
                ctx.drawRoundedRect(bdx, bdy, bdx + badgeW, bdy + badgeH, 3.5f, bg, null)
                val ktH = lineHeight(WatermarkFont.TEXT, FONT_CTRL - 0.5f)
                drawText(
                    ctx, WatermarkFont.TEXT, keyText,
                    bdx + 4f, bdy + (badgeH - ktH) / 2f, FONT_CTRL - 0.5f, fg,
                )
            }

            // head hitboxes: LMB toggles, RMB expands, MMB binds; icon area expands
            hits += Hit(x, cy - CARD_PAD, x + w - CARD_PAD - 14f, cy + headH, inScroll = true) { button ->
                moduleCardClick(module, button)
            }
            hits += Hit(x + w - CARD_PAD - 14f, cy - CARD_PAD, x + w, cy + headH, inScroll = true) { button ->
                if (button == 0 || button == 1) { toggleExpanded(module); true } else false
            }
        }
        cy += headH

        // - Description -
        val desc = module.description.get()
        if (!desc.isNullOrBlank()) {
            cy += SET_GAP
            val lineH = lineHeight(WatermarkFont.TEXT, FONT_DESC) + 1.5f
            for (line in wrapText(desc, FONT_DESC, w - CARD_PAD * 2)) {
                if (ctx != null) {
                    // enable/disable text lerp (dim <-> desc), same watcher as the name
                    val descColor = watchColor(
                        "desc:" + module.name,
                        if (module.enabled || expanded) Theme.desc else Theme.dim,
                    )
                    drawText(ctx, WatermarkFont.TEXT, line, x + CARD_PAD, cy, FONT_DESC, descColor)
                }
                cy += lineH
            }
        }

        // - Settings (animated expand/collapse) -
        if (progress > 0.001f) {
            // uniform offsets: SET_GAP above the block, SET_GAP between settings
            // (added by layoutSetting) and the card's own padding below it
            val innerEnd = layoutSettings(null, module, x + CARD_PAD, cy + SET_GAP, w - CARD_PAD * 2, mx, my)
            val fullH = SET_GAP + (innerEnd - (cy + SET_GAP)) - SET_GAP // strip the trailing gap
            val shownH = fullH * progress

            if (ctx != null && shownH > 1f) {
                // floor(origin) / ceil(end): no pixel row lost to truncation
                val cx0 = floor(toRealX(x).toDouble())
                val cy0 = floor(toRealY(cy).toDouble())
                val clip = ScreenRectangle(
                    cx0.toInt(), cy0.toInt(),
                    (ceil(toRealX(x + w).toDouble()) - cx0).toInt(),
                    (ceil(toRealY(cy + shownH).toDouble()) - cy0).toInt().coerceAtLeast(1),
                )
                ctx.scissorStack.push(clip)
                try {
                    // hits registered while the animation still scissors the card are only
                    // clickable above the animated clip bottom (mouseClicked filters on it)
                    val hitMark = hits.size
                    layoutSettings(ctx, module, x + CARD_PAD, cy + SET_GAP, w - CARD_PAD * 2, mx, my)
                    if (progress < 1f) {
                        for (i in hitMark until hits.size) {
                            hits[i].clipBottom = cy + shownH
                        }
                    }
                } finally {
                    ctx.scissorStack.pop()
                }
            }
            cy += shownH
        }

        return (cy - y) + CARD_PAD
    }

    private fun toggleExpanded(module: ClientModule) {
        if (!expandedModules.add(module.name)) expandedModules.remove(module.name)
    }

    // - Virtual GUI category pane (settings of the native GUI itself) -

    /** One row of the "Category icons" section: which style key, which assets, which label. */
    private class IconStyleRow(styleKey: String, val assetTag: String, val label: String) {
        val styleKey = styleKey.lowercase()

        /** Stable identity key for the dropdown open-state maps (one instance per row). */
        val rowKey = "gui-style:${this.styleKey}"
    }

    private val iconStyleRows: List<IconStyleRow> = buildList {
        for (category in ModuleCategories.entries) {
            add(IconStyleRow(category.tag, category.tag.lowercase(), category.tag))
        }
        // the virtual category's own gear (asset tag "settings") is styleable too
        add(IconStyleRow(GUI_CATEGORY.tag, "settings", "GUI"))
    }

    private val iconStyleNames: List<String> = LeetClickGuiSettings.ICON_STYLES.map { it.second }

    /**
     * The pane is a plain list of sections rendered sequentially - a new setting is one
     * more entry here, no layout code to touch.
     */
    private val guiSettingEntries: List<GuiSettingEntry> = listOf(
        GuiSettingEntry("Category icons") { ctx, x, y, w, mx, my ->
            var cy = y
            for (row in iconStyleRows) {
                cy = drawIconStyleRow(ctx, row, x, cy, w, mx, my) + GUI_ROW_GAP
            }
            cy - GUI_ROW_GAP
        },
    )

    /** One section of the virtual GUI pane: a label with a body laid out below it. */
    private inner class GuiSettingEntry(
        val title: String,
        val body: (GuiGraphicsExtractor?, Float, Float, Float, Float, Float) -> Float,
    ) {
        fun layout(ctx: GuiGraphicsExtractor?, x: Float, y: Float, w: Float, mx: Float, my: Float): Float {
            val headEnd = drawLabel(ctx, title, x, y, w)
            // drawLabel leaves 3 under the text; top the gap up to the uniform SET_GAP rhythm
            return body(ctx, x, headEnd + SET_GAP - 3f, w, mx, my)
        }
    }

    /**
     * Lays out the virtual GUI pane (measures when [ctx] == null - identical heights in
     * both passes, same contract as the module settings walker). Returns the end y.
     */
    private fun layoutGuiPane(
        ctx: GuiGraphicsExtractor?, x: Float, yStart: Float, w: Float, mx: Float, my: Float,
    ): Float {
        var y = yStart
        for (entry in guiSettingEntries) {
            y = entry.layout(ctx, x, y, w, mx, my) + SET_GAP
        }
        return y - SET_GAP
    }

    /**
     * The plate every virtual-pane setting sits on: a full-width rounded card in the
     * disabled-module-card fill (radius [CARD_RADIUS], [GUI_PAD] side padding), with the
     * hover fill lerp done by the resolved-color watcher exactly like module cards.
     * [contentH] must be identical in both passes (measure/draw contract); the body runs
     * in the draw pass only and receives the inner X, the vertical center, the inner width.
     */
    @Suppress("LongParameterList")
    private fun guiSettingCard(
        ctx: GuiGraphicsExtractor?, cardKey: String,
        x: Float, y: Float, w: Float, mx: Float, my: Float, contentH: Float,
        body: (ctx: GuiGraphicsExtractor, innerX: Float, centerY: Float, innerW: Float) -> Unit,
    ): Float {
        if (ctx != null) {
            val hovered = mx >= x && mx <= x + w && my >= y && my <= y + contentH &&
                my >= viewTop && my <= viewBottom
            val fill = watchColor("gui-card:$cardKey", if (hovered) Theme.cardHover else Theme.card)
            ctx.drawRoundedRect(x, y, x + w, y + contentH, CARD_RADIUS, fill, null)
            body(ctx, x + GUI_PAD, y + contentH / 2f, w - GUI_PAD * 2)
        }
        return y + contentH
    }

    /**
     * Icon-style selector card: the lavender category icon + the category name (dim label
     * style) on the left, a FIXED-width style field on the right (RMB expands the style
     * list under the field, LMB picks, list closes). Mirrors [drawDropdownRow], but the
     * open state is keyed by the row's stable string key instead of a Value identity
     * (these rows own no Value objects). Every list item previews the row's category icon
     * in that item's style.
     */
    @Suppress("LongMethod")
    private fun drawIconStyleRow(
        ctx: GuiGraphicsExtractor?, row: IconStyleRow,
        x: Float, y: Float, w: Float, mx: Float, my: Float,
    ): Float {
        val currentName = LeetClickGuiSettings.displayName(LeetClickGuiSettings.styleFor(row.styleKey))
        val t = easeInOutCubic(dropdownProgress[row.rowKey] ?: 0f)

        val nameH = lineHeight(WatermarkFont.TEXT, FONT_CTRL)
        val icon = 11f
        val fieldH = 12f
        val fieldW = minOf(GUI_FIELD_W, (w - GUI_PAD * 2) * 0.6f)

        var cy = guiSettingCard(ctx, row.rowKey, x, y, w, mx, my, GUI_ROW_H) { c, innerX, centerY, innerW ->
            // live styled icon (lavender accent): exactly the icon the rail shows for this
            // category, drawn directly on the card - no plate
            drawIcon(c, styledIconName(row.assetTag, row.styleKey), innerX + icon / 2f, centerY, icon, Theme.lav)
            drawText(c, WatermarkFont.TEXT, row.label, innerX + icon + 5f, centerY - nameH / 2f,
                FONT_CTRL, Theme.desc)

            // compact style field, right-aligned and vertically centered in the card
            val fx = innerX + innerW - fieldW
            val fy = centerY - fieldH / 2f
            val outline = lerpColor(Theme.rowBorder, Theme.lav, t)
            c.drawRoundedRect(fx, fy, fx + fieldW, fy + fieldH, 4f, Theme.listBg, outline, 1f)

            val textH = lineHeight(WatermarkFont.TEXT, FONT_CTRL)
            drawText(c, WatermarkFont.TEXT, currentName, fx + 6f, fy + (fieldH - textH) / 2f, FONT_CTRL, Theme.white)

            // chevron morph: vertex-lerp between the down (t=0) and up (t=1) triangle
            val chx = fx + fieldW - 9f
            val sideY = centerY - 1.5f + 3f * t
            val tipY = centerY + 2f - 4f * t
            c.drawTriangle(chx - 3f, sideY, chx + 3f, sideY, chx, tipY, Theme.desc)

            hits += Hit(fx, fy, fx + fieldW, fy + fieldH, inScroll = true) { button ->
                if (button == 1) {
                    if (!openDropdowns.add(row.rowKey)) openDropdowns.remove(row.rowKey)
                    true
                } else false
            }
        }

        if (t > 0.001f) {
            val listTop = cy + 3f * t
            val fullH = iconStyleNames.size * 10f + 6f // compact select list: rows + 2 * pad
            val shownH = fullH * t
            if (ctx != null && shownH > 1f) {
                // floor(origin) / ceil(end): no pixel row lost to truncation
                val cx0 = floor(toRealX(x).toDouble())
                val cy0 = floor(toRealY(listTop).toDouble())
                val clip = ScreenRectangle(
                    cx0.toInt(), cy0.toInt(),
                    (ceil(toRealX(x + w).toDouble()) - cx0).toInt(),
                    (ceil(toRealY(listTop + shownH).toDouble()) - cy0).toInt().coerceAtLeast(1),
                )
                ctx.scissorStack.push(clip)
                try {
                    // hits below the animated scissor bottom are not clickable yet
                    val hitMark = hits.size
                    // w - GUI_PAD right-aligns the list with the field inside the card
                    drawSelectList(
                        ctx, x, listTop, w - GUI_PAD, mx, my, iconStyleNames,
                        isActive = { it == currentName },
                        onPick = {
                            LeetClickGuiSettings.setStyle(row.styleKey, LeetClickGuiSettings.styleId(it))
                            openDropdowns.remove(row.rowKey)
                        },
                        borderT = t, keyPrefix = row.rowKey + ":", multi = false,
                        listWidth = fieldW, rowHeight = 10f,
                        // live preview: the row's category icon rendered in that item's style
                        itemIcon = { c, item, icx, icy ->
                            val styleId = LeetClickGuiSettings.styleId(item)
                            drawIcon(c, styledIconNameFor(row.assetTag, styleId), icx, icy, 9f, Theme.lav)
                        },
                    )
                    if (t < 1f) {
                        for (i in hitMark until hits.size) {
                            hits[i].clipBottom = listTop + shownH
                        }
                    }
                } finally {
                    ctx.scissorStack.pop()
                }
            }
            cy = listTop + shownH
        }
        return cy
    }

    // - Settings walker -

    /** Renders all settings of [group] and returns the new y. */
    private fun layoutSettings(
        ctx: GuiGraphicsExtractor?, group: ValueGroup,
        x: Float, yStart: Float, w: Float, mx: Float, my: Float, depth: Int = 0,
    ): Float {
        var y = yStart
        for (value in group.inner) {
            if (value.name == "Enabled" || value.name == "Hidden") continue
            if (value.notAnOption) continue
            y = layoutSetting(ctx, value, x, y, w, mx, my, depth)
        }
        return y
    }

    private fun hasVisibleSettings(group: ValueGroup): Boolean =
        group.inner.any { it.name != "Enabled" && it.name != "Hidden" && !it.notAnOption }

    @Suppress("CyclomaticComplexMethod", "LongMethod")
    private fun layoutSetting(
        ctx: GuiGraphicsExtractor?, value: Value<*>,
        x: Float, yStart: Float, w: Float, mx: Float, my: Float, depth: Int,
    ): Float {
        var y = yStart
        when (value) {
            is ModeValueGroup<*> -> {
                val activeTag = value.activeMode.tag
                val t = easeInOutCubic(dropdownProgress[value] ?: 0f)
                y = drawDropdownRow(
                    ctx, value.name, activeTag, t, x, y, w, mx, my, value,
                    items = value.modes.map { it.tag }, multi = false,
                    isActive = { it == activeTag },
                    onToggle = { if (!openDropdowns.add(value)) openDropdowns.remove(value) },
                    onPick = { value.setByString(it); openDropdowns.remove(value) },
                )
                // nested settings of the active mode, in a subtle rounded container
                val active = value.activeMode
                if (hasVisibleSettings(active)) {
                    y += 2f
                    y = layoutGroupBox(ctx, x, y, w) { c, cx, cy, cw ->
                        layoutSettings(c, active, cx, cy, cw, mx, my, depth + 1)
                    }
                }
            }

            is ToggleableValueGroup -> {
                // group-box reveal: children are measured once, then drawn under a
                // scissor of shownH = fullH * ease(t); the border rect rides the reveal
                val reveal = easeInOutCubic(groupProgress[value] ?: 0f)
                if (value.enabled && hasVisibleSettings(value)) groupTargets += value
                y = drawCheckboxRow(
                    ctx, value.name, value.enabled, x, y, w,
                    boxed = true, checkKey = value,
                ) {
                    value.enabled = !value.enabled
                }
                if (reveal > 0.001f && hasVisibleSettings(value)) {
                    val boxTop = y + 2f * reveal
                    val innerEnd = layoutGroupBox(null, x, boxTop, w) { c, cx, cy, cw ->
                        layoutSettings(c, value, cx, cy, cw, mx, my, depth + 1)
                    }
                    val shownH = (innerEnd - boxTop) * reveal
                    if (ctx != null && shownH > 1f) {
                        ctx.drawRoundedRect(
                            x - 4f, boxTop, x + w + 4f, boxTop + shownH,
                            5f, Theme.group, Theme.rowBorder, 1f,
                        )
                        val cx0 = floor(toRealX(x - 4f).toDouble())
                        val cy0 = floor(toRealY(boxTop).toDouble())
                        val clip = ScreenRectangle(
                            cx0.toInt(), cy0.toInt(),
                            (ceil(toRealX(x + w + 4f).toDouble()) - cx0).toInt(),
                            (ceil(toRealY(boxTop + shownH).toDouble()) - cy0).toInt().coerceAtLeast(1),
                        )
                        ctx.scissorStack.push(clip)
                        try {
                            val hitMark = hits.size
                            layoutSettings(ctx, value, x + 4f, boxTop + SET_GAP, w - 8f, mx, my, depth + 1)
                            if (reveal < 1f) {
                                for (i in hitMark until hits.size) {
                                    hits[i].clipBottom = boxTop + shownH
                                }
                            }
                        } finally {
                            ctx.scissorStack.pop()
                        }
                    }
                    y = boxTop + shownH
                }
            }

            is BindValue -> {
                val binding = pendingBind === value
                val label = if (binding) "Press key..." else value.get().keyName
                y = drawBadgeRow(ctx, value.name, label, binding, x, y, w) {
                    pendingBind = if (binding) null else value
                    pendingKey = null
                    commitEdit()
                    searchFocused = false
                }
            }

            is MultiChoiceListValue<*> -> {
                val selected = value.get()
                val t = easeInOutCubic(dropdownProgress[value] ?: 0f)
                y = drawDropdownRow(
                    ctx, value.name,
                    label = "${selected.size}/${value.choices.size}",
                    t, x, y, w, mx, my, value,
                    items = value.choices.map { it.tag }, multi = true,
                    isActive = { tag -> selected.any { it.tag == tag } },
                    onToggle = { if (!openDropdowns.add(value)) openDropdowns.remove(value) },
                    // multi-select: keep the list open so several options can be toggled
                    onPick = { tag ->
                        @Suppress("UNCHECKED_CAST")
                        val v = value as MultiChoiceListValue<Tagged>
                        v.choices.firstOrNull { it.tag == tag }?.let(v::toggle)
                    },
                )
            }

            is ChoiceListValue<*> -> {
                val currentTag = value.get().tag
                val t = easeInOutCubic(dropdownProgress[value] ?: 0f)
                y = drawDropdownRow(
                    ctx, value.name, currentTag, t, x, y, w, mx, my, value,
                    items = value.choices.map { it.tag }, multi = false,
                    isActive = { it == currentTag },
                    onToggle = { if (!openDropdowns.add(value)) openDropdowns.remove(value) },
                    onPick = { value.setByString(it); openDropdowns.remove(value) },
                )
            }

            is RangedValue<*> -> y = drawSlider(ctx, value, x, y, w)

            is ValueGroup -> {  // plain Configurable folder
                y = drawLabel(ctx, value.name, x, y, w)
                if (hasVisibleSettings(value)) {
                    y = layoutGroupBox(ctx, x, y, w) { c, cx, cy, cw ->
                        layoutSettings(c, value, cx, cy, cw, mx, my, depth + 1)
                    }
                }
            }

            else -> when (value.valueType) {
                ValueType.BOOLEAN -> {
                    @Suppress("UNCHECKED_CAST")
                    val v = value as Value<Boolean>
                    y = drawCheckboxRow(ctx, value.name, v.get(), x, y, w, checkKey = value) {
                        v.set(!v.get())
                    }
                }

                ValueType.TEXT -> {
                    // ValueType.TEXT covers String, Regex and string/regex lists - dispatch
                    // on the actual payload (a blind String cast crashes on Regex values).
                    y = when (val raw = value.get()) {
                        is String, is Regex -> drawTextField(ctx, value, x, y, w)
                        is Collection<*> -> drawBadgeRow(
                            ctx, value.name,
                            "${raw.size} item${if (raw.size == 1) "" else "s"}", false, x, y, w,
                        ) {}
                        else -> drawBadgeRow(ctx, value.name, "n/a", false, x, y, w) {}
                    }
                }

                ValueType.COLOR -> {
                    @Suppress("UNCHECKED_CAST")
                    val v = value as Value<Color4b>
                    y = drawColorSetting(ctx, v, x, y, w)
                }

                ValueType.KEY -> {
                    @Suppress("UNCHECKED_CAST")
                    val v = value as Value<InputConstants.Key>
                    val binding = pendingKey === v
                    val label = if (binding) "Press key..." else keyDisplayName(v.get())
                    y = drawBadgeRow(ctx, value.name, label, binding, x, y, w) {
                        pendingKey = if (binding) null else v
                        pendingBind = null
                        commitEdit()
                        searchFocused = false
                    }
                }

                else -> {
                    // unsupported type: name + n/a badge (read-only)
                    y = drawBadgeRow(ctx, value.name, "n/a", false, x, y, w) {}
                }
            }
        }
        return y + SET_GAP
    }

    // - Widgets -

    /**
     * Subtle rounded container around nested settings. The box spans `x-4 .. x+w+4`
     * (same width as the boxed toggle row above it); its children are laid out on a
     * narrower column (`x+4`, width `w-8`) so they keep clear side margins (8px from
     * the box border) at every nesting level.
     */
    private fun layoutGroupBox(
        ctx: GuiGraphicsExtractor?, x: Float, y: Float, w: Float,
        body: (GuiGraphicsExtractor?, Float, Float, Float) -> Float,
    ): Float {
        val innerX = x + 4f
        val innerW = w - 8f
        val innerEnd = body(null, innerX, y + SET_GAP, innerW)
        // children end with a trailing SET_GAP; reuse it as the bottom pad -> equal paddings
        val bottom = innerEnd
        if (ctx != null) {
            ctx.drawRoundedRect(x - 4f, y, x + w + 4f, bottom, 5f, Theme.group, Theme.rowBorder, 1f)
            body(ctx, innerX, y + SET_GAP, innerW)
        }
        return bottom
    }

    private fun drawLabel(
        ctx: GuiGraphicsExtractor?, name: String,
        x: Float, y: Float, w: Float,
    ): Float {
        val nameH = lineHeight(WatermarkFont.BRAND, FONT_SET)
        if (ctx != null) {
            drawText(ctx, WatermarkFont.BRAND, name, x, y, FONT_SET, Theme.white)
        }
        return y + nameH + 3f
    }

    @Suppress("LongParameterList")
    private fun drawCheckboxRow(
        ctx: GuiGraphicsExtractor?, name: String, checked: Boolean,
        x: Float, y: Float, w: Float,
        boxed: Boolean = false,
        checkKey: Value<*>? = null,
        onToggle: () -> Unit,
    ): Float {
        val boxSize = 11f
        val nameH = lineHeight(WatermarkFont.TEXT, FONT_SET)
        val rowH = maxOf(nameH, boxSize)

        // checkbox toggle lerp (fill badge -> lav, border rowBorder -> lav); the target
        // feed is collected in BOTH passes (identical), the progress advances per frame
        if (checkKey != null && checked) checkboxTargets += checkKey
        val checkT = if (checkKey != null) {
            easeInOutCubic(checkboxProgress[checkKey] ?: 0f)
        } else {
            if (checked) 1f else 0f
        }

        if (ctx != null) {
            // the toggle that gates sub-settings gets its own soft rectangle,
            // exactly as wide as the group box below it
            if (boxed) {
                ctx.drawRoundedRect(x - 4f, y - 2f, x + w + 4f, y + rowH + 2f, 4f, Theme.groupHead, null)
            }

            drawText(ctx, WatermarkFont.TEXT, name, x, y + (rowH - nameH) / 2f, FONT_SET, Theme.white)

            // checkbox: solid filled square when checked, hollow when not
            val bx = x + w - boxSize
            val byy = y + (rowH - boxSize) / 2f
            val boxFill = lerpColor(Theme.badge, Theme.lav, checkT)
            val boxBorder = lerpColor(Theme.rowBorder, Theme.lav, checkT)
            ctx.drawRoundedRect(bx, byy, bx + boxSize, byy + boxSize, 3f, boxFill, boxBorder, 1f)

            hits += Hit(x, y, x + w, y + rowH, inScroll = true) { button ->
                if (button == 0) { onToggle(); true } else false
            }
        }
        return y + rowH
    }

    @Suppress("UNCHECKED_CAST", "CyclomaticComplexMethod", "LongMethod")
    private fun drawSlider(ctx: GuiGraphicsExtractor?, value: RangedValue<*>, x: Float, y: Float, w: Float): Float {
        val nameH = lineHeight(WatermarkFont.TEXT, FONT_SET)
        val trackW = minOf(CTRL_W, w * 0.5f)
        val trackX = x + w - trackW

        // current fractions (the display text is only built when drawing - see below)
        var frac0 = 0f
        var frac1: Float? = null
        when (value.valueType) {
            ValueType.FLOAT -> {
                val range = value.range as ClosedFloatingPointRange<Float>
                frac0 = fracOf(value.get() as Float, range.start, range.endInclusive)
            }
            ValueType.INT -> {
                val range = value.range as IntRange
                frac0 = fracOf((value.get() as Int).toFloat(), range.first.toFloat(), range.last.toFloat())
            }
            ValueType.FLOAT_RANGE -> {
                val range = value.range as ClosedFloatingPointRange<Float>
                val v = value.get() as ClosedFloatingPointRange<Float>
                frac0 = fracOf(v.start, range.start, range.endInclusive)
                frac1 = fracOf(v.endInclusive, range.start, range.endInclusive)
            }
            ValueType.INT_RANGE -> {
                val range = value.range as IntRange
                val v = value.get() as IntRange
                frac0 = fracOf(v.first.toFloat(), range.first.toFloat(), range.last.toFloat())
                frac1 = fracOf(v.last.toFloat(), range.first.toFloat(), range.last.toFloat())
            }
            else -> Unit
        }

        // The value text + track pair is centered around the row middle: the text sits half
        // a block ABOVE the center, the track half a block BELOW it — nothing leaks outside
        // the row, so the uniform SET_GAP offsets stay intact.
        val valH = lineHeight(WatermarkFont.TEXT, FONT_CTRL)
        val knobR = 3.2f
        val innerGap = 2f
        val blockH = valH + innerGap + knobR * 2f
        val rowH = maxOf(nameH, blockH)
        if (ctx != null) {
            // display text: formatting only happens on the draw pass, never when measuring
            val text = when (value.valueType) {
                ValueType.FLOAT -> "%.1f%s".format(value.get() as Float, value.suffix.suffixText())
                ValueType.INT -> "%d%s".format(value.get() as Int, value.suffix.suffixText())
                ValueType.FLOAT_RANGE -> {
                    val v = value.get() as ClosedFloatingPointRange<Float>
                    "%.1f - %.1f%s".format(v.start, v.endInclusive, value.suffix.suffixText())
                }
                ValueType.INT_RANGE -> {
                    val v = value.get() as IntRange
                    "%d - %d%s".format(v.first, v.last, value.suffix.suffixText())
                }
                else -> value.get().toString()
            }
            drawText(ctx, WatermarkFont.TEXT, value.name, x, y + (rowH - nameH) / 2f, FONT_SET, Theme.white)

            val blockTop = y + (rowH - blockH) / 2f
            val valW = textWidth(WatermarkFont.TEXT, text, FONT_CTRL)
            drawText(ctx, WatermarkFont.TEXT, text, x + w - valW, blockTop, FONT_CTRL, Theme.white)

            // track (vertical center of the lower half of the block)
            val ty = blockTop + valH + innerGap + knobR
            ctx.drawRoundedRect(trackX, ty - 1f, trackX + trackW, ty + 1f, 1f, Theme.track, null)
            val fx0 = trackX + trackW * (if (frac1 != null) frac0 else 0f)
            val fx1 = trackX + trackW * (frac1 ?: frac0)
            ctx.drawRoundedRect(fx0, ty - 1f, fx1, ty + 1f, 1f, Theme.lav, null)
            ctx.drawCircle(trackX + trackW * frac0, ty, knobR) { Theme.knob.argb }
            if (frac1 != null) {
                ctx.drawCircle(trackX + trackW * frac1, ty, knobR) { Theme.knob.argb }
            }

            // drag hit: the press CAPTURES this slider until the button is released,
            // so passing over another slider can never steal the drag.
            // Range sliders: the active handle (0 = min, 1 = max) is picked on the FIRST
            // application (the press position); when the drag then carries it PAST the
            // other handle, the drag is handed over to that handle (see
            // [transferRangeHandle]) instead of clamping dead.
            val applyFrac: (Float) -> Unit = when (value.valueType) {
                ValueType.FLOAT_RANGE, ValueType.INT_RANGE -> {
                    var handle = -1
                    { rawFrac ->
                        val frac = rawFrac.coerceIn(0f, 1f)
                        if (handle < 0) handle = pickRangeHandle(value, frac)
                        handle = transferRangeHandle(value, frac, handle)
                        applyRangeFrac(value, frac, handle)
                    }
                }
                else -> { rawFrac -> applySliderFrac(value, rawFrac.coerceIn(0f, 1f)) }
            }
            hits += Hit(trackX - 4f, y, trackX + trackW + 4f, y + rowH, inScroll = true) { button ->
                if (button == 0) {
                    activeSlider = SliderDrag(trackX, trackW, applyFrac)
                    true
                } else false
            }
        }
        return y + rowH
    }

    @Suppress("UNCHECKED_CAST")
    private fun applySliderFrac(value: RangedValue<*>, frac: Float) {
        when (value.valueType) {
            ValueType.FLOAT -> {
                val range = value.range as ClosedFloatingPointRange<Float>
                val raw = range.start + frac * (range.endInclusive - range.start)
                val v = (raw * 100).roundToInt() / 100f
                // skip no-op sets: change listeners / autosave must not fire 60/s for nothing
                if (v != value.get()) (value as RangedValue<Float>).set(v)
            }
            ValueType.INT -> {
                val range = value.range as IntRange
                val raw = range.first + frac * (range.last - range.first)
                val v = raw.roundToInt().coerceIn(range)
                if (v != value.get()) (value as RangedValue<Int>).set(v)
            }
            else -> Unit
        }
    }

    /** Current (start, end) handle positions of a range value in fraction space, or null if not a range. */
    @Suppress("UNCHECKED_CAST")
    private fun rangeFracs(value: RangedValue<*>): Pair<Float, Float>? = when (value.valueType) {
        ValueType.FLOAT_RANGE -> {
            val range = value.range as ClosedFloatingPointRange<Float>
            val cur = value.get() as ClosedFloatingPointRange<Float>
            fracOf(cur.start, range.start, range.endInclusive) to
                fracOf(cur.endInclusive, range.start, range.endInclusive)
        }
        ValueType.INT_RANGE -> {
            val range = value.range as IntRange
            val cur = value.get() as IntRange
            fracOf(cur.first.toFloat(), range.first.toFloat(), range.last.toFloat()) to
                fracOf(cur.last.toFloat(), range.first.toFloat(), range.last.toFloat())
        }
        else -> null
    }

    /**
     * Pass-through handle transfer for range drags: [applyRangeFrac] clamps each handle at
     * the other one, so when the drag carries the locked handle PAST the other, the drag is
     * handed over to that handle instead of clamping dead. Without this a collapsed range
     * (both handles together, e.g. `4..4` at the minimum) is undraggable — the press tie
     * always picks the clamped min handle — and crossing handles mid-drag feels like the
     * other one "steals" the drag. Cannot oscillate: after a transfer the drag position is
     * beyond the other handle, so the reverse condition is false until the handles meet again.
     */
    private fun transferRangeHandle(value: RangedValue<*>, frac: Float, handle: Int): Int {
        val (f0, f1) = rangeFracs(value) ?: return handle
        return if (handle == 0 && frac > f1) 1 else if (handle == 1 && frac < f0) 0 else handle
    }

    /** Which handle a range drag grabs: the nearer one in fraction space (min wins ties). */
    @Suppress("UNCHECKED_CAST")
    private fun pickRangeHandle(value: RangedValue<*>, frac: Float): Int {
        val (f0, f1) = rangeFracs(value) ?: return 0
        return if (abs(frac - f0) <= abs(frac - f1)) 0 else 1
    }

    /** Applies [frac] to the drag-locked [handle] (0 = min, 1 = max) of a range slider. */
    @Suppress("UNCHECKED_CAST")
    private fun applyRangeFrac(value: RangedValue<*>, frac: Float, handle: Int) {
        when (value.valueType) {
            ValueType.FLOAT_RANGE -> {
                val range = value.range as ClosedFloatingPointRange<Float>
                val cur = value.get() as ClosedFloatingPointRange<Float>
                val raw = range.start + frac * (range.endInclusive - range.start)
                val v = (raw * 100).roundToInt() / 100f
                val newRange = if (handle == 0) {
                    v.coerceAtMost(cur.endInclusive)..cur.endInclusive
                } else {
                    cur.start..v.coerceAtLeast(cur.start)
                }
                // ranges have no value equality - compare the endpoints before setting
                if (newRange.start != cur.start || newRange.endInclusive != cur.endInclusive) {
                    (value as RangedValue<ClosedFloatingPointRange<Float>>).set(newRange)
                }
            }
            ValueType.INT_RANGE -> {
                val range = value.range as IntRange
                val cur = value.get() as IntRange
                val v = (range.first + frac * (range.last - range.first)).roundToInt()
                val newRange = if (handle == 0) {
                    v.coerceAtMost(cur.last)..cur.last
                } else {
                    cur.first..v.coerceAtLeast(cur.first)
                }
                if (newRange.first != cur.first || newRange.last != cur.last) {
                    (value as RangedValue<IntRange>).set(newRange)
                }
            }
            else -> Unit
        }
    }

    /**
     * The option list under a dropdown field. Drawn at FULL height; the caller scissors
     * it to the animated reveal height. [borderT] lerps the list border rowBorder -> lav.
     * Rows get a subtle hover background (100 ms) and - for multi-choice lists - the
     * active background + selected dot lerp over PICK_SEC, keyed by "identityHash:tag".
     * [listWidth] > 0 pins the list to that width (right-aligned within [w]); [itemIcon]
     * draws a small preview to the left of each item's text (text shifts right for it).
     * [rowHeight] sets the item row height (the caller's reveal-height formula must use
     * the same value to keep the measure/draw contract).
     */
    @Suppress("LongParameterList")
    private fun drawSelectList(
        ctx: GuiGraphicsExtractor?, x: Float, y: Float, w: Float, mx: Float, my: Float,
        items: List<String>, isActive: (String) -> Boolean, onPick: (String) -> Unit,
        borderT: Float, keyPrefix: String, multi: Boolean,
        listWidth: Float = 0f,
        rowHeight: Float = 12f,
        itemIcon: ((ctx: GuiGraphicsExtractor, item: String, cx: Float, cy: Float) -> Unit)? = null,
    ): Float {
        val listW = if (listWidth > 0f) minOf(listWidth, w) else minOf(CTRL_W + 20f, w)
        val listX = x + w - listW
        val rowH = rowHeight
        val pad = 3f
        val listH = items.size * rowH + pad * 2

        if (ctx != null) {
            ctx.drawRoundedRect(
                listX, y, listX + listW, y + listH,
                6f, Theme.listBg, lerpColor(Theme.rowBorder, Theme.lav, borderT), 1f,
            )
            var ry = y + pad
            for (item in items) {
                val key = keyPrefix + item
                val active = isActive(item)
                // single-choice rows keep the binary look (the list closes on pick);
                // multi-choice rows lerp their selection feedback
                val pickT = if (multi) {
                    easeInOutCubic(listPickProgress[key] ?: 0f)
                } else {
                    if (active) 1f else 0f
                }
                val hovered = mx >= listX && mx <= listX + listW && my >= ry && my <= ry + rowH
                if (hovered) hoveredListKey = key
                val hoverT = easeInOutCubic(listHoverProgress[key] ?: 0f)

                val bgT = maxOf(pickT, hoverT * 0.55f)
                if (bgT > 0.01f) {
                    ctx.drawRoundedRect(
                        listX + pad, ry, listX + listW - pad, ry + rowH,
                        4f, Theme.listActive.alphaMul(bgT), null,
                    )
                }
                var textX = listX + pad + 6f
                if (itemIcon != null) {
                    itemIcon(ctx, item, listX + pad + 6f + 5f, ry + rowH / 2f)
                    textX += 14f
                }
                val textH = lineHeight(WatermarkFont.TEXT, FONT_CTRL)
                drawText(
                    ctx, WatermarkFont.TEXT, item,
                    textX, ry + (rowH - textH) / 2f, FONT_CTRL,
                    lerpColor(Theme.desc, Theme.white, pickT),
                )
                if (pickT > 0.01f) {
                    // small lavender dot marker on the right
                    ctx.drawCircle(listX + listW - pad - 6f, ry + rowH / 2f, 1.8f) {
                        Theme.lav.alphaMul(pickT).argb
                    }
                }

                hits += Hit(listX, ry, listX + listW, ry + rowH, inScroll = true) { button ->
                    if (button == 0) { onPick(item); true } else false
                }
                ry += rowH
            }
        }
        return y + listH
    }

    /**
     * Choice setting: a collapsed field showing the current value (or `k/n` for multi-choice).
     * RMB on the field expands/collapses the option list (LMB picks/toggles inside the list).
     * [t] is the eased open progress: the list renders under a scissor of fullH * t and the
     * returned height follows the same value in BOTH passes; the chevron morphs with t.
     */
    @Suppress("LongParameterList")
    private fun drawDropdownRow(
        ctx: GuiGraphicsExtractor?, name: String, label: String, t: Float,
        x: Float, y: Float, w: Float, mx: Float, my: Float,
        value: Value<*>, items: List<String>, multi: Boolean,
        isActive: (String) -> Boolean,
        onToggle: () -> Unit, onPick: (String) -> Unit,
    ): Float {
        val nameH = lineHeight(WatermarkFont.TEXT, FONT_SET)
        val fieldH = 14f
        val rowH = maxOf(nameH, fieldH)
        val fieldW = minOf(CTRL_W + 20f, w * 0.6f)
        val fx = x + w - fieldW

        if (ctx != null) {
            drawText(ctx, WatermarkFont.TEXT, name, x, y + (rowH - nameH) / 2f, FONT_SET, Theme.white)

            val fy = y + (rowH - fieldH) / 2f
            val outline = lerpColor(Theme.rowBorder, Theme.lav, t)
            ctx.drawRoundedRect(fx, fy, fx + fieldW, fy + fieldH, 4f, Theme.listBg, outline, 1f)

            val textH = lineHeight(WatermarkFont.TEXT, FONT_CTRL)
            drawText(ctx, WatermarkFont.TEXT, label, fx + 6f, fy + (fieldH - textH) / 2f, FONT_CTRL, Theme.white)

            // chevron morph: vertex-lerp between the down (t=0) and up (t=1) triangle
            val chx = fx + fieldW - 9f
            val chy = fy + fieldH / 2f
            val sideY = chy - 1.5f + 3f * t
            val tipY = chy + 2f - 4f * t
            ctx.drawTriangle(chx - 3f, sideY, chx + 3f, sideY, chx, tipY, Theme.desc)

            hits += Hit(fx, fy, fx + fieldW, fy + fieldH, inScroll = true) { button ->
                if (button == 1) { onToggle(); true } else false
            }
        }

        var cy = y + rowH
        if (t > 0.001f) {
            val listTop = cy + 3f * t
            val fullH = items.size * 12f + 6f // select list: rows + 2 * pad
            val shownH = fullH * t
            if (ctx != null && shownH > 1f) {
                // floor(origin) / ceil(end): no pixel row lost to truncation
                val cx0 = floor(toRealX(x).toDouble())
                val cy0 = floor(toRealY(listTop).toDouble())
                val clip = ScreenRectangle(
                    cx0.toInt(), cy0.toInt(),
                    (ceil(toRealX(x + w).toDouble()) - cx0).toInt(),
                    (ceil(toRealY(listTop + shownH).toDouble()) - cy0).toInt().coerceAtLeast(1),
                )
                ctx.scissorStack.push(clip)
                try {
                    // hits below the animated scissor bottom are not clickable yet
                    val hitMark = hits.size
                    drawSelectList(
                        ctx, x, listTop, w, mx, my, items, isActive, onPick,
                        borderT = t, keyPrefix = System.identityHashCode(value).toString() + ":",
                        multi = multi,
                    )
                    if (t < 1f) {
                        for (i in hitMark until hits.size) {
                            hits[i].clipBottom = listTop + shownH
                        }
                    }
                } finally {
                    ctx.scissorStack.pop()
                }
            }
            cy = listTop + shownH
        }
        return cy
    }

    private fun drawBadgeRow(
        ctx: GuiGraphicsExtractor?, name: String, label: String, highlighted: Boolean,
        x: Float, y: Float, w: Float, onClick: () -> Unit,
    ): Float {
        val nameH = lineHeight(WatermarkFont.TEXT, FONT_SET)
        val badgeH = 13f
        val rowH = maxOf(nameH, badgeH)

        if (ctx != null) {
            drawText(ctx, WatermarkFont.TEXT, name, x, y + (rowH - nameH) / 2f, FONT_SET, Theme.white)

            val textW = textWidth(WatermarkFont.TEXT, label, FONT_CTRL)
            val badgeW = textW + 12f
            val bx = x + w - badgeW
            val byy = y + (rowH - badgeH) / 2f
            val bg = if (highlighted) Theme.lav else Theme.badge
            val fg = if (highlighted) Theme.lavDark else Theme.white
            ctx.drawRoundedRect(bx, byy, bx + badgeW, byy + badgeH, 4f, bg, null)
            val textH = lineHeight(WatermarkFont.TEXT, FONT_CTRL)
            drawText(ctx, WatermarkFont.TEXT, label, bx + 6f, byy + (badgeH - textH) / 2f, FONT_CTRL, fg)

            hits += Hit(bx, byy, bx + badgeW, byy + badgeH, inScroll = true) { button ->
                if (button == 0) { onClick(); true } else false
            }
        }
        return y + rowH
    }

    private fun drawTextField(ctx: GuiGraphicsExtractor?, value: Value<*>, x: Float, y: Float, w: Float): Float {
        val nameH = lineHeight(WatermarkFont.TEXT, FONT_SET)
        val fieldH = 14f
        val rowH = maxOf(nameH, fieldH)
        val fieldW = minOf(CTRL_W, w * 0.55f)
        val fx = x + w - fieldW

        if (ctx != null) {
            drawText(ctx, WatermarkFont.TEXT, value.name, x, y + (rowH - nameH) / 2f, FONT_SET, Theme.white)

            val focused = focusedField === value
            val current = if (focused) editBuffer else fieldTextOf(value)
            val fy = y + (rowH - fieldH) / 2f
            val outline = if (focused) Theme.lav else Theme.rowBorder
            ctx.drawRoundedRect(fx, fy, fx + fieldW, fy + fieldH, 5f, Theme.field, outline, 1f)

            val caret = if (focused && System.currentTimeMillis() / 500 % 2 == 0L) "_" else ""
            var display = current + caret
            // clip from the left so the caret stays visible. Font width is additive per
            // glyph, so walk ONCE from the end accumulating widths, then one substring
            // (the old substring-per-char loop was O(n^2) allocs + width lookups).
            val maxTextW = fieldW - 8f
            if (display.length > 1 && textWidth(WatermarkFont.TEXT, display, FONT_CTRL) > maxTextW) {
                var start = display.length
                var acc = 0f
                while (start > 1) {
                    val cw = textWidth(WatermarkFont.TEXT, display[start - 1].toString(), FONT_CTRL)
                    if (acc + cw > maxTextW) break
                    acc += cw
                    start--
                }
                if (start == display.length) start = display.length - 1 // keep at least one char
                display = display.substring(start)
            }
            val textH = lineHeight(WatermarkFont.TEXT, FONT_CTRL)
            val color = if (current.isEmpty() && !focused) Theme.dim else Theme.white
            drawText(ctx, WatermarkFont.TEXT, display, fx + 4f, fy + (fieldH - textH) / 2f, FONT_CTRL, color)

            hits += Hit(fx, fy, fx + fieldW, fy + fieldH, inScroll = true) { button ->
                if (button == 0) {
                    beginEdit(value)
                    true
                } else false
            }
        }
        return y + rowH
    }

    /** The editable string representation of a TEXT value (String or Regex). */
    private fun fieldTextOf(value: Value<*>): String = when (val raw = value.get()) {
        is String -> raw
        is Regex -> raw.pattern
        else -> raw.toString()
    }

    private fun beginEdit(value: Value<*>) {
        commitEdit()
        focusedField = value
        editBuffer = fieldTextOf(value)
        pendingBind = null
        pendingKey = null
        searchFocused = false
    }

    /** Writes the edit buffer back into the value; invalid regex keeps the old value. */
    @Suppress("UNCHECKED_CAST")
    private fun commitEdit() {
        val value = focusedField ?: return
        focusedField = null
        try {
            // skip the set() when nothing changed - listeners/autosave would fire for nothing
            when (val cur = value.get()) {
                is String -> if (editBuffer != cur) (value as Value<String>).set(editBuffer)
                is Regex -> if (editBuffer != cur.pattern) (value as Value<Regex>).set(Regex(editBuffer))
                else -> Unit
            }
        } catch (e: Throwable) {
            logger.warn("LeetClickGui: could not apply text for ${value.name}: ${e.message}")
        }
    }

    private fun cancelEdit() {
        focusedField = null
    }

    // - Color setting: swatch row + full HSV/alpha picker -

    private fun pickerStateOf(value: Value<Color4b>): FloatArray = pickerState.getOrPut(value) {
        val c = value.get()
        val hsb = Color.RGBtoHSB(c.r, c.g, c.b, null)
        floatArrayOf(hsb[0], hsb[1], hsb[2])
    }

    @Suppress("LongMethod")
    private fun drawColorSetting(ctx: GuiGraphicsExtractor?, value: Value<Color4b>, x: Float, y: Float, w: Float): Float {
        val color = value.get()
        val t = easeInOutCubic(pickerProgress[value] ?: 0f)
        val nameH = lineHeight(WatermarkFont.TEXT, FONT_SET)
        val rowH = maxOf(nameH, 10f)

        if (ctx != null) {
            drawText(ctx, WatermarkFont.TEXT, value.name, x, y + (rowH - nameH) / 2f, FONT_SET, Theme.white)

            // hex + alpha percentage, so alpha changes give instant feedback in the row
            val hex = "#%02X%02X%02X %d%%".format(color.r, color.g, color.b, color.a * 100 / 255)
            val hexW = textWidth(WatermarkFont.TEXT, hex, FONT_CTRL)
            val hexH = lineHeight(WatermarkFont.TEXT, FONT_CTRL)
            drawText(ctx, WatermarkFont.TEXT, hex, x + w - hexW, y + (rowH - hexH) / 2f, FONT_CTRL, Theme.desc)

            val cx = x + w - hexW - 10f
            ctx.drawCircle(cx, y + rowH / 2f, 4.2f) { Color4b(color.r, color.g, color.b, 255).argb }

            hits += Hit(x, y, x + w, y + rowH, inScroll = true) { button ->
                if (button == 0 || button == 1) {
                    if (value in openPickers) {
                        openPickers.remove(value)
                    } else {
                        openPickers.add(value)
                        pickerState.remove(value) // re-sync from the current color
                        pickerStateOf(value)
                    }
                    true
                } else false
            }
        }
        // picker open/close reveal: the body renders under a scissor of fullH * ease(t)
        // and the returned height follows the same value in BOTH passes
        if (t <= 0.001f) return y + rowH

        // picker body (uniform SET_GAP offsets between all picker elements)
        val state = pickerStateOf(value)
        val svH = 46f
        val barH = 8f
        val bodyTop = y + rowH
        val svTop = y + rowH + SET_GAP
        val hueTop = svTop + svH + SET_GAP
        val alphaTop = hueTop + barH + SET_GAP
        val fullH = (alphaTop + barH) - bodyTop
        val shownH = fullH * t

        if (ctx != null && shownH > 1f) {
            // floor(origin) / ceil(end): no pixel row lost to truncation
            val cx0 = floor(toRealX(x).toDouble())
            val cy0 = floor(toRealY(bodyTop).toDouble())
            val clip = ScreenRectangle(
                cx0.toInt(), cy0.toInt(),
                (ceil(toRealX(x + w).toDouble()) - cx0).toInt(),
                (ceil(toRealY(bodyTop + shownH).toDouble()) - cy0).toInt().coerceAtLeast(1),
            )
            ctx.scissorStack.push(clip)
            try {
                // hits below the animated scissor bottom are not clickable yet
                val hitMark = hits.size
                // saturation/value area (grid of smoothly interpolated quads)
                drawSvArea(ctx, x, svTop, w, svH, state[0])
                val knobX = x + state[1] * w
                val knobY = svTop + (1f - state[2]) * svH
                ctx.drawCircle(knobX, knobY, 3.4f) { Theme.white.argb }
                ctx.drawCircle(knobX, knobY, 2.1f) { Color4b(color.r, color.g, color.b, 255).argb }

                hits += Hit(x, svTop, x + w, svTop + svH, inScroll = true) { button ->
                    if (button == 0) {
                        pointerDrag = PointerDrag { px, py ->
                            val st = pickerStateOf(value)
                            val s = ((px - x) / w).coerceIn(0f, 1f)
                            val v = (1f - (py - svTop) / svH).coerceIn(0f, 1f)
                            if (s != st[1] || v != st[2]) { // apply only on real change
                                st[1] = s
                                st[2] = v
                                value.set(Color4b.ofHSB(st[0], st[1], st[2], value.get().a / 255f))
                            }
                        }
                        true
                    } else false
                }

                // hue bar (rounded: the knob is set at the bar center line, so corner
                // rounding never affects the selectable range)
                drawHueBar(ctx, x, hueTop, w, barH)
                val hueX = x + state[0] * w
                ctx.drawCircle(hueX, hueTop + barH / 2f, 3.2f) { Theme.white.argb }
                ctx.drawCircle(hueX, hueTop + barH / 2f, 2f) { Color4b.ofHSB(state[0], 1f, 1f).argb }

                hits += Hit(x, hueTop, x + w, hueTop + barH, inScroll = true) { button ->
                    if (button == 0) {
                        pointerDrag = PointerDrag { px, _ ->
                            val st = pickerStateOf(value)
                            val h = ((px - x) / w).coerceIn(0f, 0.9999f)
                            if (h != st[0]) { // apply only on real change
                                st[0] = h
                                value.set(Color4b.ofHSB(st[0], st[1], st[2], value.get().a / 255f))
                            }
                        }
                        true
                    } else false
                }

                // alpha bar (rounded, same as the hue bar)
                ctx.drawRoundedRect(x, alphaTop, x + w, alphaTop + barH, 3f, Theme.field, Theme.rowBorder, 1f)
                drawAlphaGradient(ctx, x + 1f, alphaTop + 1f, w - 2f, barH - 2f, color)
                val aX = x + (color.a / 255f) * w
                ctx.drawCircle(aX.coerceIn(x + 2f, x + w - 2f), alphaTop + barH / 2f, 3.2f) { Theme.white.argb }
                ctx.drawCircle(aX.coerceIn(x + 2f, x + w - 2f), alphaTop + barH / 2f, 2f) { color.argb }

                hits += Hit(x, alphaTop, x + w, alphaTop + barH, inScroll = true) { button ->
                    if (button == 0) {
                        pointerDrag = PointerDrag { px, _ ->
                            val a = (((px - x) / w).coerceIn(0f, 1f) * 255f).roundToInt()
                            if (a != value.get().a) { // apply only on real change
                                value.set(value.get().with(a = a))
                            }
                        }
                        true
                    } else false
                }
                if (t < 1f) {
                    for (i in hitMark until hits.size) {
                        hits[i].clipBottom = bodyTop + shownH
                    }
                }
            } finally {
                ctx.scissorStack.pop()
            }
        }
        return bodyTop + shownH
    }

    /** Smooth saturation (x) / brightness (y) gradient at [hue], tessellated for fidelity. */
    private fun drawSvArea(ctx: GuiGraphicsExtractor, x: Float, y: Float, w: Float, h: Float, hue: Float) {
        val cols = 12
        val rows = 6
        ctx.drawCustomElement(bounds = ctx.getBoundsXYWH(x, y, w, h)) { pose ->
            for (row in 0 until rows) {
                for (col in 0 until cols) {
                    val x0 = x + w * col / cols
                    val x1 = x + w * (col + 1) / cols
                    val y0 = y + h * row / rows
                    val y1 = y + h * (row + 1) / rows
                    val s0 = col.toFloat() / cols
                    val s1 = (col + 1f) / cols
                    val v0 = 1f - row.toFloat() / rows
                    val v1 = 1f - (row + 1f) / rows
                    val c00 = Color4b.ofHSB(hue, s0, v0).argb
                    val c01 = Color4b.ofHSB(hue, s0, v1).argb
                    val c11 = Color4b.ofHSB(hue, s1, v1).argb
                    val c10 = Color4b.ofHSB(hue, s1, v0).argb
                    addVertexWith2DPose(pose, x0, y0).setColor(c00)
                    addVertexWith2DPose(pose, x0, y1).setColor(c01)
                    addVertexWith2DPose(pose, x1, y1).setColor(c11)
                    addVertexWith2DPose(pose, x1, y0).setColor(c10)
                }
            }
        }
        ctx.drawQuad(x, y, x + w, y + h, null, Theme.rowBorder)
    }

    private fun drawHueBar(ctx: GuiGraphicsExtractor, x: Float, y: Float, w: Float, h: Float) {
        ctx.drawSweepRoundedRect(x, y, x + w, y + h, 3f, columns = 24) { fraction ->
            Color4b.ofHSB(fraction.coerceAtMost(0.999f), 1f, 1f).argb
        }
        ctx.drawRoundedRect(x, y, x + w, y + h, 3f, null, Theme.rowBorder, 1f)
    }

    private fun drawAlphaGradient(ctx: GuiGraphicsExtractor, x: Float, y: Float, w: Float, h: Float, color: Color4b) {
        ctx.drawSweepRoundedRect(x, y, x + w, y + h, 2.5f, columns = 16) { fraction ->
            color.with(a = (fraction * 255f).toInt().coerceIn(0, 255)).argb
        }
    }

    // - Helpers -

    private fun fracOf(v: Float, min: Float, max: Float): Float =
        if (max <= min) 0f else ((v - min) / (max - min)).coerceIn(0f, 1f)

    private fun String.suffixText(): String = if (isBlank()) "" else " $this"

    private val keyNameCache = HashMap<InputConstants.Key, String>()

    private fun keyDisplayName(key: InputConstants.Key): String = keyNameCache.getOrPut(key) {
        if (key == InputConstants.UNKNOWN) {
            "None"
        } else {
            key.name.split('.').drop(2).joinToString("_").uppercase().ifEmpty { key.name }
        }
    }

    private val wrapCache = HashMap<Long, List<String>>()
    private var wrapCacheDensity = 0f

    private fun wrapText(text: String, px: Float, maxWidth: Float): List<String> {
        if (wrapCacheDensity != density) {
            wrapCache.clear()
            wrapCacheDensity = density
        }
        val key = (text.hashCode().toLong() shl 32) or
            ((px * 10).toInt().toLong() shl 16) or
            (maxWidth.toInt().toLong() and 0xFFFF)
        wrapCache[key]?.let { return it }

        val words = text.split(' ')
        val lines = ArrayList<String>(2)
        val sb = StringBuilder()
        for (word in words) {
            val candidate = if (sb.isEmpty()) word else "$sb $word"
            if (textWidth(WatermarkFont.TEXT, candidate, px) <= maxWidth || sb.isEmpty()) {
                sb.setLength(0); sb.append(candidate)
            } else {
                lines.add(sb.toString())
                sb.setLength(0); sb.append(word)
            }
        }
        if (sb.isNotEmpty()) lines.add(sb.toString())
        if (wrapCache.size > 512) wrapCache.clear()
        wrapCache[key] = lines
        return lines
    }

    // - Input -

    override fun mouseClicked(click: MouseButtonEvent, doubled: Boolean): Boolean {
        if (isClosing) return true
        // a new press must never re-target an active drag
        if (activeSlider != null || pointerDrag != null) return true

        // bind capture swallows the click: the clicked mouse button becomes the new bind
        // (action + modifiers preserved) instead of firing the widget under the cursor
        pendingBind?.let { bind ->
            bind.set(bind.get().copy(boundKey = InputConstants.Type.MOUSE.getOrCreate(click.button())))
            pendingBind = null
            return true
        }
        // key capture is keyboard-only; clicks during it must not fire widgets either
        if (pendingKey != null) return true

        val mx = toVirtualX(click.x.toFloat())
        val my = toVirtualY(click.y.toFloat())
        val button = click.button()

        // click outside of focus targets clears them (pending text is committed)
        searchFocused = false
        commitEdit()

        for (hit in hits.asReversed()) {
            if (!hit.contains(mx, my)) continue
            if (hit.inScroll && (my < viewTop || my > viewBottom)) continue
            if (my > hit.clipBottom) continue // scissored away by the collapse animation
            if (hit.onClick(button)) {
                // seed captured drags with the press position immediately
                activeSlider?.let { it.update(((mx - it.trackX) / it.trackW).coerceIn(0f, 1f)) }
                pointerDrag?.update(mx, my)
                return true
            }
        }
        return super.mouseClicked(click, doubled)
    }

    override fun mouseReleased(click: MouseButtonEvent): Boolean {
        // only the button that started the capture (LMB) ends it
        if (click.button() == 0) {
            activeSlider = null
            pointerDrag = null
        }
        return super.mouseReleased(click)
    }

    override fun mouseDragged(click: MouseButtonEvent, offsetX: Double, offsetY: Double): Boolean {
        if (click.button() == 0) {
            activeSlider?.let { slider ->
                val vx = toVirtualX(click.x.toFloat())
                slider.update(((vx - slider.trackX) / slider.trackW).coerceIn(0f, 1f))
                return true
            }
            pointerDrag?.let { drag ->
                drag.update(toVirtualX(click.x.toFloat()), toVirtualY(click.y.toFloat()))
                return true
            }
        }
        return super.mouseDragged(click, offsetX, offsetY)
    }

    override fun mouseScrolled(
        mouseX: Double, mouseY: Double,
        horizontalAmount: Double, verticalAmount: Double,
    ): Boolean {
        if (isClosing) return true

        // Ctrl + wheel: zoom the whole GUI, anchored to the screen center.
        val window = mc.window
        val ctrlDown = InputConstants.isKeyDown(window, GLFW.GLFW_KEY_LEFT_CONTROL) ||
            InputConstants.isKeyDown(window, GLFW.GLFW_KEY_RIGHT_CONTROL)
        if (ctrlDown) {
            uiScale = (uiScale + verticalAmount.toFloat() * 0.08f).coerceIn(0.5f, 1.6f)
            return true
        }

        // smooth scroll: the wheel moves the TARGET; drawGui eases scrollY towards it
        scrollTarget = (scrollTarget - verticalAmount.toFloat() * 24f).coerceIn(0f, maxScroll())
        return true
    }

    private fun maxScroll(): Float = (contentHeight - (viewBottom - viewTop)).coerceAtLeast(0f)

    override fun keyPressed(input: KeyEvent): Boolean {
        if (isClosing) return true
        val key = input.key

        // key binding capture (copy() keeps the existing action + modifiers)
        pendingBind?.let { bind ->
            val old = bind.get()
            when (key) {
                // ESC cancels the capture, the old bind stays
                GLFW.GLFW_KEY_ESCAPE -> Unit
                // Delete/Backspace unbinds
                GLFW.GLFW_KEY_DELETE, GLFW.GLFW_KEY_BACKSPACE ->
                    bind.set(old.copy(boundKey = InputConstants.UNKNOWN))
                else -> bind.set(old.copy(boundKey = InputConstants.Type.KEYSYM.getOrCreate(key)))
            }
            pendingBind = null
            return true
        }
        pendingKey?.let { keyValue ->
            if (key == GLFW.GLFW_KEY_ESCAPE) {
                keyValue.set(InputConstants.UNKNOWN)
            } else {
                keyValue.set(InputConstants.Type.KEYSYM.getOrCreate(key))
            }
            pendingKey = null
            return true
        }

        // text field editing (buffer-based; commit on Enter, cancel on Escape)
        if (focusedField != null) {
            when (key) {
                GLFW.GLFW_KEY_BACKSPACE -> if (editBuffer.isNotEmpty()) editBuffer = editBuffer.dropLast(1)
                GLFW.GLFW_KEY_ENTER -> commitEdit()
                GLFW.GLFW_KEY_ESCAPE -> cancelEdit()
            }
            return true
        }

        // search
        if (searchFocused) {
            when (key) {
                GLFW.GLFW_KEY_BACKSPACE -> {
                    if (searchQuery.isNotEmpty()) searchQuery = searchQuery.dropLast(1)
                    return true
                }
                GLFW.GLFW_KEY_ESCAPE -> {
                    searchQuery = ""
                    searchFocused = false
                    // clearing the search replays the category content intro
                    categorySwitchedAt = System.currentTimeMillis()
                    return true
                }
                GLFW.GLFW_KEY_ENTER -> {
                    searchFocused = false
                    return true
                }
            }
            return true
        }

        if (key == GLFW.GLFW_KEY_ESCAPE) {
            startClose()
            return true
        }

        return super.keyPressed(input)
    }

    override fun charTyped(input: CharacterEvent): Boolean {
        if (isClosing) return true
        val codepoint = input.codepoint()
        // skip non-BMP codepoints: the font atlas only bakes ASCII + Cyrillic anyway, and
        // toChar() would truncate a surrogate pair into a corrupt lone half
        if (codepoint > 0xFFFF) return false
        val ch = codepoint.toChar()
        if (ch.isISOControl()) return false

        focusedField?.let {
            editBuffer += ch
            return true
        }
        if (searchFocused) {
            searchQuery += ch
            return true
        }
        return super.charTyped(input)
    }

    override fun isPauseScreen(): Boolean = false
}
