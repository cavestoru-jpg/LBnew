/*
 * This file is part of LiquidBounce (https://github.com/CCBlueX/LiquidBounce)
 *
 * Shared visual constants for the SystemDLC render ports (TntTimer, ItemColor,
 * ItemNametag, ItemRadius, ItemTracker, and the NameTags second mode). The
 * SystemDLC client draws every plate against ONE `ThemeConfig` palette and a single
 * `DistanceScale` curve; this object reproduces both 1:1 so the ported modules share
 * the exact colors/scaling instead of each re-deriving them.
 *
 * Palette values are copied verbatim from `client/enums/ThemePalette.java`
 * (INSTANCE = light, INSTANCE2 = dark; success #86EFAC is shared). The original
 * cross-fades between the two over 0.35s on a theme switch; we expose a single
 * [dark] flag (their client has one active theme at a time — default dark, which is
 * what the module screenshots use). DistanceScale mirrors `client/util/DistanceScale.java`.
 */
package net.ccbluex.liquidbounce.features.module.modules.render.systemdlc

import net.ccbluex.liquidbounce.render.engine.type.Color4b

/**
 * The SystemDLC 11-slot theme palette + distance scaling, shared by every ported
 * render plate. Colors are ARGB, exact from the source. Use [dark] to pick the theme
 * (default `true`); flip it if a module wants to expose a light/dark toggle.
 */
object SystemDlcTheme {

    /** Which of the two source palettes is active (INSTANCE2 = dark). */
    @JvmField
    var dark: Boolean = true

    // --- light palette (ThemePalette.INSTANCE) ---
    private val LIGHT_BACKGROUND = Color4b(0xFFFFFFFF.toInt())
    private val LIGHT_SURFACE = Color4b(0xFFFAFAFA.toInt())
    private val LIGHT_ELEVATED = Color4b(0xFFF5F5F5.toInt())
    private val LIGHT_BORDER = Color4b(0xFFE5E5E5.toInt())
    private val LIGHT_MUTED_FG = Color4b(0xFF737373.toInt())
    private val LIGHT_PRIMARY = Color4b(0xFF171717.toInt())
    private val LIGHT_FOREGROUND = Color4b(0xFF0A0A0A.toInt())
    private val LIGHT_WARNING = Color4b(0xFFFCD34D.toInt())
    private val LIGHT_CAUTION = Color4b(0xFFFDBA74.toInt())
    private val LIGHT_DANGER = Color4b(0xFFFCA5A5.toInt())

    // --- dark palette (ThemePalette.INSTANCE2) ---
    private val DARK_BACKGROUND = Color4b(0xFF0A0A0A.toInt())
    private val DARK_SURFACE = Color4b(0xFF171717.toInt())
    private val DARK_ELEVATED = Color4b(0xFF262626.toInt())
    private val DARK_BORDER = Color4b(0xFF404040.toInt())
    private val DARK_MUTED_FG = Color4b(0xFFA1A1A1.toInt())
    private val DARK_PRIMARY = Color4b(0xFFFAFAFA.toInt())
    private val DARK_FOREGROUND = Color4b(0xFFFAFAFA.toInt())
    private val DARK_WARNING = Color4b(0xFFB45309.toInt())
    private val DARK_CAUTION = Color4b(0xFFC2410C.toInt())
    private val DARK_DANGER = Color4b(0xFFB91C1C.toInt())

    /** success/accent is shared across both themes (#86EFAC). */
    @JvmField
    val SUCCESS = Color4b(0xFF86EFAC.toInt())

    /** default shadow tint (Theme.value322 = 0x1A000000). */
    @JvmField
    val SHADOW = Color4b(0x1A000000)

    fun background(): Color4b = if (dark) DARK_BACKGROUND else LIGHT_BACKGROUND
    fun surface(): Color4b = if (dark) DARK_SURFACE else LIGHT_SURFACE
    fun elevated(): Color4b = if (dark) DARK_ELEVATED else LIGHT_ELEVATED
    fun border(): Color4b = if (dark) DARK_BORDER else LIGHT_BORDER
    fun mutedFg(): Color4b = if (dark) DARK_MUTED_FG else LIGHT_MUTED_FG
    fun primary(): Color4b = if (dark) DARK_PRIMARY else LIGHT_PRIMARY
    fun foreground(): Color4b = if (dark) DARK_FOREGROUND else LIGHT_FOREGROUND
    fun success(): Color4b = SUCCESS
    fun warning(): Color4b = if (dark) DARK_WARNING else LIGHT_WARNING
    fun caution(): Color4b = if (dark) DARK_CAUTION else LIGHT_CAUTION
    fun danger(): Color4b = if (dark) DARK_DANGER else LIGHT_DANGER

    /**
     * Scale the alpha channel of [color] by [factor] (clamped 0..1), keeping RGB.
     * Mirrors `Theme.getIntByIntFloat` / `MathUtil.getIntByFloatInt2`.
     */
    fun withAlphaFactor(color: Color4b, factor: Float): Color4b {
        val f = factor.coerceIn(0f, 1f)
        return Color4b(color.r, color.g, color.b, (color.a * f).toInt().coerceIn(0, 255))
    }

    /**
     * World-distance -> screen-size scale, verbatim from `DistanceScale.java`:
     * `clamp(distance * 0.0025, 0.02, 0.1) * base`.
     */
    fun distanceScale(distance: Double, base: Float): Float {
        val f = (distance * 0.0025).toFloat().coerceIn(0.02f, 0.1f)
        return f * base
    }
}
