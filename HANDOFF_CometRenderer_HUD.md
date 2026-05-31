# LiquidBounce HUD → CometRenderer: Handoff

> Контекст-документ для другой ИИ-сессии. Описывает: проект, окружение, что уже сделано,
> текущую задачу (рендер текста), известные грабли CometRenderer и что делать дальше.
> Дата актуальности: 2026-05-31.

---

## 1. Большая цель

Переносим систему рендера HUD у LiquidBounce **с браузерного рендера (MCEF/JCEF + web-тема)
на нативный OpenGL-рендер `CometRenderer`** (`com.ferra13671.cometrenderer`, v2.8, автор ferra13671).
Это часть большой задачи (изначально переносили из «hawen»). Конечная цель — нативный HUD без
браузера: меньше RAM, нет JCEF-процесса под HUD, резкий текст/иконки.

**Важно:** полностью убрать MCEF из мода НЕЛЬЗЯ, пока на браузере висят ClickGUI и titlescreen/menu.
HUD-часть — можно сделать browser-free, портировав каждый веб-элемент в нативный CRM-компонент.
Веб-HUD элементы, которые предстоит портировать (`src-theme/src/routes/hud/elements/`):
`hotbar, inventory, keystrokes, notifications, tabgui, taco, targethud` (+ watermark/arraylist в components).
Под риском при отказе от браузера: визуальный **редактор раскладки HUD** и **пользовательские веб-темы** —
им нужны нативные аналоги для полного паритета.

---

## 2. Окружение (ВАЖНО — система недавно сменилась)

- Репозиторий: `C:\Users\caves\Music\LiquidBounce` (Windows 11, PowerShell).
- **Нет git** в системе и нет `.git` в репо (проект скопирован без истории). git-команды не работают.
- **JDK 25 обязателен** (toolchain жёстко требует ровно 25): `C:\Program Files\Java\jdk-25.0.3`.
  Дефолтная java в PATH = 26 (не подходит). Всегда собирать с явным JAVA_HOME:
  ```powershell
  $env:JAVA_HOME = "C:\Program Files\Java\jdk-25.0.3"
  $env:Path = "$env:JAVA_HOME\bin;$env:Path"
  ```
- Gradle wrapper 9.5. LiquidBounce: Fabric Loom **1.16**, Kotlin, **Minecraft 26.1.2**, Fabric.
- Сборка: `./gradlew.bat assemble -x generateGitProperties --no-daemon --console=plain`
  - `assemble` (НЕ `remapJar` — такой задачи в LB нет; jar собирается через `tasks.jar`+loom).
  - `-x generateGitProperties` обязателен: плагин git-properties падает без `.git`.
  - Готовый jar: `build\libs\liquidbounce-0.38.1.jar` (~49 МБ).
- **Тестовый инстанс Minecraft (Prism):**
  `C:\Users\caves\AppData\Roaming\PrismLauncher\instances\26.1.2\minecraft`
  - mods: `...\mods\liquidbounce-0.38.1.jar` (после сборки КОПИРОВАТЬ туда же).
  - логи: `...\logs\latest.log` (там диагностика рендера, искать `Render thread/ERROR`).
- Permissions для harness: `.claude/settings.local.json` уже разрешает `Bash(*)` и `PowerShell`.

---

## 3. Как подключён CometRenderer (НЕ тривиально)

CometRenderer лежит распакованным исходником в `CometRenderer-main/` (отдельный многомодульный
groovy-gradle проект со своим loom-remap). Подключение сделано через **mavenLocal**, НЕ composite build.

**Почему не composite:** `includeBuild` авто-подставляет по имени gradle-проекта (`minecraft-26.1-fabric`),
а нам нужен artifactId `crm` + именно shadow-jar (ядро Comet + gl-texture-utils внутри). Не совпадает.

**Рабочая схема:**
1. `CometRenderer-main/settings.gradle` урезан до одной версии MC (иначе конфигурируются все ~10):
   `include "minecraft:minecraft-26.1-fabric"`
2. `CometRenderer-main/minecraft/general/crm/resources/fabric.mod.json` — depends.minecraft изменён
   на `[">1.21.11 <26.2"]` (БЫЛО `${minecraft_version}` → `"26.1"`, и Fabric отклонял CRM на 26.1.2!).
   Формат — массив, как у MCEF (строка `">=26.1 <26.2"` НЕ работает в Fabric Loader).
3. Собрать и опубликовать CRM в mavenLocal (его же кодом, через gradlew LB с `-p`):
   ```powershell
   .\gradlew.bat -p "CometRenderer-main" ":minecraft:minecraft-26.1-fabric:publishToMavenLocal" --no-daemon --console=plain
   ```
   (gradle-wrapper.jar у CometRenderer-main отсутствует, поэтому запускать через `-p` враппером LB.)
   Артефакт: `com.ferra13671:crm:26.1-fabric-2.8` в `C:\Users\caves\.m2\repository\...`.
4. В LB `settings.gradle.kts`: `includeBuild` УБРАН (есть коммент-объяснение).
5. В LB `build.gradle.kts` (блок dependencies, рядом с mcAuthlib):
   ```kotlin
   api("com.ferra13671:crm:26.1-fabric-2.8")
   include("com.ferra13671:crm:26.1-fabric-2.8")   // jar-in-jar: миксины/fabric.mod.json
   ```
   Паттерн как у mcef (`api` + `include`); НЕ `modImplementation` (нет такого аксессора в этом проекте).
   `mavenLocal()` уже в repositories LB.

**Когда менять рендер Comet — пересобирать CRM:** правишь `CometRenderer-main/...`, потом
`publishToMavenLocal` (шаг 3), потом `assemble` LB. Если меняешь только Kotlin в LB — просто `assemble`.

---

## 4. Что уже сделано и работает

- ✅ CRM подключён, грузится в рантайме (лог: `Initialized CometRenderer 2.7`, `crm 26.1-fabric-2.8` в дереве модов).
- ✅ Базовые примитивы CRM работают в LB: `BasicRectBatch`, `ColoredRectBatch`, `RoundedRectBatch`,
  `BasicTextureBatch`, `RoundedTextureBatch`, blur (`BasicBlurBatch`/`RoundedBlurBatch`).
- ✅ Починен прошлый краш hawen-порта: `ClientVertexFormats.kt` — `HAWEN_ROUNDED_RECT` был 35 байт
  (NORMAL=3), MC 26.1 требует кратность 4 → добавлен `.padding(1)` → 36.

### Тестовые модули (категория Render, в `features/module/modules/render/`)
Сделаны как **standalone ClientModule** (НЕ HUD-компоненты — так проще, не зависит от theme/REST):
- `ModuleCometTest` — демо всех примитивов CRM + текст через CRM-овский `TTFFont` (глиф-атлас). Текст «шакальный».
- `ModuleCometVectorText` — текст векторной тесселяцией контуров глифов (earcut) в треугольники. Работает, но без AA — зубчатый.
- `ModuleCometSdfText` — **текущий фокус**: текст через single-channel SDF атлас + кастомный шейдер. ← см. раздел 5.

Регистрация модулей: `features/module/ModuleManager.kt` (импорт + в большом `listOf` блока Render).

Вспомогательное: `render/comet/Earcut.kt` — порт Mapbox earcut (триангуляция с дырами), используется VectorText.

> NB: три похоже названных модуля — мусор для прода. В конце оставить ОДИН рабочий, остальные удалить,
> убрать диагностические логи.

---

## 5. ТЕКУЩАЯ ЗАДАЧА: гладкий текст на CometRenderer

**Проблема:** у CRM нет нормального текстового рендера. Его `TTFFont`/`GlyphMap` кладёт глиф в ячейку
шириной `charWidth` без учёта bearing/fractional metrics → **буквы уезжают** + апскейл атласа = мыло.

**Решение, выбранное пользователем:** SDF (Signed Distance Field). Сейчас реализован **single-channel SDF**
(не полный MSDF — он требует порта msdfgen с edge-coloring, сотни строк, отложено).

**Файл:** `features/module/modules/render/ModuleCometSdfText.kt`

**Как устроено:**
1. Каждый глиф ASCII (32..126) растеризуется в Java2D, строится distance field (EDT Фельзенцвальба),
   пакуется в один атлас 1024² с linear-фильтрацией (`TextureFiltering.SMOOTH`).
2. Кастомный GLSL-шейдер (создаётся из строк через `CometLoaders.STRING`):
   - вершинный = копия `position-texture.vert` (гарантия совпадения атрибутов).
   - фрагмент = `smoothstep(0.5±fwidth, dist)` по каналу .r → AA на любом масштабе.
3. Меш = `VertexFormat.POSITION_TEXTURE` (как `BasicTextureBatch`), рисуется классом `SdfBatch`.

**Последняя правка (на момент хендоффа):** текст был «резаный, в выступах/впадинах» — потому что
distance field строился из бинарной маски 48px (ступенчатый). Переписал `generateCell` на
**суперсэмплинг**: растеризация и distance в `SS=4`× разрешении, потом даунсемпл distance в ячейку.
Собрано и задеплоено (21:49). **НЕ проверено пользователем визуально** — нужно подтверждение.

**Если суперсэмплинг не помог / всё ещё не гладко — варианты по нарастанию:**
- увеличить `SS` (4→8) и/или `EM_SIZE` (48→64) и `SPREAD` (6→8..12). Следить за размером атласа (1024²,
  при переполнении лог `atlas overflow` — увеличить до 2048 или поднять).
- проверить, что шейдер реально применяет `fwidth` (на некоторых драйверах нужен `#extension`/derivatives).
- если углы скруглены при сильном увеличении — это лимит single-channel SDF; апгрейд до **3-канального MSDF**
  на той же инфраструктуре (атлас RGB, в шейдере median(r,g,b)). Это «правильный» финал.

---

## 6. Грабли CometRenderer (выстраданное — НЕ повторять)

1. **DrawMode.TRIANGLES не рисует ничего** — у него НЕТ генератора индексов. Только `DrawMode.QUADS`
   имеет индексы (`vertices/4*6`, паттерн 0,1,2, 2,3,0). Рисовать треугольник как вырожденный квад (a,b,c,c).
2. **Backface culling** — у CRM front-facing = отрицательный cross product (как `BasicRectBatch`:
   вершины x1y1, x1y2, x2y2, x2y1). Треугольники с положительным cross отсекаются → нормализовать winding.
3. **Размер аллокатора** — `Mesh.builder(bytes, ...)` НЕ авторасширяется (`AllocatorOverflowException`).
   Считать БАЙТЫ правильно по формату: `POSITION`=12 б/вершина, `POSITION_TEXTURE`=20 б/вершина (+ индексы).
   На квад (4 верш) POSITION_TEXTURE ≈ 80 б + индексы → брать с запасом (×160 + 4096).
4. **Цвет ставить ДО draw()** через `preDrawRunnable` (как `BasicRectBatch`), не внутри `draw()` после
   `setCurrentProgram()`. Порядок: preDrawRunnable(setColor) → setCurrentProgram → applyShaderColorUniform → applyMatrixUniform → draw.
5. **GL-ресурсы только на render thread** — `BlurProvider`/framebuffer/текстуры создавать лениво в
   `RenderHudCallback`, НЕ через `by lazy` (LB REST-интеграция дёргает свойства с Netty-потока → краш `NoClassDefFoundError`).
6. **Препроцессор шейдеров CRM** (плагин better-compiler): `#version auto`, `#include<matrices>` (даёт
   `projMat`/`modelViewMat`), `#include<shaderColor>` (даёт `shaderColor`), `#inputs{}`/`#outputs{}`/`#inouts{}`
   (атрибуты/varying; `#inouts{vec2 texPos;}` в вершинном генерит `texPos_in` + varying `texPos`). Сэмплер
   объявляется в билдере: `.sampler("u_Texture")`. Фрагмент: `out vec4 fragColor;`.
7. blur зависит от ядра Comet (не от плагина post-effects) — но post-effects НЕ вшит в shadow-jar
   (вшит только better-compiler). Использовать только то, что реально в crm-jar.

### Точки интеграции CRM
- События: `RenderHudCallback.EVENT.register{...}` (кадр HUD, рисует в свой FBO перед GUI),
  `AfterInitializeCallback` (после готовности GL), `RenderWorldCallback`.
- `CRMInstance(scaleSupplier)`: `setupUIMatrix()`/`restoreUIMatrix()`. **scale=1 → physical-pixel space**
  (используем для текста, чтобы атлас был 1:1 с пикселями; gui-координаты тогда умножать на guiScale вручную).
- Цвет: `RenderColor.of(awt.Color | r,g,b,a floats | int)`, `RectColors.oneColor/horizontalGradient/...`.
- Низкоуровнево: `CometRenderer.setCurrentProgram(prog)`, `CRM.getPrograms().POSITION/POSITION_TEXTURE/...`,
  `CRM.applyMatrixUniform()`, `CometRenderer.applyShaderColorUniform()`, `CometRenderer.draw(mesh, false)`.
- Эталон API: `CometRenderer-main/minecraft/general/testmod/.../UIRenderTest.java` и батчи в
  `.../minecraft/batch/impl/`.

---

## 7. Иконки Minecraft (для будущего, напр. броня в TargetHUD)

У LB УЖЕ есть `render/gui/ItemImageAtlas.kt` — на загрузке ресурсов рендерит каждый предмет MC в один
атлас (`BufferedImage` + `Map<Item, Rect2i>`), публичный `getItemImage(item): BufferedImage?`.
План: залить атлас (или per-item) в `GLTexture` через `TextureLoaders.BUFFERED_IMAGE`, рисовать спрайт
квадом с `TextureBorder(u1,v1,u2,v2)` через `BasicTextureBatch`/`RoundedTextureBatch`. Оверлеи
(прочность/кол-во) дорисовывать примитивами CRM. Glint/энчант — отдельно (атлас печёт defaultInstance).

UI-иконки (стрелки/шестерёнки) → проще icon-font тем же текстовым SDF-рендером.

---

## 8. Ключевые файлы

**LiquidBounce (`src/main/kotlin/net/ccbluex/liquidbounce/`):**
- `features/module/modules/render/ModuleCometSdfText.kt` — текущий SDF-рендер текста (ФОКУС).
- `features/module/modules/render/ModuleCometVectorText.kt` — векторный текст (earcut), без AA.
- `features/module/modules/render/ModuleCometTest.kt` — демо примитивов + глиф-атлас.
- `features/module/ModuleManager.kt` — регистрация модулей.
- `render/comet/Earcut.kt` — триангуляция.
- `render/ClientVertexFormats.kt` — фикс HAWEN_ROUNDED_RECT padding.
- `render/gui/ItemImageAtlas.kt` — атлас иконок предметов MC (для иконок).
- `integration/theme/hawen/render/` — незавершённый hawen-рендер-слой (RenderUtil и пр., много TODO).

**CometRenderer-main:**
- `settings.gradle` — урезан до 26.1.
- `minecraft/general/crm/resources/fabric.mod.json` — depends.minecraft фикс.
- `minecraft/general/crm/java/.../minecraft/` — CRM API (CRM, CRMInstance, batch/, font/, event/, blur/).
- `minecraft/minecraft-26.1-fabric/` — версионный модуль (миксины GameRenderer и пр.).

**Build:** `build.gradle.kts` (deps crm), `settings.gradle.kts` (includeBuild убран),
`gradle/libs.versions.toml` (mc=26.1.2, jdk=25).

---

## 9. Что делать дальше (по приоритету)

1. **Подтвердить визуально** суперсэмплированный SDF (`ModuleCometSdfText`). Включить в ClickGUI →
   Render → CometSdfText (другие Comet-модули выключить, чтобы не накладывались). Проверить лог
   на `CometSdfText: built N-glyph SDF atlas` и отсутствие `Render thread/ERROR`.
2. Если гладко — **почистить**: удалить `ModuleCometTest`, `ModuleCometVectorText`, диагностические
   логи в `ModuleCometSdfText`, оставить чистый SDF-рендер; убрать запись из ModuleManager.
3. Если углы скруглены — апгрейд до **3-канального MSDF**.
4. Превратить SDF-рендер из тест-модуля в **переиспользуемый компонент** (класс `CometFont`/`SdfFont`
   отдельно от модуля), на котором строить реальные HUD-элементы.
5. Начать порт реальных HUD-элементов (watermark → arraylist → targethud с иконками брони через ItemImageAtlas).

---

## 10. Рабочий цикл (шпаргалка)

```powershell
# окружение
$env:JAVA_HOME = "C:\Program Files\Java\jdk-25.0.3"; $env:Path = "$env:JAVA_HOME\bin;$env:Path"

# если менял CometRenderer-main:
.\gradlew.bat -p "CometRenderer-main" ":minecraft:minecraft-26.1-fabric:publishToMavenLocal" --no-daemon --console=plain

# собрать LB + задеплоить в Prism
.\gradlew.bat assemble -x generateGitProperties --no-daemon --console=plain
Copy-Item "build\libs\liquidbounce-0.38.1.jar" "C:\Users\caves\AppData\Roaming\PrismLauncher\instances\26.1.2\minecraft\mods\liquidbounce-0.38.1.jar" -Force

# смотреть лог после теста
Get-Content "C:\Users\caves\AppData\Roaming\PrismLauncher\instances\26.1.2\minecraft\logs\latest.log" | Select-String "ERROR|CometSdf|atlas"
```

**Методология (критично):** пользователь требует проверять логику и НЕ галлюцинировать.
При «не видно/не работает» — СНАЧАЛА читать `latest.log` (там точные исключения: AllocatorOverflow,
NoClassDefFound и т.п.), добавлять диагностику (логи числа примитивов, контрольный рабочий
`BasicRectBatch`), а не гадать. Несколько итераций были потеряны на догадках.
