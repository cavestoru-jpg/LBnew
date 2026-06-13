# Natural rotation — экспорт для порта в другой клиент

Здесь собрана ротация **`NaturalAngleSmooth`** и все её прямые зависимости из LiquidBounce.
Структура папок повторяет пакеты (`net/ccbluex/liquidbounce/...`), так что в форк
LiquidBounce файлы можно положить как есть. Для не-LiquidBounce клиента используйте их как
референс и переотобразите вызовы на эквиваленты своего движка (см. «Внешние зависимости»).

## Звезда
- `utils/aiming/features/processors/anglesmooth/impl/NaturalAngleSmooth.kt`
  — вся логика ротации (PD-контроллер + Fitts-скорость + суб-движения + торк-шум +
  дыхание ω/ζ + сессионная идентичность + value-noise тремор + предсказание цели +
  hold-when-hitting + big-turn + биомех-законы + связь с движением + модель внимания +
  per-axis асимметрия + velocity-skew). Файл самодостаточный по логике — всё остальное
  это API-контракты и хелперы.

## Контракты ротации (нужны для компиляции)
- `utils/aiming/features/processors/anglesmooth/AngleSmooth.kt` — базовый класс режима (Natural его наследует).
- `utils/aiming/features/processors/anglesmooth/FactorAngleSmooth.kt` — родственный базовый класс (не используется Natural напрямую, для контекста).
- `utils/aiming/features/processors/RotationProcessor.kt` — интерфейс `process()`.
- `utils/aiming/data/Rotation.kt` — поворот (yaw/pitch) + математика (`rotationDeltaTo`, `angleTo`, `towardsLinear`, `interpolateTo`, `lookingAt`, `approximatelyEquals`).
- `utils/aiming/data/RotationDelta.kt` — дельта поворота (`deltaYaw`, `deltaPitch`, `length`).
- `utils/aiming/RotationTarget.kt` — цель (содержит `entity`, список процессоров и т.д.).
- `utils/aiming/RotationsValueGroup.kt` — **пример регистрации**: см. список `angleSmooth = modes(...)`, туда добавлена `NaturalAngleSmooth(it)`.

## Конфиг-DSL (откуда берутся float/floatRange/intRange/tree/easing/modes)
- `config/types/group/ValueGroup.kt` — определяет хелперы `float()`, `floatRange()`, `int()`, `intRange()`, `easing()`, `tree()`, `enumChoice()`, `modes()`.
- `config/types/group/ModeValueGroup.kt` — содержит базовый класс `Mode` (его наследует `AngleSmooth`) и группу режимов.
- `config/types/group/ToggleableValueGroup.kt` — вкл/выкл-группы (все `private inner class ... : ToggleableValueGroup` в Natural).

## Утилиты
- `utils/kotlin/ArrayExtensions.kt` — extension `ClosedFloatingPointRange<Float>.random()` / `IntRange.random()` (вызовы `.random()` в Natural).
- `utils/raytracing/EntityRaytracing.kt` — `isLookingAtEntity(entity, range, rotation)` (проверка «можем ли ударить» в hold-when-hitting).

## Внешние зависимости, НЕ вложенные (файлы огромные — переотобразите сами)
В `NaturalAngleSmooth.kt` используются:
- `net.ccbluex.liquidbounce.utils.client.player` — текущий `LocalPlayer`. → у вас: `mc.player`.
- `Entity.boxedDistanceTo(entity)` (из `utils/entity/EntityExtensions.kt`) — расстояние между хитбоксами. → можно заменить на расстояние центров/`distanceTo`.
- `net.ccbluex.liquidbounce.features.module.modules.render.ModuleDebug` — только `ModuleDebug.debugParameter(this, name, value)` для отладочного оверлея. → можно **полностью удалить** все вызовы `ModuleDebug.debugParameter(...)`, на логику не влияет.
- `player.deltaMovement`, `player.eyePosition`, `entity.boundingBox` — ванильные Minecraft API (есть в любом клиенте).
- `net.minecraft.world.entity.Entity`, `net.minecraft.world.phys.Vec3` — ваниль.

## Минимальный порт (если переносите ТОЛЬКО логику)
1. Возьмите `NaturalAngleSmooth.kt`.
2. Замените `Rotation`/`RotationDelta`/`RotationTarget` на свои типы поворота (или скопируйте `Rotation.kt`/`RotationDelta.kt`).
3. Замените DSL-делегаты `by float(...)`/`by floatRange(...)`/`tree(...)` на свою систему настроек (или на простые поля с дефолтами).
4. Удалите вызовы `ModuleDebug.debugParameter(...)`.
5. Замените `player`/`boxedDistanceTo`/`isLookingAtEntity` на эквиваленты движка.
6. Точка входа — `process(rotationTarget, currentRotation, targetRotation): Rotation`, вызывается раз в тик; верните новый поворот. `calculateTicks(...)` — оценка времени доводки (опционально).

## Версия
Снято из этого форка LiquidBounce (MC 1.21.x, Fabric). Ядро — чистый Kotlin без рантайм-зависимостей,
кроме перечисленных. Математика (`kotlin.math.*`) — стандартная.
