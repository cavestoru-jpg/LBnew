# AutoAnchor — Grim-safe defaults

**File modified:**
`src/main/kotlin/net/ccbluex/liquidbounce/features/module/modules/combat/ModuleAutoAnchor.kt`

## Что изменилось в дефолтах

| Параметр | Было | Стало | Почему |
|----------|------|-------|--------|
| Range | 4.5 | **4.0** | Меньше риска FarPlace / взаимодействия через стены |
| ChargeDelay | 250 мс | **350 мс** | Защита от burst/rate-флагов Grim |
| DetonateDelay | 150 мс | **250 мс** | Не взрывать мгновенно после зарядки |
| MaxActionsPerSecond (→ ActionRate) | 6 | **4** | 1 действие в ~250 мс, плавный sliding-window лимит |
| Лимитер | per-second | **1000 мс sliding window** | Избегает бурста в начале секунды |

## Добавленные ограничения в коде

1. **Один action на клиентский тик** (`lastActionTick`) — предотвращает duplicate-action / packet-order флаги (BadPacketsX/Z, PacketOrder*).
2. **Случайный jitter 0–50 мс** на задержки — делает каденцию менее метрономной.
3. **Проверка дубликата слота** (`lastUsedSlot`) — не шлёт `HeldItemChange` на тот же slot дважды подряд, обходя **BadPacketsA**.
4. **Собственный `clickBlockAvoidingDuplicateSlot`** вместо `clickBlockWithSlot(..., SwitchMode.SILENT)`:
   - не вызывает `ensureHasSentCarriedItem`,
   - не отсылает лишний `SetCarriedItem`,
   - всегда использует `startPrediction` + `ServerboundUseItemOnPacket` с валидным sequence,
   - возвращает слот обратно только при реальном переключении.

## Рекомендуемые настройки Rotations

В конфиге модуля `Rotations` (LiquidBounce UI) рекомендуется выставить:

- **AngleSmooth**: `Human` или `Stochastic` — не `Linear` и не `Ai` на максимуме.
- **MaxYawSpeed**: `30..50` °/t
- **MaxPitchSpeed**: `15..25` °/t
- **MovementCorrection**: `Silent`
- **TicksUntilReset**: `5..8`
- **ResetThreshold**: `1.5..2.0`
- **ReactionDelay**: `0..1` tick (оставить дефолт Human)
- **OvershootChance**: `0` (для placement — overshoot не нужен)

Если в GUI есть `raycast` / `strict`: включите `Strict` raycast, точка aim = `anchor.center.add(0, 0.5, 0)`, face = `Direction.UP`.

## Почему это безопасно против Grim

Проверены ключевые чеки Grim (актуальная master-ветка, cloned 2026-07-06):

| Grim check | Что проверяет | Как мы избегаем |
|------------|---------------|-----------------|
| **BadPacketsA** | Дубликат `HeldItemChange` | `lastUsedSlot` + не шлём switch на уже активный slot |
| **BadPacketsD** | Pitch вне [-90;90] | RotationManager / Rotation.lookingAt даёт валидный pitch |
| **BadPacketsE** | >19/20 flying без position | Не влияем на move-пакеты |
| **BadPacketsH** | Sequence ID в плейсах | `startPrediction` генерирует монотонный sequence |
| **BadPacketsJ** (1.21+) | Ротация в `USE_ITEM` не совпадает с tick-ротацией | Используем `UseItemOnPacket`, rotation приходит через flying на том же тике |
| **BadPacketsL** | Невалидный digging | Не шлём digging, только `UseItemOnPacket` |
| **BadPacketsU** | Невозможный block placement | Координаты и face корректны, sequence=0 для legacy |
| **BadPacketsX/Z** | Дублирующие input/action на тик | 1 действие/тик, без лишних entity actions |
| **PacketOrderA-P** | Порядок пакетов / tick end | Не шлём пакеты вне тика, используем `GameTickEvent` |
| **RotationPlace / PositionPlace** | Ротация/позиция при place | Aim + raycast смотрят на anchor, hitPos = center + 0.5 up |
| **MultiPlace** | Слишком много placement | Sliding window + 1 action/tick |

## Важно

- Это **не делает модуль полностью неуязимым**; Grim на стороне сервера может иметь дополнительные эвристики (например, анализ паттерна кликов, jitter aim, или репорты администрации).
- Для максимальной безопасности используйте **1.21.1 Fabric** клиент, без ViaVersion/ViaFabricPlus переходов на старые версии (Grim BadPacketsJ/BadPacketsU меняются между версиями).
- Если нужно ещё безопаснее — понизьте `ActionRate` до `2` и увеличьте `ChargeDelay`/`DetonateDelay` до `500+` мс.

## Как проверить

Сборка:

```bash
./gradlew :compileKotlin --no-daemon
```

Уже выполнена и завершилась `BUILD SUCCESSFUL`.
