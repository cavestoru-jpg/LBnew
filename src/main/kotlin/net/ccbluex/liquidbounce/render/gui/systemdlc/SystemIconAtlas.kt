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

package net.ccbluex.liquidbounce.render.gui.systemdlc

import com.google.gson.JsonParser
import com.mojang.blaze3d.systems.RenderSystem
import com.mojang.blaze3d.textures.FilterMode
import net.ccbluex.liquidbounce.LiquidBounce
import net.ccbluex.liquidbounce.utils.client.logger
import net.ccbluex.liquidbounce.utils.render.asTexture
import net.ccbluex.liquidbounce.utils.render.toNativeImage
import net.minecraft.client.gui.render.TextureSetup
import net.minecraft.client.renderer.texture.DynamicTexture
import java.awt.BasicStroke
import java.awt.Color
import java.awt.RenderingHints
import java.awt.geom.Path2D
import java.awt.image.BufferedImage
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Rasterized icon atlas for the ported SystemDLC vector icon set.
 *
 * Their client draws these icons through an SVG fragment shader (`svg.fsh`) fed by a per-element
 * uniform path array. This fork's GUI is vertex-attribute batched via `GuiGraphicsExtractor` and has
 * no such shader, so instead the icons are **rasterized once with Java2D** into a single texture
 * atlas at load time and drawn as tinted textured quads through the existing GUI textured path
 * (mirror of [net.ccbluex.liquidbounce.features.module.modules.render.clickgui] `Icons` and
 * [net.ccbluex.liquidbounce.render.engine.font.hud.HudFont]).
 *
 * Each icon's SVG path-`d` string(s) are parsed into a [java.awt.geom.Path2D] and rendered WHITE on a
 * transparent cell (so the GUI's vertex-color multiply tints them at draw time), supersampled by [SS]
 * for smooth thin strokes then box-downscaled to a [CELL]-sized cell that preserves the icon's native
 * aspect ratio (`width`/`height`). All cells are shelf-packed into one atlas, uploaded as a
 * `NativeImage -> DynamicTexture -> TextureSetup` with LINEAR clamp filtering.
 *
 * GL resources are created lazily on the render thread ([ensureReady]); never touch them off-thread.
 *
 * Supported SVG path commands: `M/m L/l H/h V/v C/c S/s Q/q T/t Z/z`. Arc (`A/a`) is not present in
 * the ported set and falls back to a straight line to the arc endpoint (logged once).
 */
object SystemIconAtlas {

    /** Final per-icon cell size (px) for the icon's larger axis. Downscaled from [SS]x this. */
    private const val CELL = 64

    /** Supersampling factor for antialiased thin strokes; the hires render is box-averaged down. */
    private const val SS = 4

    /**
     * Stroke-weight bold factor. The SystemDLC client renders these icons crisply through its SVG
     * fragment shader at the exact draw size; our raster-into-atlas path instead downsamples a fixed
     * [CELL]-px cell to the (smaller) GUI draw size with LINEAR filtering, which softens+thins a native
     * 1-unit stroke into a faint sub-pixel line. Widening the stroke here compensates so the drawn icon
     * reads at the intended weight rather than "too thin". Only affects stroked (non-filled) icons.
     */
    private const val STROKE_BOLD = 1.6

    /** Minimum stroke width in FINAL cell px, so a thin stroke never fades below a visible line. */
    private const val MIN_STROKE_CELL_PX = 1.4

    /** Transparent gutter (atlas px) between packed cells so LINEAR filtering never bleeds neighbors. */
    private const val PAD = 2

    private const val RESOURCE_DIR = "icons/system"

    /** Atlas UV rect + rasterized cell pixel size (for aspect-preserving draw). */
    class Sprite(
        val u0: Float,
        val v0: Float,
        val u1: Float,
        val v1: Float,
        val pxW: Int,
        val pxH: Int,
    )

    private var atlasTexture: DynamicTexture? = null
    private var atlasSetup: TextureSetup? = null
    private val sprites = HashMap<SystemIcon, Sprite>()

    private var ready = false
    private var failed = false
    private var warnedArc = false

    /** Number of icons whose geometry rasterized to a non-empty cell in the last successful build. */
    var rasterizedCount = 0
        private set

    /** Total icons the last successful build attempted (= number of enum entries with a JSON). */
    var attemptedCount = 0
        private set

    /** Lazily builds the atlas on the calling (render) thread. Returns false if unavailable. */
    fun ensureReady(): Boolean {
        if (ready) return true
        if (failed) return false
        return try {
            build()
            ready = true
            true
        } catch (e: Throwable) {
            failed = true
            logger.error("SystemIconAtlas: failed to build atlas", e)
            false
        }
    }

    /** The atlas [TextureSetup], or null if the atlas is unavailable. */
    fun setup(): TextureSetup? = if (ensureReady()) atlasSetup else null

    /** The packed sprite for [icon], or null if the atlas is unavailable / the icon was dropped. */
    fun sprite(icon: SystemIcon): Sprite? = if (ensureReady()) sprites[icon] else null

    // ------------------------------------------------------------------------------------------------
    // Atlas generation (render thread)
    // ------------------------------------------------------------------------------------------------

    private class Raster(val icon: SystemIcon, val image: BufferedImage)

    private fun build() {
        sprites.clear()
        val rasters = ArrayList<Raster>(SystemIcon.entries.size)
        var attempted = 0
        var clean = 0
        for (icon in SystemIcon.entries) {
            attempted++
            val spec = try {
                loadSpec(icon)
            } catch (e: Throwable) {
                logger.warn("SystemIconAtlas: failed to load '${icon.iconName}'", e)
                continue
            }
            val image = try {
                rasterize(spec)
            } catch (e: Throwable) {
                logger.warn("SystemIconAtlas: failed to rasterize '${icon.iconName}'", e)
                continue
            }
            if (image == null) {
                logger.warn("SystemIconAtlas: '${icon.iconName}' produced an empty cell")
                continue
            }
            rasters.add(Raster(icon, image))
            clean++
        }
        attemptedCount = attempted
        rasterizedCount = clean

        if (rasters.isEmpty()) {
            error("no icons rasterized")
        }

        // Shelf-pack: tallest cells first for a tighter atlas.
        rasters.sortByDescending { it.image.height }
        val maxCellW = rasters.maxOf { it.image.width }
        val totalArea = rasters.sumOf { (it.image.width + PAD).toLong() * (it.image.height + PAD) }
        val atlasW = max((sqrt(totalArea.toDouble()) * 1.2).toInt(), maxCellW + 2 * PAD)
            .coerceIn(64, 4096)

        data class Placed(val icon: SystemIcon, val image: BufferedImage, val x: Int, val y: Int)

        val placed = ArrayList<Placed>(rasters.size)
        var cx = PAD
        var cy = PAD
        var rowH = 0
        for (r in rasters) {
            if (cx + r.image.width + PAD > atlasW) {
                cx = PAD
                cy += rowH + PAD
                rowH = 0
            }
            placed.add(Placed(r.icon, r.image, cx, cy))
            cx += r.image.width + PAD
            rowH = max(rowH, r.image.height)
        }
        val atlasH = (cy + rowH + PAD).coerceIn(64, 4096)

        val atlas = BufferedImage(atlasW, atlasH, BufferedImage.TYPE_INT_ARGB)
        val g = atlas.createGraphics()
        for (p in placed) {
            g.drawImage(p.image, p.x, p.y, null)
            sprites[p.icon] = Sprite(
                p.x.toFloat() / atlasW,
                p.y.toFloat() / atlasH,
                (p.x + p.image.width).toFloat() / atlasW,
                (p.y + p.image.height).toFloat() / atlasH,
                p.image.width,
                p.image.height,
            )
        }
        g.dispose()

        val tex = atlas.toNativeImage().asTexture { "SystemIconAtlas ${atlasW}x$atlasH" }
        atlasTexture = tex
        atlasSetup = TextureSetup.singleTexture(
            tex.textureView,
            RenderSystem.getSamplerCache().getClampToEdge(FilterMode.LINEAR),
        )
        logger.info(
            "SystemIconAtlas: built ${sprites.size}/$attempted icons into ${atlasW}x$atlasH atlas",
        )
    }

    // ------------------------------------------------------------------------------------------------
    // Icon spec + rasterization
    // ------------------------------------------------------------------------------------------------

    private class IconSpec(
        val width: Double,
        val height: Double,
        val strokeWidth: Double,
        val filled: Boolean,
        val paths: List<String>,
    )

    private fun loadSpec(icon: SystemIcon): IconSpec {
        val text = LiquidBounce.resourceToString("$RESOURCE_DIR/${icon.iconName}.json")
        val obj = JsonParser.parseString(text).asJsonObject
        val width = obj.get("width")?.asDouble ?: 16.0
        val height = obj.get("height")?.asDouble ?: 16.0
        val strokeWidth = obj.get("strokeWidth")?.asDouble ?: 1.0
        val filled = obj.get("filled")?.asBoolean ?: false
        val paths = obj.getAsJsonArray("paths")?.map { it.asString } ?: emptyList()
        return IconSpec(
            width = if (width > 0.0) width else 16.0,
            height = if (height > 0.0) height else 16.0,
            strokeWidth = if (strokeWidth > 0.0) strokeWidth else 1.0,
            filled = filled,
            paths = paths,
        )
    }

    /**
     * Renders [spec] white-on-transparent into a cell whose larger axis is [CELL] px and whose aspect
     * matches `width`/`height`. Returns null if the geometry is empty. Rendered supersampled ([SS]x)
     * then box-downscaled.
     */
    private fun rasterize(spec: IconSpec): BufferedImage? {
        val path = buildPath(spec.paths)
        val bounds = path.bounds2D
        if (bounds.width <= 0.0 && bounds.height <= 0.0) return null

        val maxDim = max(spec.width, spec.height)
        if (maxDim <= 0.0) return null

        val scale = CELL.toDouble() / maxDim // cell px per native unit (uniform, aspect-preserving)
        val cellW = max(1, (spec.width * scale).roundToInt())
        val cellH = max(1, (spec.height * scale).roundToInt())

        val hiW = cellW * SS
        val hiH = cellH * SS
        val hires = BufferedImage(hiW, hiH, BufferedImage.TYPE_INT_ARGB)
        val g = hires.createGraphics()
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
        g.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE)
        g.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY)

        // Map native viewBox coords -> hires pixels, uniform scale, centered in the (possibly rounded) cell.
        val hs = scale * SS
        g.translate((hiW - spec.width * hs) / 2.0, (hiH - spec.height * hs) / 2.0)
        g.scale(hs, hs)

        g.color = Color.WHITE
        if (spec.filled) {
            g.fill(path)
        } else {
            // strokeWidth is in native units; the active transform (hs) scales it to hires device px.
            // Bold it (STROKE_BOLD) to survive the atlas->draw-size LINEAR downsample, and enforce a
            // floor in FINAL cell px (converted back through hs) so tiny icons keep a visible line.
            val boldUnits = spec.strokeWidth * STROKE_BOLD
            val floorUnits = MIN_STROKE_CELL_PX * SS / hs // MIN_STROKE_CELL_PX final-cell px -> native units
            val strokeUnits = max(boldUnits, floorUnits).toFloat()
            g.stroke = BasicStroke(strokeUnits, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND)
            g.draw(path)
        }
        g.dispose()

        val cell = BufferedImage(cellW, cellH, BufferedImage.TYPE_INT_ARGB)
        val g2 = cell.createGraphics()
        g2.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR)
        g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
        g2.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY)
        g2.drawImage(hires, 0, 0, cellW, cellH, null)
        g2.dispose()
        return cell
    }

    // ------------------------------------------------------------------------------------------------
    // SVG path parsing (subset: M L H V C S Q T Z, absolute + relative)
    // ------------------------------------------------------------------------------------------------

    /** Builds a single [Path2D] from all path-`d` strings of an icon (NON_ZERO winding, as SVG default). */
    private fun buildPath(paths: List<String>): Path2D.Double {
        val out = Path2D.Double(Path2D.WIND_NON_ZERO)
        for (d in paths) {
            appendPath(out, d)
        }
        return out
    }

    private fun appendPath(path: Path2D.Double, d: String) {
        val tokens = tokenize(d)
        var i = 0
        var cmd = ' '
        var cx = 0.0
        var cy = 0.0
        var sx = 0.0
        var sy = 0.0
        // Last control point of the previous cubic (C/S) / quadratic (Q/T), for smooth-curve reflection.
        var ctrlX = 0.0
        var ctrlY = 0.0
        var prevWasCubic = false
        var prevWasQuad = false

        fun hasNum() = i < tokens.size && tokens[i] is Double
        fun num(): Double {
            val v = tokens[i] as Double
            i++
            return v
        }

        while (i < tokens.size) {
            val head = tokens[i]
            if (head is Char) {
                cmd = head
                i++
                if (cmd == 'Z' || cmd == 'z') {
                    path.closePath()
                    cx = sx
                    cy = sy
                    prevWasCubic = false
                    prevWasQuad = false
                    continue
                }
            }
            val rel = cmd.isLowerCase()
            when (cmd) {
                'M', 'm' -> {
                    if (!hasNum()) break
                    val x = num() + if (rel) cx else 0.0
                    if (!hasNum()) break
                    val y = num() + if (rel) cy else 0.0
                    path.moveTo(x, y)
                    cx = x; cy = y; sx = x; sy = y
                    // Subsequent implicit coordinate pairs after a moveto are linetos.
                    cmd = if (rel) 'l' else 'L'
                    prevWasCubic = false; prevWasQuad = false
                }
                'L', 'l' -> {
                    if (!hasNum()) break
                    val x = num() + if (rel) cx else 0.0
                    if (!hasNum()) break
                    val y = num() + if (rel) cy else 0.0
                    path.lineTo(x, y)
                    cx = x; cy = y
                    prevWasCubic = false; prevWasQuad = false
                }
                'H', 'h' -> {
                    if (!hasNum()) break
                    val x = num() + if (rel) cx else 0.0
                    path.lineTo(x, cy)
                    cx = x
                    prevWasCubic = false; prevWasQuad = false
                }
                'V', 'v' -> {
                    if (!hasNum()) break
                    val y = num() + if (rel) cy else 0.0
                    path.lineTo(cx, y)
                    cy = y
                    prevWasCubic = false; prevWasQuad = false
                }
                'C', 'c' -> {
                    if (!hasNum()) break
                    val x1 = num() + if (rel) cx else 0.0
                    val y1 = num() + if (rel) cy else 0.0
                    val x2 = num() + if (rel) cx else 0.0
                    val y2 = num() + if (rel) cy else 0.0
                    val x = num() + if (rel) cx else 0.0
                    val y = num() + if (rel) cy else 0.0
                    path.curveTo(x1, y1, x2, y2, x, y)
                    ctrlX = x2; ctrlY = y2
                    cx = x; cy = y
                    prevWasCubic = true; prevWasQuad = false
                }
                'S', 's' -> {
                    if (!hasNum()) break
                    val x1 = if (prevWasCubic) 2.0 * cx - ctrlX else cx
                    val y1 = if (prevWasCubic) 2.0 * cy - ctrlY else cy
                    val x2 = num() + if (rel) cx else 0.0
                    val y2 = num() + if (rel) cy else 0.0
                    val x = num() + if (rel) cx else 0.0
                    val y = num() + if (rel) cy else 0.0
                    path.curveTo(x1, y1, x2, y2, x, y)
                    ctrlX = x2; ctrlY = y2
                    cx = x; cy = y
                    prevWasCubic = true; prevWasQuad = false
                }
                'Q', 'q' -> {
                    if (!hasNum()) break
                    val x1 = num() + if (rel) cx else 0.0
                    val y1 = num() + if (rel) cy else 0.0
                    val x = num() + if (rel) cx else 0.0
                    val y = num() + if (rel) cy else 0.0
                    path.quadTo(x1, y1, x, y)
                    ctrlX = x1; ctrlY = y1
                    cx = x; cy = y
                    prevWasCubic = false; prevWasQuad = true
                }
                'T', 't' -> {
                    if (!hasNum()) break
                    val x1 = if (prevWasQuad) 2.0 * cx - ctrlX else cx
                    val y1 = if (prevWasQuad) 2.0 * cy - ctrlY else cy
                    val x = num() + if (rel) cx else 0.0
                    val y = num() + if (rel) cy else 0.0
                    path.quadTo(x1, y1, x, y)
                    ctrlX = x1; ctrlY = y1
                    cx = x; cy = y
                    prevWasCubic = false; prevWasQuad = true
                }
                'A', 'a' -> {
                    // Arc is absent from the ported icon set. Consume its 7 params and approximate with a
                    // straight line to the endpoint rather than crash — logged once so a future arc icon is caught.
                    if (!warnedArc) {
                        logger.warn("SystemIconAtlas: SVG arc command '$cmd' approximated with a line (unsupported)")
                        warnedArc = true
                    }
                    if (!hasNum()) break
                    num(); num(); num(); num(); num() // rx ry xAxisRot largeArc sweep
                    val x = num() + if (rel) cx else 0.0
                    val y = num() + if (rel) cy else 0.0
                    path.lineTo(x, y)
                    cx = x; cy = y
                    prevWasCubic = false; prevWasQuad = false
                }
                else -> {
                    // Unknown command: skip a token to guarantee progress.
                    logger.warn("SystemIconAtlas: unhandled SVG path command '$cmd'")
                    if (hasNum()) i++ else break
                }
            }
        }
    }

    /** Tokenizes an SVG path-`d` string into command [Char]s and numeric [Double]s. */
    private fun tokenize(d: String): List<Any> {
        val tokens = ArrayList<Any>(d.length / 3 + 4)
        var i = 0
        val n = d.length
        while (i < n) {
            val c = d[i]
            when {
                c == ' ' || c == '\t' || c == '\n' || c == '\r' || c == ',' -> i++
                // Command letters. 'e'/'E' are never SVG commands (only exponents inside numbers).
                c in 'A'..'Z' && c != 'E' || c in 'a'..'z' && c != 'e' -> {
                    tokens.add(c)
                    i++
                }
                else -> {
                    val start = i
                    if (c == '+' || c == '-') i++
                    while (i < n && d[i] in '0'..'9') i++
                    if (i < n && d[i] == '.') {
                        i++
                        while (i < n && d[i] in '0'..'9') i++
                    }
                    if (i < n && (d[i] == 'e' || d[i] == 'E')) {
                        i++
                        if (i < n && (d[i] == '+' || d[i] == '-')) i++
                        while (i < n && d[i] in '0'..'9') i++
                    }
                    if (i <= start) {
                        // No progress (stray character) -> skip it to avoid an infinite loop.
                        i = start + 1
                    } else {
                        val s = d.substring(start, i)
                        val v = s.toDoubleOrNull()
                        if (v != null) tokens.add(v)
                    }
                }
            }
        }
        return tokens
    }
}
