# Figura 1.20 — Security Audit & Disclosure Document

> **⚠ INTERNAL — DO NOT COMMIT TO PUBLIC REPO BEFORE PATCH RELEASE**
>
> Содержит concept-level attack chains. Безопасно публиковать только после того, как FiguraMC выпустит patched release и пользователи обновятся. До тех пор — private GitHub Security Advisory или локальный файл.

---

# Часть I: Краткая версия (RU)

## Disclosure-сводка по уязвимостям Figura 1.20 (Minecraft 1.20.1)

**Назначение:** материал для приватного GitHub Security Advisory в `FiguraMC/figura`. Не предназначен для эксплуатации в дикой природе — содержит fix-описания, не working exploit.

---

### FIG-001 — FSB AvatarInputStream hash bypass [CRITICAL]
**Файл:** `common/src/main/java/org/figuramc/figura/backend2/FSB.java:327-339`
**Суть:** после провала `resultHash.equals(hash)` и `ehash`-проверки шлётся `CloseIncomingStreamPacket`, но **нет `return`**. Управление падает в `target.loadAvatar(tag)`.
**Цепочка:** враждебный Minecraft-сервер с включённым FSB → `S2CUserdataPacket` с фейк-хэшем H для UUID жертвы → стримит произвольный NBT → integrity-check провален но `loadAvatar` выполняется → если target — UUID жертвы, аватар грузится с `isHost=true` + MAX tier → атакерский Lua вызывает `host:sendChatCommand("/op attacker")`.
**Усиливается FIG-012** (cache poisoning) — атака persistent.
**Фикс:** добавить `return` после обоих `sendPacket` вызовов в `acceptDataChunk`.

---

### FIG-002 — CEM avatars автоматически получают MAX tier [CRITICAL]
**Файл:** `common/src/main/java/org/figuramc/figura/permissions/PermissionManager.java:149-153`
**Суть:** `getMobPermissions()` хардкодит `Category.MAX` для любого entity != PLAYER.
**Цепочка:** Minecraft-сервер делает `resource-pack` URL с CEM NBT в `assets/figura/cem/*.nbt` → жертва принимает пак → `loadEntityAvatar` → новый Avatar с MAX permissions (всё кроме OFFSCREEN_RENDERING) → атакерский Lua-сценарий выполняется без trust-промпта.
**Без `isHost=true`** (HostAPI методы no-op), но MAX-тир даёт: unlimited Lua CPU (см. FIG-009), networking, custom sounds, рендеринг.
**Фикс:** CEM аватары запускать на default-tier (DEFAULT или LOW), не MAX. Опционально — добавить per-CEM trust-промпт.

---

### FIG-003 — isHost определяется только по UUID [HIGH]
**Файл:** `common/src/main/java/org/figuramc/figura/avatar/Avatar.java:144-145`
**Суть:** `isHost = type == PLAYER && FiguraMod.isLocal(owner)`. Никакой проверки provenance байтов.
**Архитектурный энейблер** для FIG-001: любой путь, который записывает байты в `LOADED_USERS[localUUID]`, наследует host-привилегии.
**Фикс:** биндить isHost к флагу, выставляемому только в `LocalAvatarLoader.loadAvatar` (диск-путь).

---

### FIG-004 — Unbounded native image decoding [HIGH]
**Файл:** `common/src/main/java/org/figuramc/figura/model/rendering/texture/FiguraTexture.java:72-90`
**Суть:** `byte[] data` (attacker-controlled) → `BufferUtils.createByteBuffer(data.length)` → `NativeImage.read(wrapper)` → JNI → `stbi_load_from_memory`. Без cap на size, без проверки dimensions.
**LWJGL 3.3.1 содержит stb_image ~2.27** с публичными неисправленными CVE: CVE-2019-15058 (TGA OOB), CVE-2021-42716 (PGM OOB read), CVE-2022-28041/28042 (JPEG int overflow / OOB write).
**Цепочка:** атакерская PNG/JPEG в `textures.src` → попадает в native parser → теоретически: heap overflow / UAF → memory corruption → возможный native RCE вне JVM. Гарантированный DoS-by-equip уже сейчас.
**Фикс:** перед `NativeImage.read` отвергать `data.length > 8 MB` и `width*height > 4096*4096` (peek header).

---

### FIG-005 — Opus decoder integer overflow [HIGH]
**Файл:** `common/src/main/java/org/figuramc/figura/mixin/sound/OggAudioStreamMixin.java:257-261`
**Суть:** `new short[samplesPerFrame * packets.size() * channelCount]` — все три множителя из заголовка OGG без валидации.
**Цепочка:** OPUS-файл с `channelCount=0x7FFFFFFF` или maxed `samplesPerFrame` → integer overflow → `NegativeArraySizeException` или OOM → crash клиента. `channelCount=0` даёт divide-by-zero в `injectShortArray`.
**Фикс:** валидировать `channelCount ∈ [1,2]`, `sampleRate ∈ [8000,48000]`, cap `totalSamples` (например, 4M).

---

### FIG-006 — Gzip decompression bomb [HIGH]
**Файлы:**
- `common/src/main/java/org/figuramc/figura/backend2/NetworkStuff.java:517`
- `common/src/main/java/org/figuramc/figura/backend2/FSB.java:337`
- `common/src/main/java/org/figuramc/figura/avatar/local/CacheAvatarLoader.java:62`

**Суть:** `NbtIo.readCompressed(stream)` без `NbtAccounter`-cap.
**Цепочка:** ~10 KB gzip → multi-GB heap → OOM. Усиливается FIG-016 (внутренний resources gzip без cap).
**Фикс:** обернуть все `NbtIo.readCompressed` на untrusted bytes в size-limited InputStream (cap 32 MB), или использовать `NbtIo.read(DataInput, NbtAccounter)`.

---

### FIG-007 — Unbounded WS frames + `readByteArray(Integer.MAX_VALUE)` [HIGH]
**Файлы:**
- `common/src/main/java/org/figuramc/figura/backend2/websocket/FiguraWebSocketAdapter.java:73-82`
- `server-common/.../s2c/S2CUserdataPacket.java:34` и аналоги

**Суть:** nv-websocket-client не имеет app-level cap; S2C-пакеты декодят `byteBuf.readByteArray(Integer.MAX_VALUE)` / `readBytes()` без bound.
**Цепочка:** один пакет → ~2 GB heap allocation → OOM.
**Фикс:** WS-frame cap (например 64 KB для control, 16 MB для bulk); заменить `readByteArray(Integer.MAX_VALUE)` на bounded версии.

---

### FIG-008 — Click/hover events в chat от backend [HIGH]
**Файл:** `common/src/main/java/org/figuramc/figura/backend2/websocket/S2CMessageHandler.java:86-89`
**Суть:** `Component.Serializer.fromJsonLenient` парсит untrusted JSON без strip-а `run_command`/`open_url`/`change_page`.
**Цепочка:** враждебный backend (или MitM) → CHAT-message с "Привет!" + click=`/op attacker` → жертва кликает → команда выполняется.
**Фикс:** рекурсивно удалить click/hover events перед отображением (паттерн `removeClickableObjects` уже есть в TextUtils для других путей).

---

### FIG-009 — MAX tier даёт unlimited Lua CPU [HIGH/DoS]
**Файл:** `common/src/main/java/org/figuramc/figura/permissions/Permissions.java:16-21,30-31`
**Суть:** `INIT_INST`, `TICK_INST`, `WORLD_TICK_INST`, `RENDER_INST`, `COMPLEXITY` все используют `Integer.MAX_VALUE` для MAX.
**Цепочка:** комбинируется с FIG-001 или FIG-002 → атакерский `while true do end` в tick-хуке → freeze клиента.
**Фикс:** установить разумные cap-ы (например 10M INIT, 1M TICK) даже для MAX.

---

### FIG-010 — S2CCustomFSBPacket прямой Lua callback [HIGH]
**Файл:** `common/src/main/java/org/figuramc/figura/server/packets/handlers/s2c/S2CCustomFSBPacketHandler.java:10-19`
**Суть:** `ServerPacketsAPI.handlePacket` (`lua/api/ServerPacketsAPI.java:77-90`) принимает raw bytes от Minecraft-сервера и зовёт зарегистрированный Lua-callback хост-аватара.
**Цепочка:** любой сервер с FSB может пушить байты в Lua жертвы. Импакт зависит от того, что делает зарегистрированный handler — но это by-design attack surface.
**Фикс:** добавить per-server allow-list "доверять serverPackets из этого источника?" с UI промптом.

---

### FIG-011 — EVENT-reload произвольного UUID без подтверждения [HIGH]
**Файл:** `common/src/main/java/org/figuramc/figura/backend2/websocket/S2CMessageHandler.java:74-78`
**Суть:** `event(bytes)` → `AvatarManager.reloadAvatar(uuid)` без user confirmation.
**Цепочка:** оркестрационный примитив для FIG-001 — invalidate cache, force re-fetch с подменёнными байтами.
**Фикс:** rate-limit + scope только к UUID, видимым жертвой; explicit user-pref гейт.

---

### FIG-012 — Cache poisoning [HIGH]
**Файлы:** `FSB.java:338`, `NetworkStuff.java:518`
**Суть:** `CacheAvatarLoader.save(hash, nbt)` вызывается **внутри** провалившегося integrity-пути (FIG-001).
**Цепочка:** одна успешная FIG-001 → байты атакера в локальном кэше навсегда → каждый re-equip берёт малварь с диска без сети.
**Фикс:** save ТОЛЬКО после успешной integrity verification.

---

### FIG-013 — Отсутствие certificate pinning [MEDIUM]
**Файл:** `common/src/main/java/org/figuramc/figura/backend2/trust/KeyStoreHelper.java:30-39`
**Суть:** nv-websocket-client 2.14 имеет hostname verification (CVE-2017-1000209 fixed), но `figurakeystore.jks` загружается и **не устанавливается** в фабрику — мёртвый код. Защита только за счёт системного trust store, без pinning.
**Цепочка:** при компрометации любого публичного CA или misissued cert — MitM `wss://figura...`.
**Фикс:** реально установить bundled trust store через `wsFactory.setSSLContext(customContext)`.

---

### FIG-014 — Unbounded mesh vertex count [MEDIUM/DoS]
**Файл:** `common/src/main/java/org/figuramc/figura/model/FiguraModelPartReader.java:469-513`
**Суть:** `vtx`/`fac` из NBT без count-limit.
**Цепочка:** 50M-vertex mesh → ~600 MB allocation → OOM или GPU crash.
**Фикс:** cap на vertex count (например 100k), gate за `COMPLEXITY` permission уже на load.

---

### FIG-015 — figuraMetatables мутабельна из Lua [MEDIUM]
**Файл:** `common/src/main/java/org/figuramc/figura/lua/FiguraLuaRuntime.java:94-96`
**Суть:** `setGlobal("figuraMetatables", figuraMetatables)` — live mutable reference. Lua может менять `__index` API-объектов.
**Цепочка:** напрямую не даёт escape (Java dispatch не идёт через метатаблицу), но defense-in-depth: если найдут другой баг, метатаблица — pivot.
**Фикс:** обернуть в `ReadOnlyLuaTable` или не экспонировать.

---

### FIG-016 / FIG-017 / FIG-018 — мелкие DoS/info [LOW]
- ResourcesAPI gzip без cap (ResourcesAPI.java:39-40) — амплифицирует FIG-006
- BBmodel outliner recursion (BlockbenchV5Model.java:190-204) — StackOverflow
- Lua chunk name attacker-controlled (FiguraLuaRuntime.java:303) — spoof error traces (косметика)

---

### Минимальный набор фиксов (приоритет)

```diff
// FSB.java:329 — добавить return
   parent.sendPacket(new CloseIncomingStreamPacket(id, StatusCode.INVALID_HASH));
+  return;

// FSB.java:332 — добавить return
   parent.sendPacket(new CloseIncomingStreamPacket(id, StatusCode.OWNERSHIP_CHECK_ERROR));
+  return;

// FSB.java:338 — убрать save до integrity OK (или переместить ниже return-точек)

// PermissionManager.java:149-153 — MAX → DEFAULT
-  PermissionPack.PlayerPermissionPack pack = new PermissionPack.PlayerPermissionPack(CATEGORIES.get(Permissions.Category.MAX), id.toString());
+  PermissionPack.PlayerPermissionPack pack = new PermissionPack.PlayerPermissionPack(CATEGORIES.get(getDefaultCategory()), id.toString());

// FiguraTexture.java:72 — pre-validation
+  if (data.length > 8 * 1024 * 1024) throw new IllegalArgumentException("texture data too large");
+  // peek PNG/JPEG header, reject if declared w*h > 4096*4096

// Avatar.java:144 — isHost через флаг
-  this.isHost = type == EntityType.PLAYER && FiguraMod.isLocal(owner);
+  this.isHost = type == EntityType.PLAYER && FiguraMod.isLocal(owner) && loadedFromDisk;
```

---
---

# Part II: Full Disclosure Documentation (EN)

# Figura 1.20 — Security Vulnerability Disclosure

**Project:** [FiguraMC/figura](https://github.com/FiguraMC/figura)
**Affected versions:** All current commits of the `1.20` branch reviewed against working tree of `Figura-1.20` (mod version 0.1.5+1.20.1)
**Underlying platform:** Minecraft Java Edition 1.20.1 (LWJGL 3.3.1, Log4j ≥ 2.17, Gson 2.10, Netty 4.1.82)
**Disclosure context:** This document is intended for private submission via the project's GitHub Security Advisory mechanism. Proof-of-concept content is provided as conceptual attack chains only; weaponized exploits are not included.
**Audit scope:** Static source review. No fuzzing or live exploitation performed.

---

## Executive Summary

Twelve runtime vulnerabilities were identified that allow a remote attacker — either a hostile Minecraft server with the FSB plugin enabled, or a MitM positioned on the backend WebSocket — to gain elevated capabilities on Figura clients ranging from forced denial of service to host-equivalent capability with persistent compromise. The Figura Lua sandbox itself was found to be well-defended: no direct sandbox-escape vector was identified. Instead, the primary risk surface lies in (a) the trust model that assigns `isHost=true` purely on UUID equality, (b) missing integrity-enforcement after hash validation in the FSB transport, and (c) absence of size and dimension caps on inbound binary assets that are passed directly to native code (LWJGL/stb_image, Concentus Opus decoder).

The most exploitable composition (FIG-001 + FIG-003 + FIG-009 + FIG-012) requires only that a victim joins a malicious Minecraft server. No user interaction beyond joining is required; cache poisoning makes the compromise persist across restarts.

The single native-code escalation surface (FIG-004, STB image decoding) carries known unpatched CVEs in the stb_image version bundled with LWJGL 3.3.1 and is reachable without any user prompt by simply equipping or viewing an avatar whose `textures.src` contains a crafted image.

---

## Table of Contents

1. [FIG-001 — FSB AvatarInputStream hash-mismatch fall-through](#fig-001)
2. [FIG-002 — CEM avatars granted MAX permission tier](#fig-002)
3. [FIG-003 — `isHost` derived solely from owner UUID equality](#fig-003)
4. [FIG-004 — Unbounded native image decoding (STB)](#fig-004)
5. [FIG-005 — Opus decoder integer overflow](#fig-005)
6. [FIG-006 — Unbounded gzip decompression of inbound NBT](#fig-006)
7. [FIG-007 — Unbounded WebSocket frame and packet deserialization](#fig-007)
8. [FIG-008 — Backend chat components with unsanitized interactive events](#fig-008)
9. [FIG-009 — MAX permission tier disables Lua instruction limits](#fig-009)
10. [FIG-010 — `S2CCustomFSBPacket` invokes Lua callbacks with attacker bytes](#fig-010)
11. [FIG-011 — Server `EVENT` triggers reload of arbitrary UUID](#fig-011)
12. [FIG-012 — Persistent cache poisoning after integrity failure](#fig-012)
13. [Composed attack chains](#chains)
14. [Lower-severity findings](#low)
15. [Notes on what was found safe](#safe)
16. [Suggested disclosure timeline](#timeline)

---

<a name="fig-001"></a>
## FIG-001 — FSB AvatarInputStream hash-mismatch fall-through

**Severity:** Critical
**CVSS:3.1 vector:** `AV:N/AC:L/PR:N/UI:R/S:C/C:H/I:H/A:H` (score 9.6)
**Component:** `common/src/main/java/org/figuramc/figura/backend2/FSB.java`
**Affected lines:** 327–339, `FSB.AvatarInputStream.acceptDataChunk`
**Class:** CWE-755 (Improper Handling of Exceptional Conditions)

### Summary
After computing the SHA hash of an inbound avatar payload and finding it does not match the hash the server claimed, the FSB receiver sends a `CloseIncomingStreamPacket` to the server but does **not** return from `acceptDataChunk`. Execution falls through and the unverified bytes are decompressed, parsed as NBT, and loaded as the target avatar. The same logic applies to the `ehash` (entitlement / ownership) check on the host's own avatar.

### Vulnerable code
```java
// FSB.java:327-339
Hash resultHash = Utils.getHash(avatarData);
if (!resultHash.equals(hash)) {
    parent.sendPacket(new CloseIncomingStreamPacket(id, StatusCode.INVALID_HASH));
    // missing: return;
}
if (FiguraMod.isLocal(target.id) && !parent.getEHash(hash).equals(ehash)) {
    parent.sendPacket(new CloseIncomingStreamPacket(id, StatusCode.OWNERSHIP_CHECK_ERROR));
    // missing: return;
}
try {
    CompoundTag tag = NbtIo.readCompressed(bais);
    target.loadAvatar(tag);
    CacheAvatarLoader.save(hash.toString(), tag); // !!! cache poisoning
    ...
}
```

### Reachability / preconditions
- Victim runs Figura with FSB enabled (default behaviour on servers that advertise FSB support; the client-side flag `figura$allowFigura` defaults to `true` for new servers — see `ServerDataMixin.java:19`).
- Victim joins a Minecraft server that runs Figura's `server-common` (FSB) plugin or any reimplementation that speaks the same wire protocol.
- No further user interaction is required after joining.

### Conceptual attack chain
1. The hostile server initiates the standard FSB handshake; the client accepts because `figura$allowFigura` defaults to true.
2. The server sends an `S2CUserdataPacket` claiming that the client's *own* UUID has an avatar with hash `H`.
3. The client emits `C2SFetchAvatarPacket` and the server responds with a stream of `AvatarDataPacket` chunks containing arbitrary NBT, whose SHA does not equal `H`.
4. On the final chunk, `acceptDataChunk` computes the SHA, finds mismatch, sends `CloseIncomingStreamPacket(StatusCode.INVALID_HASH)`. Execution continues. `NbtIo.readCompressed` succeeds on the attacker's bytes; `target.loadAvatar(tag)` is called.
5. Because the target UUID is the local player's UUID, `Avatar(localUUID)` is constructed with `isHost=true` (FIG-003) and `Permissions = MAX` (since `PermissionManager.get(localUUID)` auto-grants MAX in `PermissionManager.java:131-147`).
6. The attacker's Lua executes in tick context with full `HostAPI` capability (`sendChatCommand`, `sendChatMessage`, `setClipboard`, `swingArm`, `attack`, `use`) and no CPU budget enforcement (FIG-009).
7. The NBT is cached on disk under hash `H` (FIG-012); the compromise persists across game restarts.

### Impact
- Arbitrary chat commands issued as the victim, including any command the victim is authorised to run on their server (e.g. `/op`, `/give`, `/tp`, `/msg`, `/trade` with mod-server plugins).
- Clipboard manipulation (phishing, cryptocurrency address replacement).
- Programmatic control of player actions (auto-attack, auto-use, swing animations).
- Outbound HTTP via `NetworkingAPI` at MAX tier — exfiltration of any data Lua can observe.
- Persistent: cached avatar is re-loaded from disk on every re-equip.

### Mitigation (immediate, single-commit fix)
```diff
@@ FSB.java:327-339 @@
   Hash resultHash = Utils.getHash(avatarData);
   if (!resultHash.equals(hash)) {
       parent.sendPacket(new CloseIncomingStreamPacket(id, StatusCode.INVALID_HASH));
+      return;
   }
   if (FiguraMod.isLocal(target.id) && !parent.getEHash(hash).equals(ehash)) {
       parent.sendPacket(new CloseIncomingStreamPacket(id, StatusCode.OWNERSHIP_CHECK_ERROR));
+      return;
   }
```

### Recommended hardening beyond the immediate fix
- Move `CacheAvatarLoader.save(...)` after a successful structural validation of the NBT (e.g. compute hash of the *decoded* representation and compare to the claimed hash again post-parse).
- Reject any inbound avatar whose declared hash is not currently equipped by *any* online player observable to the local client — i.e. the server is allowed to deliver only avatars the user has already implicitly requested.

---

<a name="fig-002"></a>
## FIG-002 — CEM avatars granted MAX permission tier without trust prompt

**Severity:** Critical
**CVSS:3.1 vector:** `AV:N/AC:L/PR:N/UI:R/S:C/C:H/I:H/A:H` (score 9.6)
**Component:** `common/src/main/java/org/figuramc/figura/permissions/PermissionManager.java`
**Affected lines:** 149–153
**Class:** CWE-269 (Improper Privilege Management)

### Summary
The `getMobPermissions` factory unconditionally returns a permission pack initialised from `Permissions.Category.MAX` for any entity that is not a player. The CEM (Custom Entity Model) avatar loader uses this pack for every avatar shipped via a server-side resource pack. As a result, any Minecraft server that delivers a resource pack containing a `cem/*.nbt` file can execute Lua at MAX tier on the viewer's client with no per-avatar trust prompt.

### Vulnerable code
```java
// PermissionManager.java:149-153
public static PermissionPack.PlayerPermissionPack getMobPermissions(UUID id) {
    PermissionPack.PlayerPermissionPack pack = new PermissionPack.PlayerPermissionPack(
        CATEGORIES.get(Permissions.Category.MAX), id.toString());
    pack.insert(Permissions.OFFSCREEN_RENDERING, 0, FiguraMod.MOD_ID);
    return pack;
}
```

### Reachability / preconditions
- Victim accepts a server resource pack (Minecraft prompts but many players auto-accept).
- The resource pack contains an avatar at `assets/figura/cem/<namespace>/<file>.nbt`.
- The corresponding entity type spawns near or is viewed by the victim.

### Conceptual attack chain
1. Server administrator (or attacker hosting a public server) configures `server.properties: resource-pack=<URL>` pointing to a crafted pack.
2. Victim joins, prompted to accept the pack, accepts.
3. `LocalAvatarLoader.loadCEM` (`LocalAvatarLoader.java:44-72`) iterates `cem/*.nbt` entries and stores them in `CEM_AVATARS`.
4. A zombie (or any entity matched by the pack's CEM mapping) spawns in render range.
5. `AvatarManager.getAvatarForEntity` constructs a new Avatar with `permissions = getMobPermissions(...)` → MAX tier.
6. The avatar's Lua runs with MAX-tier permissions: unlimited instruction count (FIG-009), networking, custom-sounds, large-buffer, full mesh complexity.
7. `isHost` is `false` (because entity type ≠ PLAYER), so `HostAPI.sendChatCommand` etc. no-op. Capability is bounded to: arbitrary outbound HTTP, arbitrary local DoS, custom-sound playback, large memory consumption.

### Impact
- Network exfiltration via `NetworkingAPI` (e.g. fingerprinting of the player's mod list, IP-based recon, telemetry).
- Audio/visual harassment with no playback limits.
- Persistent DoS while connected to the malicious server, and on subsequent connections that re-deliver the pack.
- **NOT a direct host takeover** (because `isHost=false`), but a meaningful escalation: untrusted code runs at the *highest* tier on the viewer machine without any indication or trust prompt.

### Mitigation
```diff
@@ PermissionManager.java:149-153 @@
   public static PermissionPack.PlayerPermissionPack getMobPermissions(UUID id) {
-      PermissionPack.PlayerPermissionPack pack = new PermissionPack.PlayerPermissionPack(
-          CATEGORIES.get(Permissions.Category.MAX), id.toString());
+      PermissionPack.PlayerPermissionPack pack = new PermissionPack.PlayerPermissionPack(
+          CATEGORIES.get(getDefaultCategory()), id.toString());
       pack.insert(Permissions.OFFSCREEN_RENDERING, 0, FiguraMod.MOD_ID);
       return pack;
   }
```

### Recommended hardening
- Gate CEM avatars behind the same trust prompt the user sees for player avatars (or behind a config-toggle that defaults to off).
- Apply a strict subset of capabilities to non-player avatars regardless of tier (e.g. `NETWORKING` always blocked).

---

<a name="fig-003"></a>
## FIG-003 — `isHost` derived solely from owner UUID equality

**Severity:** High (architectural; enabler for FIG-001)
**CVSS:3.1 vector:** `AV:N/AC:H/PR:N/UI:R/S:C/C:H/I:H/A:H` (score 8.0) — counted standalone, since the actual exploit is via FIG-001
**Component:** `common/src/main/java/org/figuramc/figura/avatar/Avatar.java`
**Affected lines:** 144–145
**Class:** CWE-345 (Insufficient Verification of Data Authenticity)

### Summary
The `isHost` flag, which gates the entirety of `HostAPI` and several other privileged Lua surfaces, is set from the equality `FiguraMod.isLocal(owner)` — i.e. owner UUID equals the local Minecraft player's UUID. There is no check on the provenance of the NBT bytes used to construct the avatar. Any code path that places attacker-supplied bytes into `LOADED_USERS[localUUID]` therefore inherits host-level capabilities.

### Vulnerable code
```java
// Avatar.java:144-145
this.isHost = type == EntityType.PLAYER && FiguraMod.isLocal(owner);
this.permissions = type == EntityType.PLAYER ? PermissionManager.get(owner) : ...;
```

### Reachability
Reachable via:
- FIG-001 (FSB hash bypass) — primary exploitation path.
- `AvatarManager.setAvatar(localUUID, attackerNbt)` if any code path accepts that call with untrusted bytes.
- The `/figura set_avatar` command (`AvatarManager.java:303-339`) — local user only, but if `<src>` resolves to a network-loaded avatar (e.g. another player's), this becomes a confused-deputy primitive.
- `NetworkStuff.getAvatar` (`NetworkStuff.java:493-525`) — note: the HTTP path on the backend does *not* perform any integrity check at all, relying on TLS to the backend; cf. FIG-013.

### Impact
This is the architectural defect that turns FIG-001 from "denial of service via OOM" into "host-equivalent RCE in the Minecraft client context". The fix in FIG-001 alone closes the FSB-specific path, but a second, distinct vector via `NetworkStuff.getAvatar` remains open if/when the backend is malicious or MitM-ed.

### Mitigation
Introduce a side-channel flag that is set exclusively by `LocalAvatarLoader.loadAvatar` (the disk-load path that runs the user's own confirmed avatar):

```diff
@@ Avatar.java:144-145 @@
-  this.isHost = type == EntityType.PLAYER && FiguraMod.isLocal(owner);
+  this.isHost = type == EntityType.PLAYER && FiguraMod.isLocal(owner) && this.loadedFromTrustedSource;
```

Set `loadedFromTrustedSource` only when the NBT was read from `LocalAvatarLoader` (disk path), never from a network-sourced load. Re-evaluate all `HostAPI` permission semantics against this flag.

---

<a name="fig-004"></a>
## FIG-004 — Unbounded native image decoding (STB)

**Severity:** High (DoS guaranteed, native RCE conditional on stb_image CVE chain)
**CVSS:3.1 vector:** `AV:N/AC:H/PR:N/UI:R/S:C/C:H/I:H/A:H` (score 8.0)
**Component:** `common/src/main/java/org/figuramc/figura/model/rendering/texture/FiguraTexture.java`
**Affected lines:** 72–90, 132–139, 293–298
**Class:** CWE-770 (Allocation of Resources Without Limits), CWE-119 (downstream)

### Summary
Avatar-supplied PNG/JPEG/GIF/BMP/TGA/PSD bytes are taken from the NBT `textures.src` map, copied into an off-heap `ByteBuffer` allocated to the exact attacker-controlled byte length, and passed to Mojang's `NativeImage.read`, which delegates to `org.lwjgl.stb.STBImage.stbi_load_from_memory`. No size cap, no MIME validation, no dimension peek, and no `TEXTURE_SIZE` permission check is applied on this path (the permission check exists only for Lua-constructed textures in `Avatar.registerTexture(..., ignoreSize=false)`).

LWJGL 3.3.1 (the version bundled with Minecraft 1.20.1) ships an stb_image version inherited from LWJGL 3.3.0 (December 2021), predating the security fixes in stb_image 2.28 (March 2023). Multiple unpatched CVEs are reachable through this path.

### Vulnerable code
```java
// FiguraTexture.java:72-90
public FiguraTexture(Avatar owner, String name, byte[] data) {
    super(new FiguraIdentifier("avatar_tex/" + owner.owner + "/" + UUID.randomUUID()));

    NativeImage image;
    try {
        ByteBuffer wrapper = BufferUtils.createByteBuffer(data.length); // unbounded off-heap allocation
        wrapper.put(data);
        wrapper.rewind();
        image = NativeImage.read(wrapper);                              // → stbi_load_from_memory
    } catch (IOException e) {
        FiguraMod.LOGGER.error("", e);
        image = new NativeImage(1, 1, true);
    }
    ...
}
```

And later (`FiguraTexture.java:137`):
```java
TextureUtil.prepareImage(this.getId(), texture.getWidth(), texture.getHeight()); // → glTexImage2D with stb-decoded dimensions
```

### Relevant unpatched CVEs in the stb version bundled with LWJGL 3.3.1

| CVE | Affected versions | Class | Decoder |
|---|---|---|---|
| CVE-2019-15058 | ≤ 2.23 | heap buffer over-read | TGA (`stbi__tga_load`) |
| CVE-2021-42715 | ≤ 2.27 | infinite loop (DoS) | HDR |
| CVE-2021-42716 | ≤ 2.27 | OOB read up to ~1024 B heap | PGM 16-bit |
| CVE-2022-28041 | ≤ 2.27 | signed integer overflow | JPEG DC coeff |
| CVE-2022-28042 | ≤ 2.27 | OOB write | JPEG Huffman tables |
| Issue #311 | 2.27 | heap-buffer-overflow read size 2 | PNG (`stbi__reduce_png`) |

### Reachability
Two avenues, both unauthenticated and no-interaction:
- Equipping or viewing a player wearing a malicious avatar (`AvatarRenderer.java:88-95` iterates every entry in `textures.src` and calls `new FiguraTexture(..., bytes)`).
- A server-supplied CEM resource pack delivering an avatar via FIG-002.

### Conceptual exploitation surface

A malformed image in `textures.src` triggers native code paths in `stb_image.c`. Three distinct outcomes, in increasing order of attacker capability and decreasing order of reliability:

1. **Guaranteed DoS (any version of stb).** Allocating a `ByteBuffer` of `data.length` for a 200 MB PNG OOMs the JVM. Declaring 65536×65536 dimensions in the IHDR header causes `glTexImage2D` to attempt a ~16 GB GPU allocation, crashing the driver. Both reliably crash the victim's client.

2. **Information disclosure via OOB read primitives.** CVE-2021-42716 (PGM) leaks up to ~1024 bytes of heap memory adjacent to the decode buffer; CVE-2019-15058 (TGA) similar pattern. The attacker cannot choose which bytes leak, but careful heap shaping can place predictable JVM internal structures adjacent to the decode buffer, allowing partial ASLR defeat (leaking pointers into libjvm/libc).

3. **Native memory corruption via OOB write primitives.** CVE-2022-28042 (JPEG Huffman) provides a heap write with attacker influence over both location offset and overflow content via a crafted Huffman table definition. The classic chain is:
   - Stage 1: OOB read for info leak (defeats ASLR for libc/libjvm).
   - Stage 2: OOB write to overwrite a function pointer or vtable adjacent in heap (e.g. a JNI handle table entry).
   - Stage 3: Trigger control-flow transfer to attacker-controlled gadget chain (ROP via mprotect).

   This chain is **not** publicly weaponized for the specific stb-in-LWJGL build at the time of this writing. Constructing it would require:
   - Identifying exact stb_image build flags used by LWJGL 3.3.1 per platform.
   - Per-target heap layout analysis (JVM version + OS).
   - ROP gadget extraction from each shipped binary.
   - A delivery primitive that places the right object adjacent to the decode buffer in heap.

   Reliability would vary widely across victim machines. A universal exploit is unlikely; a targeted exploit (specific OS/JVM/LWJGL combination) is plausible for a motivated actor.

### Impact
- **DoS:** Trivial and reliable. Equips → victim crashes.
- **Information disclosure:** Plausible with engineering effort. Could leak adjacent JVM heap contents including chat history, player-list state, mod internals.
- **Native code execution:** Conditional on (a) ongoing reachability of an unpatched stb CVE class, (b) per-target heap-layout exploitation work. Achievable in principle; not a click-and-pwn at this writing.

### Mitigation (closes class of attack regardless of upstream stb status)
Three short defensive layers, all in `FiguraTexture.java:72`:

```java
public FiguraTexture(Avatar owner, String name, byte[] data) {
    super(new FiguraIdentifier(...));

    // Layer 1: cap raw bytes
    final int MAX_TEXTURE_BYTES = 8 * 1024 * 1024; // 8 MB
    if (data == null || data.length == 0 || data.length > MAX_TEXTURE_BYTES) {
        throw new IllegalArgumentException("Texture data out of bounds: " + (data == null ? 0 : data.length));
    }

    // Layer 2: peek header to validate declared dimensions before allocating off-heap buffer
    Dimensions d = peekImageDimensions(data); // implements PNG IHDR, JPEG SOFn, GIF LSD, BMP DIB
    final int MAX_DIM = 4096;
    if (d == null || d.width > MAX_DIM || d.height > MAX_DIM || d.width <= 0 || d.height <= 0) {
        throw new IllegalArgumentException("Texture dimensions out of bounds");
    }

    // Layer 3: actual decode
    NativeImage image;
    try { ... NativeImage.read(wrapper); ... }
    ...
}
```

Apply the same cap on the Lua-reachable `TextureAPI.read` path (`TextureAPI.java:85-101`).

### Note on disclosure scope
The image-parsing native attack surface is upstream of Figura — it ultimately lives in LWJGL/stb_image. Figura is responsible for not feeding unbounded attacker data into it. The mitigation above is necessary and sufficient for Figura regardless of whether LWJGL upgrades stb_image. A complementary upstream report to LWJGL maintainers (to bump bundled stb to ≥ 2.30) is desirable but out of scope of this advisory.

---

<a name="fig-005"></a>
## FIG-005 — Opus decoder integer overflow

**Severity:** High (DoS)
**CVSS:3.1 vector:** `AV:N/AC:L/PR:N/UI:R/S:U/C:N/I:N/A:H` (score 6.5)
**Component:** `common/src/main/java/org/figuramc/figura/mixin/sound/OggAudioStreamMixin.java`
**Affected lines:** 102–106, 257–261
**Class:** CWE-190 (Integer Overflow or Wraparound), CWE-369 (Divide By Zero)

### Summary
The mixin into Mojang's `OggAudioStream` adds an Opus-decoding path that allocates a `short[totalSamples]` where `totalSamples = samplesPerFrame * packets.size() * channelCount`. All three multipliers are attacker-controlled, read from the OGG container without bounds validation. A crafted Opus header can produce any of: integer overflow (negative array size → `NegativeArraySizeException`), unbounded `short[]` allocation (OOM), divide-by-zero in downstream `injectShortArray`.

### Vulnerable code
```java
// OggAudioStreamMixin.java:257-261
byte[] firstPacket = packets.get(0).dumpToStandardFormat();
int samplesPerFrame = OpusPacketInfo.getNumSamplesPerFrame(firstPacket, 0, figura$sampleRate);
int totalSamples = samplesPerFrame * packets.size() * figura$channelCount;
short[] decoded = new short[totalSamples];
```

```java
// OggAudioStreamMixin.java:102-106 (channel/rate values taken from IdHeader, no validation)
figura$channelCount = idHeader.getOutputChannelCount();
figura$sampleRate = idHeader.getInputSampleRate();
```

### Reachability
Avatar `customSounds` entries (`Avatar.java:1132-1141`) are loaded as raw bytes through `new OggAudioStream(byteArrayInputStream)`, with no size cap on `data.length` and no per-avatar sound-count cap. Reachable identically via FIG-001 (FSB) or FIG-002 (CEM).

### Conceptual attack
Craft an OPUS container whose `IdHeader.outputChannelCount` is `0x7FFFFFFF` (or `0`); set `samplesPerFrame` to a maxed legitimate value; include enough Opus packets to overflow the `int` multiplication or to consume gigabytes of memory.

### Impact
Reliable client crash on equip. No host code execution (Concentus is pure Java); failure mode is JVM OOM or unchecked exception terminating the audio thread.

### Mitigation
```java
// In OggAudioStreamMixin, on header parse:
if (figura$channelCount < 1 || figura$channelCount > 8)
    throw new IOException("Invalid Opus channelCount: " + figura$channelCount);
if (figura$sampleRate < 8000 || figura$sampleRate > 48000)
    throw new IOException("Invalid Opus sampleRate: " + figura$sampleRate);

// On totalSamples compute:
long total = (long) samplesPerFrame * packets.size() * figura$channelCount;
final long MAX_SAMPLES = 4_000_000L; // ~80s of stereo audio at 48kHz
if (total <= 0 || total > MAX_SAMPLES)
    throw new IOException("Opus stream exceeds max samples: " + total);
short[] decoded = new short[(int) total];
```

Also enforce a per-sound byte-cap (e.g. 2 MB) and a per-avatar total sound-bytes cap in `Avatar.loadSound`.

---

<a name="fig-006"></a>
## FIG-006 — Unbounded gzip decompression of inbound NBT

**Severity:** High (DoS)
**CVSS:3.1 vector:** `AV:N/AC:L/PR:N/UI:R/S:U/C:N/I:N/A:H` (score 6.5)
**Components:**
- `common/src/main/java/org/figuramc/figura/backend2/NetworkStuff.java:517`
- `common/src/main/java/org/figuramc/figura/backend2/FSB.java:337`
- `common/src/main/java/org/figuramc/figura/avatar/local/CacheAvatarLoader.java:62`

**Class:** CWE-409 (Improper Handling of Highly Compressed Data — "decompression bomb")

### Summary
All three avatar load paths invoke `NbtIo.readCompressed(inputStream)` against attacker-controlled bytes (or post-FIG-001, cached attacker bytes). Mojang's `NbtIo.readCompressed` wraps the stream in a plain `GZIPInputStream` without an `NbtAccounter` size cap. A few-KB gzip blob can expand to multi-gigabyte heap consumption.

### Vulnerable code
```java
// CacheAvatarLoader.java:62
target.loadAvatar(NbtIo.readCompressed(Files.newInputStream(path)));
```

### Reachability
Every avatar received from any source (backend HTTP, FSB stream, local cache) passes through one of these calls. Achievable by any malicious server or by any avatar uploaded to a compromised backend.

### Impact
JVM OOM termination. With heap sizes of 2 GB typical for modded Minecraft, a 1000:1 gzip ratio achievable with structured zero-byte payloads makes a ~2 MB input sufficient.

### Mitigation
Use a size-bounded wrapping stream:

```java
public static CompoundTag readBounded(InputStream raw, long maxUncompressed) throws IOException {
    InputStream limited = new BoundedInputStream(new GZIPInputStream(raw), maxUncompressed);
    try (DataInputStream dis = new DataInputStream(new BufferedInputStream(limited))) {
        return NbtIo.read(dis, NbtAccounter.create(maxUncompressed));
    }
}
```

Apply with `maxUncompressed = 32 * 1024 * 1024` (32 MB) at all three call sites. Reject and disconnect if the bound is exceeded.

---

<a name="fig-007"></a>
## FIG-007 — Unbounded WebSocket frame and packet deserialization

**Severity:** High (DoS)
**CVSS:3.1 vector:** `AV:N/AC:L/PR:N/UI:R/S:U/C:N/I:N/A:H` (score 6.5)
**Components:**
- `common/src/main/java/org/figuramc/figura/backend2/websocket/FiguraWebSocketAdapter.java:73-82`
- `server-common/src/main/java/.../s2c/S2CUserdataPacket.java:34` and similar packet classes
- `server-common/.../IFriendlyByteBuf.java:145-147`

**Class:** CWE-770 (Allocation of Resources Without Limits)

### Summary
The nv-websocket-client adapter applies no application-layer frame-size cap. Several S2C packet deserializers invoke `byteBuf.readByteArray(Integer.MAX_VALUE)` or `readBytes()` (which is defined as `readBytes(readableBytes())`). A single packet of ~2 GB can therefore drive a contiguous JVM allocation of the same size before validation.

### Vulnerable code
```java
// S2CUserdataPacket.java:34
this.prideBadges = BitSet.valueOf(byteBuf.readByteArray(Integer.MAX_VALUE));
```

### Reachability
- Any backend connection (legitimate or MitM-positioned) can deliver an arbitrarily sized binary frame.
- Any Minecraft server can deliver an arbitrarily sized plugin-channel packet to any S2C handler.

### Impact
Reliable JVM OOM. No code-execution vector identified, but on shared hardware (modded clients with 4–8 GB heap), a single packet can knock the client off.

### Mitigation
- Add a cap in `FiguraWebSocketAdapter.onBinaryMessage`: reject frames > 16 MB.
- Replace every `readByteArray(Integer.MAX_VALUE)` with a bounded version sized appropriately per packet semantics.
- Replace `IFriendlyByteBuf.readBytes()` with an explicit-length variant on the read side.

---

<a name="fig-008"></a>
## FIG-008 — Backend chat components with unsanitized interactive events

**Severity:** High (Social Engineering / Command Injection)
**CVSS:3.1 vector:** `AV:N/AC:L/PR:N/UI:R/S:U/C:H/I:H/A:N` (score 7.6)
**Component:** `common/src/main/java/org/figuramc/figura/backend2/websocket/S2CMessageHandler.java`
**Affected lines:** 86–89
**Class:** CWE-79 (cross-context: command injection via chat interactive event)

### Summary
The CHAT message handler parses untrusted JSON via `TextUtils.tryParseJson` followed by `Component.Serializer.fromJsonLenient`. The resulting `Component` is displayed in the player's chat with all interactive events intact — `clickEvent`, `hoverEvent`, suggest_command, run_command, open_url, change_page, copy_to_clipboard.

### Reachability
- Compromised or malicious backend.
- MitM-positioned attacker (less likely given hostname verification; cf. FIG-013).

### Conceptual attack
Backend pushes a chat component containing visible text "Welcome back!" with a `clickEvent.action = "run_command"` and `value = "/op attackerName"`. The player sees an innocuous message; clicking it issues the command as the player.

### Impact
- Privilege escalation via command execution as the victim on the server they are connected to.
- Clipboard manipulation (silently overwriting clipboard with attacker URL or cryptocurrency address).
- Open arbitrary URL on click (drive-by phishing).

### Mitigation
Recursively strip `clickEvent` and `hoverEvent` from the component tree before displaying. A pattern is already implemented elsewhere in the codebase (`removeClickableObjects` is used in `ChatComponentMixin.java:60-62` for the related `figura_function` path) — extend or reuse it here.

---

<a name="fig-009"></a>
## FIG-009 — MAX permission tier disables Lua instruction limits

**Severity:** High (DoS)
**CVSS:3.1 vector:** `AV:N/AC:L/PR:N/UI:R/S:U/C:N/I:N/A:H` (score 6.5)
**Component:** `common/src/main/java/org/figuramc/figura/permissions/Permissions.java`
**Affected lines:** 16–21, 30–31
**Class:** CWE-770

### Summary
At the MAX permission tier, the per-tick Lua instruction caps (`INIT_INST`, `TICK_INST`, `WORLD_TICK_INST`, `RENDER_INST`, `WORLD_RENDER_INST`, `ANIMATION_INST`) and the model complexity cap (`COMPLEXITY`) are set to `Integer.MAX_VALUE`. The LuaJ instruction hook (`FiguraLuaRuntime.java:520-523`) thus only fires after ~2.1 billion bytecodes per tick — equivalent to no limit at all on modern CPUs.

### Reachability
Combined with FIG-001 (host avatar) or FIG-002 (CEM); also via legitimate user configuration if the victim sets `Configs.DEFAULT_PERMISSION_LEVEL` to MAX.

### Impact
Equip-induced freeze. The avatar's tick handler executes `while true do end` and the LuaJ hook never fires, hanging the render thread.

### Mitigation
Reduce MAX-tier caps to enforced, generous-but-real ceilings:
```java
public static final Permissions INIT_INST = new Permissions("Init Instructions Limit", true,
    0, 32_768, 65_536, 1_048_576, 10_000_000);  // not Integer.MAX_VALUE
```
Apply analogously to `TICK_INST` (cap to ~1M), `RENDER_INST`, etc.

---

<a name="fig-010"></a>
## FIG-010 — `S2CCustomFSBPacket` invokes Lua callbacks with attacker bytes

**Severity:** High (Design Flaw)
**CVSS:3.1 vector:** `AV:N/AC:L/PR:N/UI:R/S:U/C:H/I:H/A:H` (score 8.8 if Lua callback is exploitable)
**Components:**
- `common/src/main/java/org/figuramc/figura/server/packets/handlers/s2c/S2CCustomFSBPacketHandler.java:10-19`
- `common/src/main/java/org/figuramc/figura/lua/api/ServerPacketsAPI.java:77-90`

**Class:** CWE-501 (Trust Boundary Violation)

### Summary
The `S2CCustomFSBPacket` handler forwards arbitrary raw bytes from a Minecraft server directly into `ServerPacketsAPI.handlePacket`, which invokes the host avatar's registered Lua callback. By design, this exposes the host avatar's Lua to attacker input from the server. The handler does not verify that the host has consented to receive packets from this server.

### Reachability
Any Minecraft server with the FSB plugin (or any custom plugin sending the appropriate channel ID) can push payloads to the local avatar's Lua handler.

### Impact
Bounded by what the avatar's own Lua callback does with the bytes. If the callback parses the bytes into a structure used to drive `HostAPI` (e.g. "if packet.cmd then host:sendChatCommand(packet.cmd) end"), the server controls the victim's commands.

### Mitigation
- Add a per-server consent prompt the first time a server attempts to send a custom packet to the local avatar.
- Provide a Lua-level API that lets the avatar author register a packet-source filter (e.g. only accept from servers in an allow-list).
- Document this attack surface prominently in the avatar developer docs.

---

<a name="fig-011"></a>
## FIG-011 — Server `EVENT` triggers reload for arbitrary UUID without confirmation

**Severity:** High (Orchestration primitive for FIG-001 / FIG-006)
**CVSS:3.1 vector:** `AV:N/AC:L/PR:N/UI:N/S:U/C:N/I:L/A:L` (score 5.4 standalone; higher in composition)
**Component:** `common/src/main/java/org/figuramc/figura/backend2/websocket/S2CMessageHandler.java`
**Affected lines:** 74–78

### Summary
The backend can push an `EVENT` message that forces the client to invalidate its avatar cache for any UUID and refetch. There is no user confirmation, no rate limit, and no scope restriction to UUIDs the local player has interacted with.

### Vulnerable code
```java
// S2CMessageHandler.java:74-78
private static void event(ByteBuffer bytes) {
    UUID uuid = new UUID(bytes.getLong(), bytes.getLong());
    if (FSB.instance().isPlayerConnected(uuid)) return;
    AvatarManager.reloadAvatar(uuid);
}
```

### Impact standalone
Cache thrashing → bandwidth consumption → backend resource exhaustion. Limited direct impact.

### Impact in composition
This is the timing primitive that lets a malicious backend orchestrate the FIG-006 decompression-bomb path or the FIG-001-via-HTTP-backend path: invalidate cache → force client to re-download under attacker's control.

### Mitigation
- Rate-limit `event` to N reloads / minute.
- Scope to UUIDs currently visible to the local player (online in same world).
- Add a per-user setting to require explicit confirmation for any avatar load triggered by EVENT.

---

<a name="fig-012"></a>
## FIG-012 — Persistent cache poisoning after integrity failure

**Severity:** High (Persistence Multiplier)
**CVSS:3.1 vector:** `AV:N/AC:L/PR:N/UI:R/S:C/C:H/I:H/A:H` (score 9.6 in composition with FIG-001)
**Components:**
- `common/src/main/java/org/figuramc/figura/backend2/FSB.java:338`
- `common/src/main/java/org/figuramc/figura/backend2/NetworkStuff.java:518`
- `common/src/main/java/org/figuramc/figura/avatar/local/CacheAvatarLoader.java` (save path)

**Class:** CWE-345 (Persistent Insufficient Verification of Data Authenticity)

### Summary
`CacheAvatarLoader.save(hash, nbt)` is invoked from within the same `try` block that the FIG-001 fall-through reaches. As a result, attacker-supplied NBT that failed the SHA check is still written to the local disk cache under the *claimed* hash. Subsequent `UserData.loadData` calls go through `CacheAvatarLoader.checkAndLoad` (`UserData.java:30`), which consults the disk cache *before* the network, returning the malicious NBT on every future load of that avatar identity.

### Impact
- Compromise persists across game restarts.
- Compromise survives the user changing servers (attack delivered via server A is reapplied next time the user equips avatar identity *H*, regardless of where the bytes are served from).
- Even when the FIG-001 logic bug is patched, any client whose cache was poisoned before the patch remains compromised until cache is manually cleared.

### Mitigation
- Move the `CacheAvatarLoader.save` call so it executes only after a successful integrity check (i.e. after the proposed `return` statements in FIG-001).
- On client start, validate every cache entry's filename-hash against its content-hash; quarantine mismatches.
- Provide a UI button to clear the disk cache and rebuild from backend.

---

<a name="chains"></a>
## Composed attack chains

### Chain α: "Full client takeover via hostile Minecraft server" (most severe)

**Composes:** FIG-001 + FIG-003 + FIG-009 + FIG-012
**Severity:** Critical (composed CVSS 9.6+)
**Preconditions:** Victim joins a Minecraft server controlled by attacker. Victim has Figura installed with FSB allowed (default-on).
**Steps (conceptual):**
1. Server sends FSB handshake; client transitions to FSB-connected state.
2. Server sends `S2CUserdataPacket` claiming the client's own UUID has avatar with arbitrary hash `H`.
3. Client requests the avatar; server streams attacker-crafted NBT.
4. FIG-001 fall-through allows the NBT to be loaded despite hash mismatch.
5. FIG-003 grants `isHost=true` because the target UUID matches local player UUID.
6. FIG-009 removes any meaningful instruction limit at MAX tier.
7. Attacker Lua runs with full `HostAPI`: emits chat commands as victim.
8. FIG-012 caches the malicious bytes on disk; persistence achieved.

**Result:** Server administrator can effectively take over the Minecraft account of any victim joining their server while Figura is installed, until Figura is uninstalled or patched and the cache is cleared.

### Chain β: "Capability escalation via resource pack"

**Composes:** FIG-002 + FIG-009 + (FIG-005 or FIG-006 for DoS amplification)
**Severity:** High
**Preconditions:** Victim accepts server resource pack.
**Steps:** Server pack contains CEM avatar → MAX-tier Lua runs without trust prompt → exfiltration, fingerprinting, resource exhaustion. `isHost` is false so `HostAPI` is unavailable, but unbounded networking, custom-sounds, and CPU are sufficient for telemetry and harassment use cases.

### Chain γ: "Native code corruption via image"

**Composes:** FIG-004 + (FIG-001 or FIG-002 for delivery)
**Severity:** High (DoS) → Critical (conditional native RCE)
**Preconditions:** Any avatar-load path executes.
**Steps:** Avatar `textures.src` contains a crafted PNG/JPEG/GIF → bytes reach `stb_image` unfiltered → memory corruption primitives. As discussed in §FIG-004, weaponization to full native RCE is engineering-intensive but the surface is reachable with zero user interaction.

### Chain δ: "Social engineering via chat injection"

**Composes:** FIG-008 + (any chain that controls backend, or MitM)
**Severity:** High
**Steps:** Attacker-controlled backend pushes chat component with `run_command` click event → victim clicks → privileged command executed as victim.

---

<a name="low"></a>
## Lower-severity findings (summary)

| ID | Severity | File | Issue |
|---|---|---|---|
| FIG-013 | Medium | `KeyStoreHelper.java:30-39` | Bundled `figurakeystore.jks` loaded but never installed → no certificate pinning |
| FIG-014 | Medium | `FiguraModelPartReader.java:469-513` | Unbounded mesh vertex count |
| FIG-015 | Medium | `FiguraLuaRuntime.java:94-96` | `figuraMetatables` mutable from Lua (defense-in-depth) |
| FIG-016 | Low | `ResourcesAPI.java:39-40` | Resource-pack-internal gzip without cap |
| FIG-017 | Low | `BlockbenchV5Model.java:190-204` | Recursive bbmodel outliner → potential StackOverflow |
| FIG-018 | Low | `FiguraLuaRuntime.java:303` | Attacker-controlled chunk name in `loadstring` for error-trace spoofing |
| FIG-019 | Low | `BlockbenchCommonTypes.java:62-72` | PNG dimension parse AIOOBE on <24-byte input |
| FIG-020 | Info | `ClickEventActionMixin.java:46-50` | Custom `figura_function` ClickEvent runs Lua on click — currently gated to local-printed JSON, but a fragile defense in depth |

---

<a name="safe"></a>
## Notable defenses found *intact*

To clarify scope, the following classes of attack were investigated and found correctly defended:

- **LuaJ sandbox escape via bytecode** — `userGlobals.load(src, name, "t", env)` pins text mode; `LuajavaLib` is not loaded; `LoadState` is the default text loader. UTF-8 round-trip in `Avatar.java:1035-1062` further neutralizes the vector.
- **LuaJ `getClass()` reflection pivot** — `LuaTypeManager.java:25-26, 73` explicitly excludes `Object.class` from metatable generation and stops `__index` chain traversal at non-`@LuaWhitelist` superclasses. Confirmed by line-level review.
- **Java deserialization (BleedingPipe-class)** — no `ObjectInputStream.readObject` in the codebase.
- **Zip Slip in avatar archives** — there is no archive extraction; avatars are read from directory trees with canonical-path checks (`BlockbenchParser2.java:209-234`).
- **Polymorphic Gson** — `GsonTypeByField` uses an explicit name → class allow-list; no arbitrary type instantiation.
- **CVE-2017-1000209 (nv-websocket-client MitM)** — Figura uses 2.14; the bug is fixed in 2.1+.
- **Log4Shell** — Minecraft 1.20.1 ships patched Log4j ≥ 2.17.
- **CVE-2022-25647 (Gson DoS)** — Minecraft 1.20.1 ships Gson 2.10, post-fix.
- **CVE-2023-33245 (Minecraft world-data symlink)** — fixed in 1.20-pre7.

---

<a name="timeline"></a>
## Suggested disclosure timeline

This is a recommended schedule for responsible disclosure to FiguraMC. The actual schedule should be negotiated with the maintainers via the GitHub Security Advisory mechanism.

| Day | Action |
|---|---|
| D+0 | Submit advisory privately via `github.com/FiguraMC/figura/security/advisories/new`. Open one advisory per critical finding (FIG-001, FIG-002) and one per high cluster. |
| D+7 | Maintainers acknowledge receipt; assign severity and triage. |
| D+30 | Patches developed for FIG-001, FIG-002, FIG-012 (one-line fixes); patches developed for FIG-004 mitigation. |
| D+45 | Patches merged into a private branch; release candidate built. |
| D+60 | Patched release published; CVE IDs requested via GitHub. |
| D+90 | Public advisory published. PoC and exploitation details (this document) released publicly, with safe-to-share level of detail. Pre-90-day extensions granted on request from maintainers. |

---

## End of document.
