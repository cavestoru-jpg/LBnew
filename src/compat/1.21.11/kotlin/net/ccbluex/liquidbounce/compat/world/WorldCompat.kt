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
@file:Suppress("NOTHING_TO_INLINE", "unused")

package net.ccbluex.liquidbounce.compat.world

import net.minecraft.client.multiplayer.MultiPlayerGameMode
import net.minecraft.commands.arguments.item.ItemInput
import net.minecraft.commands.arguments.item.ItemParser
import net.minecraft.core.BlockPos
import net.minecraft.core.Holder
import net.minecraft.core.component.DataComponents
import net.minecraft.tags.TagKey
import net.minecraft.world.Difficulty
import net.minecraft.world.InteractionHand
import net.minecraft.world.InteractionResult
import net.minecraft.world.damagesource.DamageType
import net.minecraft.world.entity.Entity
import net.minecraft.world.entity.EntityType
import net.minecraft.world.entity.LivingEntity
import net.minecraft.world.entity.player.Player
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.component.AttackRange
import net.minecraft.world.item.component.ItemContainerContents
import net.minecraft.world.item.equipment.Equippable
import net.minecraft.world.level.ChunkPos
import net.minecraft.world.level.LevelSettings
import net.minecraft.world.phys.AABB
import net.minecraft.world.phys.EntityHitResult
import java.util.stream.Stream

/*
 * 1.21.11 only: the 26.1 names and shapes src/main uses for entity, item and level API, implemented with the
 * 1.21.11 API. Imported into every Kotlin file of the 1.21.11 node (stonecutter.gradle.kts, compatPackages).
 * Each declaration cites the 26.1.2 code it reproduces and the 1.21.11 code it is built on.
 */

// AttackRange record components: minReach.. (26.1.2 AttackRange.java:27) = minRange.. (1.21.11 AttackRange.java:27)
inline val AttackRange.minReach: Float get() = minRange()
inline val AttackRange.maxReach: Float get() = maxRange()
inline val AttackRange.minCreativeReach: Float get() = minCreativeRange()
inline val AttackRange.maxCreativeReach: Float get() = maxCreativeRange()

/**
 * 26.1.2 LivingEntity.java:2198-2201. 1.21.11 only has `entityAttackRange()`, the same lookup on the active item
 * (LivingEntity.java:2128-2131).
 */
fun LivingEntity.getAttackRangeWith(weaponItem: ItemStack): AttackRange =
    weaponItem.get(DataComponents.ATTACK_RANGE) ?: AttackRange.defaultFor(this)

/** 26.1.2 Player.java:1976-1978. 1.21.11's `isWithinAttackRange(AABB, double)` uses the active item instead. */
fun Player.isWithinAttackRange(weaponItem: ItemStack, aabb: AABB, buffer: Double): Boolean =
    getAttackRangeWith(weaponItem).isInRange(this, aabb, buffer)

/**
 * `BlocksAttacks.bypassedBy` is a `HolderSet<DamageType>` on 26.1.2 (BlocksAttacks.java:33) and a
 * `TagKey<DamageType>` on 1.21.11 (BlocksAttacks.java:34); src/main asks it `contains(holder)`.
 */
inline fun TagKey<DamageType>.contains(type: Holder<DamageType>): Boolean = type.`is`(this)

/** 26.1.2 Entity.java:378 (Entity is a TypedInstance of its type there). */
inline fun Entity.typeHolder(): Holder<EntityType<*>> = type.builtInRegistryHolder()

/**
 * 26.1.2 ItemInput.createItemStack(count) always refuses an over-sized stack (ItemInput.java:21-24); 1.21.11 does
 * so when its flag is set (ItemInput.java:39-43).
 */
inline fun ItemInput.createItemStack(count: Int): ItemStack = createItemStack(count, true)

// ItemContainerContents (26.1.2 :128-137): both copy every stack, like 1.21.11 stream / nonEmptyStream (:120-125)
inline fun ItemContainerContents.allItemsCopyStream(): Stream<ItemStack> = stream()
inline fun ItemContainerContents.nonEmptyItemCopyStream(): Stream<ItemStack> = nonEmptyStream()

/** 26.1.2 `ChunkPos.containing(BlockPos)` (ChunkPos.java:48), for its static import; 1.21.11 has the constructor. */
fun chunkPosContaining(pos: BlockPos): ChunkPos = ChunkPos(pos)

/**
 * 26.1.2 `ItemParser.parse` returns an ItemInput (ItemParser.java:66); 1.21.11 returns an ItemResult
 * (ItemParser.java:71, :127) from which vanilla builds the ItemInput itself.
 */
fun ItemParser.ItemResult.createItemStack(count: Int): ItemStack =
    ItemInput(item(), components()).createItemStack(count, true)

/** 26.1.2 Equippable.canBeEquippedBy(Holder) (Equippable.java:174); 1.21.11 takes the EntityType. */
inline fun Equippable.canBeEquippedBy(type: Holder<EntityType<*>>): Boolean = canBeEquippedBy(type.value())

/**
 * 26.1.2 `MultiPlayerGameMode.interact(player, entity, hitResult, hand)` (MultiPlayerGameMode.java:432-436), as
 * vanilla 1.21.11 makes the same click (Minecraft.java:1711-1713): `interactAt` (INTERACT_AT), then `interact`
 * (INTERACT) unless the first consumed it. Grim's PacketOrderC (LIVE) checks that order on a pre-26.1 client.
 */
fun MultiPlayerGameMode.interact(
    player: Player,
    entity: Entity,
    hitResult: EntityHitResult,
    hand: InteractionHand,
): InteractionResult {
    val result = interactAt(player, entity, hitResult, hand)
    return if (result.consumesAction()) result else interact(player, entity, hand)
}

/** 26.1.2 LevelSettings.difficultySettings (LevelSettings.java:9); 1.21.11 keeps the fields on LevelSettings. */
class DifficultySettings(private val difficulty: Difficulty, private val hardcore: Boolean) {
    fun difficulty(): Difficulty = difficulty
    fun hardcore(): Boolean = hardcore
}

val LevelSettings.difficultySettings: DifficultySettings
    get() = DifficultySettings(difficulty(), hardcore())
