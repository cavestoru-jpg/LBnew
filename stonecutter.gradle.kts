/*
 * This file is part of LiquidBounce (https://github.com/CCBlueX/LiquidBounce)
 *
 * Copyright (c) 2015 - 2025 CCBlueX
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

plugins {
    id("dev.kikugie.stonecutter")
}

// Must always equal `vcsVersion` in settings.gradle.kts: src/ is kept in the 26.1.2 form.
stonecutter active "26.1.2"

/*
 * How the 1.21.11 node is derived from src/ (written for 26.1). Everything below runs only from 26.1 to 1.21.11:
 * src/ is always in the 26.1 form and the active node (26.1.2) is never processed. See AGENTS.md, "Two Minecraft
 * versions", for when to use which tool.
 */

/** A Java/Kotlin identifier must not continue on either side of a replaced name. */
val notIdentBefore = "(?<![A-Za-z0-9_\\$])"
val notIdentAfter = "(?![A-Za-z0-9_])"

/**
 * Classes moved or replaced between 1.21.11 and 26.1, as (26.1 name, 1.21.11 name) in internal form, rewritten in
 * sources, mixin descriptors and the access widener alike, dotted and slashed. A `$` may follow (nested classes),
 * an identifier character may not (`GuiMessageTag` is not `GuiMessage`).
 */
val movedClasses = listOf(
    // Moved by Mojang (found by diffing the class lists of both game jars by simple name)
    "net/minecraft/client/multiplayer/chat/GuiMessage" to "net/minecraft/client/GuiMessage",
    "net/minecraft/client/multiplayer/chat/GuiMessageTag" to "net/minecraft/client/GuiMessageTag",
    "net/minecraft/client/renderer/state/gui/GuiRenderState" to "net/minecraft/client/gui/render/state/GuiRenderState",
    "net/minecraft/client/renderer/state/gui/GuiElementRenderState" to "net/minecraft/client/gui/render/state/GuiElementRenderState",
    "net/minecraft/client/renderer/state/gui/BlitRenderState" to "net/minecraft/client/gui/render/state/BlitRenderState",
    "net/minecraft/client/renderer/state/gui/ScreenArea" to "net/minecraft/client/gui/render/state/ScreenArea",
    "net/minecraft/client/renderer/state/level/BlockBreakingRenderState" to "net/minecraft/client/renderer/state/BlockBreakingRenderState",
    "net/minecraft/client/renderer/state/level/BlockOutlineRenderState" to "net/minecraft/client/renderer/state/BlockOutlineRenderState",
    "net/minecraft/client/renderer/state/level/CameraRenderState" to "net/minecraft/client/renderer/state/CameraRenderState",
    "net/minecraft/client/renderer/state/level/LevelRenderState" to "net/minecraft/client/renderer/state/LevelRenderState",
    "net/minecraft/client/renderer/state/level/ParticleGroupRenderState" to "net/minecraft/client/renderer/state/ParticleGroupRenderState",
    "net/minecraft/client/renderer/state/level/ParticlesRenderState" to "net/minecraft/client/renderer/state/ParticlesRenderState",
    "net/minecraft/client/renderer/state/level/QuadParticleRenderState" to "net/minecraft/client/renderer/state/QuadParticleRenderState",
    "net/minecraft/client/renderer/state/level/SkyRenderState" to "net/minecraft/client/renderer/state/SkyRenderState",
    "net/minecraft/client/renderer/state/level/WeatherRenderState" to "net/minecraft/client/renderer/state/WeatherRenderState",
    "net/minecraft/client/renderer/state/level/WorldBorderRenderState" to "net/minecraft/client/renderer/state/WorldBorderRenderState",
    "net/minecraft/client/resources/model/sprite/SpriteGetter" to "net/minecraft/client/resources/model/SpriteGetter",
    "net/minecraft/client/renderer/block/BlockAndTintGetter" to "net/minecraft/world/level/BlockAndTintGetter",
    "net/minecraft/client/renderer/block/dispatch/BlockStateModel" to "net/minecraft/client/renderer/block/model/BlockStateModel",
    "net/minecraft/client/renderer/block/dispatch/BlockStateModelPart" to "net/minecraft/client/renderer/block/model/BlockModelPart",
    // Light coordinate packing: LightCoordsUtil (26.1) = the statics of LightTexture (1.21.11, :168-176)
    "net/minecraft/util/LightCoordsUtil" to "net/minecraft/client/renderer/LightTexture",
    // Fabric API: the creative tab builder lives in item-group-api on 1.21.11
    "net/fabricmc/fabric/api/creativetab/v1/FabricCreativeModeTab" to "net/fabricmc/fabric/api/itemgroup/v1/FabricItemGroup",
    // 26.1-only classes, stood in for by the 1.21.11 compat layer (src/compat/1.21.11)
    "com/mojang/blaze3d/pipeline/ColorTargetState" to "net/ccbluex/liquidbounce/compat/blaze3d/ColorTargetState",
    "com/mojang/blaze3d/pipeline/DepthStencilState" to "net/ccbluex/liquidbounce/compat/blaze3d/DepthStencilState",
    "com/mojang/blaze3d/platform/CompareOp" to "net/ccbluex/liquidbounce/compat/blaze3d/CompareOp",
    "net/minecraft/core/TypedInstance" to "net/ccbluex/liquidbounce/compat/core/TypedInstance",
    "net/minecraft/client/multiplayer/chat/GuiMessageSource" to "net/ccbluex/liquidbounce/compat/gui/GuiMessageSource",
    "net/minecraft/client/renderer/state/GameRenderState" to "net/ccbluex/liquidbounce/compat/blaze3d/GameRenderState",
    "net/minecraft/client/renderer/Projection" to "net/ccbluex/liquidbounce/compat/blaze3d/Projection",
    "net/minecraft/client/renderer/ProjectionMatrixBuffer" to "net/ccbluex/liquidbounce/compat/blaze3d/ProjectionMatrixBuffer",
    "net/minecraft/world/entity/EntityFluidInteraction" to "net/ccbluex/liquidbounce/compat/world/EntityFluidInteraction",
    "net/minecraft/client/renderer/state/LightmapRenderState" to "net/ccbluex/liquidbounce/compat/blaze3d/LightmapRenderState",
)

/**
 * Identifiers Mojang renamed between 1.21.11 and 26.1, as (26.1 name, 1.21.11 name). Whole tokens only, so they
 * also cover the fully qualified and the descriptor form (`.`, `/`, `;` around them are fine) and mixin method
 * strings. Only add a name after checking that src/ declares nothing of its own with it and that every vanilla
 * class declaring it renamed it the same way.
 */
val renamedTokens = listOf(
    "GuiGraphicsExtractor" to "GuiGraphics",
    // net.minecraft.world.inventory.ContainerInput (26.1.2) = ClickType (1.21.11), same constants and ids
    "ContainerInput" to "ClickType",
    "handleContainerInput" to "handleInventoryMouseClick",
    // ServerboundContainerClickPacket record component
    "containerInput" to "clickType",
    // GUI: 26.1 renamed render* to extract* (NeoForge 26.1 primer, "Gui Extractor"). Each pair is declared by the
    // same classes in both versions (checked against both source jars), except extractRenderState, which entity
    // renderers also declare in both versions - that one is rewritten by context in legacyRewrites below.
    "extractBackground" to "renderBackground",
    "extractMenuBackground" to "renderMenuBackground",
    "extractTransparentBackground" to "renderTransparentBackground",
    "extractWidgetRenderState" to "renderWidget",
    "extractEntityInInventoryFollowsMouse" to "renderEntityInInventoryFollowsMouse",
    "extractRenderStateWithTooltipAndSubtitles" to "renderWithTooltipAndSubtitles",
    // RenderTypes (both versions in client/renderer/rendertype)
    "entityTranslucentCullItemTarget" to "itemEntityTranslucentCull",
    // 26.1's immutable item template (same package); src/main only builds one from an Item to classify it, which an
    // ItemStack does the same on 1.21.11 (it implements the compat TypedInstance there)
    "ItemStackTemplate" to "ItemStack",
)

/** One-way rewrites with no safe inverse, as (26.1 regex, 1.21.11 replacement). */
val legacyRewrites = listOf(
    // A Screen/Renderable override: Kotlin syntax, so it never matches a Java mixin's method string or an entity
    // renderer's extractRenderState (src/main has no Kotlin entity renderer override)
    "override fun extractRenderState\\(" to "override fun render(",
    "super\\.extractRenderState\\(" to "super.render(",
    // ChunkPos became a record in 26.1 (26.1.2 ChunkPos.java:48-80): containing/unpack = the 1.21.11 constructors,
    // pack = asLong (static) / toLong (instance). `.pack()` with no arguments is only ever called on a ChunkPos.
    "${notIdentBefore}ChunkPos\\.containing\\(" to "ChunkPos(",
    "${notIdentBefore}ChunkPos\\.unpack\\(" to "ChunkPos(",
    "${notIdentBefore}ChunkPos\\.pack\\(" to "ChunkPos.asLong(",
    "\\.pack\\(\\)" to ".toLong()",
    // Block tags new in 26.1, and the checks 1.21.11 makes in their place: CropBlock.mayPlaceOn (FARMLAND),
    // CocoaBlock.canSurvive (JUNGLE_LOGS), NetherWartBlock.mayPlaceOn (SOUL_SAND)
    "${notIdentBefore}BlockTags\\.SUPPORTS_CROPS$notIdentAfter" to "net.minecraft.world.level.block.Blocks.FARMLAND",
    "${notIdentBefore}BlockTags\\.SUPPORTS_COCOA$notIdentAfter" to "BlockTags.JUNGLE_LOGS",
    "${notIdentBefore}BlockTags\\.SUPPORTS_NETHER_WART$notIdentAfter" to "net.minecraft.world.level.block.Blocks.SOUL_SAND",
    // The simple name of the Fabric API creative tab builder (its import is a movedClasses entry). Never after a
    // `.`, so the import line is left to movedClasses whichever of the two runs first.
    "(?<![A-Za-z0-9_\\$.])FabricCreativeModeTab$notIdentAfter" to "FabricItemGroup",
    // Same pattern for LightCoordsUtil -> LightTexture and BlockStateModelPart -> BlockModelPart (their imports are
    // movedClasses entries)
    "(?<![A-Za-z0-9_\\$./])LightCoordsUtil$notIdentAfter" to "LightTexture",
    "(?<![A-Za-z0-9_\\$./])BlockStateModelPart$notIdentAfter" to "BlockModelPart",
    // `ChunkPos.containing` imported statically: 1.21.11 has a constructor instead, and a constructor cannot be
    // imported, so the import is pointed at an equivalent function under the same name
    "(?m)^import net\\.minecraft\\.world\\.level\\.ChunkPos\\.containing$" to
        "import net.ccbluex.liquidbounce.compat.world.chunkPosContaining as containing",
)

/**
 * Kotlin cannot add members to a vanilla class, so the 1.21.11 compat layer gives vanilla types the 26.1 member
 * names (and 26.1 constructor shapes) as extensions and factory functions in these packages. Every Kotlin file of
 * the 1.21.11 node imports them: the imports are appended to its `package` line, so line numbers stay put. Explicit
 * imports and members still win over them. A Java `package` line ends in ';' and is not matched.
 */
val compatPackages = listOf(
    "net.ccbluex.liquidbounce.compat.gui",
    "net.ccbluex.liquidbounce.compat.blaze3d",
    "net.ccbluex.liquidbounce.compat.world",
)

stonecutter parameters {
    replacements {
        /*
         * Registers a rewrite that runs only on the 1.21.11 node. Stonecutter would apply a replacement's other
         * direction on the 26.1.2 node to every file passed through `sc.process` (the access widener) - and src/ is
         * already in that form, so "the other direction" is never a no-op there (`ItemStack` -> `ItemStackTemplate`
         * broke the 26.1.2 widener once). It is therefore a pattern that cannot match. Stonecutter refuses an empty
         * substitution, hence the placeholder.
         */
        fun legacyOnly(modernPattern: String, legacyText: String) = regex(current.parsed >= "26.1") {
            replace("(?!)", "unused: rewrite runs on 1.21.11 only", modernPattern, legacyText)
        }

        // The access widener is written for unobfuscated 26.1 ("official"); the remapping Loom of
        // 1.21.11 reads it in the development namespace ("named").
        legacyOnly("accessWidener\tv1\tofficial", "accessWidener\tv1\tnamed")

        // Token-exact, so our own classes that merely contain a name (MixinGuiGraphicsExtractor,
        // GuiGraphicsExtractorAddition) are kept.
        for ((modern, legacy) in renamedTokens) {
            legacyOnly("$notIdentBefore$modern$notIdentAfter", legacy)
        }

        for ((modernPattern, legacyText) in legacyRewrites) {
            legacyOnly(modernPattern, legacyText)
        }

        legacyOnly("(?m)^(package [A-Za-z0-9_.]+)$", "$1" + compatPackages.joinToString("") { "; import $it.*" })

        for ((modern, legacy) in movedClasses) {
            for (separator in listOf("/", ".")) {
                // A descriptor puts `L` right before an internal name (`Lnet/minecraft/...;`), so the slashed form
                // may follow an identifier character; it only must not continue a longer path.
                val before = if (separator == "/") "(?<!/)" else notIdentBefore
                legacyOnly("$before${Regex.escape(modern.replace("/", separator))}$notIdentAfter", legacy.replace("/", separator))
            }
        }
    }
}
