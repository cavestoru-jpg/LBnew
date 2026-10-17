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
package net.ccbluex.liquidbounce.compat.script

import net.ccbluex.liquidbounce.config.ConfigSystem
import net.ccbluex.liquidbounce.utils.client.logger
import net.fabricmc.loader.api.FabricLoader
import net.fabricmc.loader.api.MappingResolver
import java.io.File
import java.net.URI
import java.security.MessageDigest
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

/**
 * Maps between the names scripts and logs use (Mojang's) and the names the obfuscated 1.21.11 game has at runtime
 * (intermediary in production, Mojang's again in a development run). Same API and directions as upstream
 * LiquidBounce's 1.21.11 EnvironmentRemapper: class name Mojang -> runtime; class/field/method runtime -> Mojang.
 *
 * Upstream shipped the mappings inside the jar. This build does not redistribute Mojang's mappings: it downloads
 * Mojang's official 1.21.11 client mappings once (the URL and SHA-1 of the 1.21.11 version manifest), keeps them in
 * `<LiquidBounce>/mappings/`, and composes them with Fabric Loader's own official -> runtime mapping. Loading runs in
 * the background from [prefetch]. Script lookups wait for it (they would otherwise silently resolve nothing) - but
 * only ONCE: a wait that runs out gives up for the session, so a stalled download cannot cost a minute per member of
 * every host class Truffle inspects. The cosmetic users (logs, the packet logger) get the runtime name until it is
 * ready. The download has connect and read timeouts, so a dead connection ends in a logged failure, not a hang.
 */
object EnvironmentRemapper {

    private const val MAPPINGS_URL =
        "https://piston-data.mojang.com/v1/objects/031a68bebf55d824f66d6573d8c752f0e1bf232a/client.txt"
    private const val MAPPINGS_SHA1 = "031a68bebf55d824f66d6573d8c752f0e1bf232a"
    private const val SCRIPT_WAIT_SECONDS = 60L
    private const val CONNECT_TIMEOUT_MS = 15_000
    private const val READ_TIMEOUT_MS = 30_000

    @Volatile
    private var gaveUpWaiting = false

    private class Table(
        val classToRuntime: Map<String, String>,
        val classToMojang: Map<String, String>,
        /** runtime owner (dotted) -> runtime field name -> Mojang name */
        val fieldToMojang: Map<String, Map<String, String>>,
        /** runtime owner (dotted) -> runtime method name -> Mojang name */
        val methodToMojang: Map<String, Map<String, String>>,
    )

    private val loading: CompletableFuture<Table?> by lazy {
        CompletableFuture.supplyAsync {
            runCatching { load() }
                .onFailure { logger.error("Unable to load the Minecraft 1.21.11 mappings for scripts", it) }
                .getOrNull()
        }
    }

    /** Starts loading the mappings in the background. */
    fun prefetch() {
        loading
    }

    private fun table(wait: Boolean): Table? {
        if (!wait || gaveUpWaiting || loading.isDone) {
            return loading.getNow(null)
        }
        return try {
            loading.get(SCRIPT_WAIT_SECONDS, TimeUnit.SECONDS)
        } catch (timeout: TimeoutException) {
            gaveUpWaiting = true
            logger.error("The Minecraft 1.21.11 mappings for scripts are still not loaded; Mojang names stay unresolved")
            null
        } catch (failure: Exception) {
            null
        }
    }

    /**
     * A Mojang class name (dotted or slashed) to the runtime name, in the same form. A descriptor-form array name
     * (`[Lnet.minecraft.world.item.ItemStack;`, what `Class.forName` takes for arrays) has its element remapped.
     */
    fun remapClassName(name: String): String {
        val dims = name.takeWhile { it == '[' }.length
        if (dims > 0 && name.length > dims + 2 && name[dims] == 'L' && name.endsWith(";")) {
            val element = name.substring(dims + 1, name.length - 1)
            return name.substring(0, dims + 1) + remapClassName(element) + ";"
        }
        val runtime = table(wait = true)?.classToRuntime?.get(name.replace('/', '.')) ?: return name
        return if ('/' in name) runtime.replace('.', '/') else runtime
    }

    fun remapClass(clazz: Class<*>): String = table(wait = false)?.classToMojang?.get(clazz.name) ?: clazz.name

    /**
     * [Class.getSimpleName] under the Mojang name, for logs and debug lines. Not exact for anonymous or local classes
     * (their binary name is returned), which no caller passes.
     */
    fun simpleName(clazz: Class<*>): String = remapClass(clazz).substringAfterLast('.').substringAfterLast('$')

    fun remapField(clazz: Class<*>, name: String): String {
        val table = table(wait = true) ?: return name
        return hierarchy(clazz).firstNotNullOfOrNull { table.fieldToMojang[it]?.get(name) } ?: name
    }

    fun remapField(className: String, name: String): String {
        val table = table(wait = false) ?: return name
        return table.fieldToMojang[className.replace('/', '.')]?.get(name) ?: name
    }

    fun remapMethod(clazz: Class<*>, name: String): String {
        val table = table(wait = true) ?: return name
        return hierarchy(clazz).firstNotNullOfOrNull { table.methodToMojang[it]?.get(name) } ?: name
    }

    /** The class, its superclasses and all interfaces, as runtime names (upstream's getClassHierarchyNames). */
    private fun hierarchy(clazz: Class<*>): Sequence<String> = sequence {
        val seen = HashSet<Class<*>>()
        val queue = ArrayDeque<Class<*>>().apply { add(clazz) }
        while (queue.isNotEmpty()) {
            val current = queue.removeFirst()
            if (!seen.add(current)) continue
            yield(current.name)
            current.superclass?.let(queue::add)
            queue.addAll(current.interfaces)
        }
    }

    private fun load(): Table {
        val file = File(ConfigSystem.rootFolder, "mappings/1.21.11-client.txt")
        if (!file.isFile || sha1(file) != MAPPINGS_SHA1) {
            logger.info("Downloading the Minecraft 1.21.11 mappings for scripts")
            file.parentFile.mkdirs()
            val tmp = File(file.parentFile, file.name + ".tmp")
            val connection = URI(MAPPINGS_URL).toURL().openConnection().apply {
                connectTimeout = CONNECT_TIMEOUT_MS
                readTimeout = READ_TIMEOUT_MS
            }
            connection.getInputStream().use { input -> tmp.outputStream().use { input.copyTo(it) } }
            check(sha1(tmp) == MAPPINGS_SHA1) { "Downloaded mappings do not match the expected SHA-1" }
            tmp.copyTo(file, overwrite = true)
            tmp.delete()
        }
        return parse(file, FabricLoader.getInstance().mappingResolver)
    }

    private fun sha1(file: File): String {
        val digest = MessageDigest.getInstance("SHA-1")
        file.inputStream().use { input ->
            val buffer = ByteArray(1 shl 16)
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                digest.update(buffer, 0, read)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    private class Member(val mojang: String, val obf: String, val type: String, val args: List<String>?)

    /**
     * Mojang's ProGuard format: `mojang.Class -> obf:` then indented members, `type name -> obf` (field) or
     * `[from:to:]returnType name(argTypes) -> obf` (method), types in Java source form.
     */
    private fun parse(file: File, resolver: MappingResolver): Table {
        val mojangToObf = HashMap<String, String>()
        val members = LinkedHashMap<String, MutableList<Member>>()
        var current: String? = null
        file.bufferedReader().useLines { lines ->
            for (line in lines) {
                if (line.isEmpty() || line.startsWith("#")) continue
                if (!line.startsWith(" ")) {
                    val (mojang, obf) = line.removeSuffix(":").split(" -> ")
                    mojangToObf[mojang] = obf
                    current = mojang
                    continue
                }
                val owner = current ?: continue
                val trimmed = line.trim()
                if (trimmed.startsWith("#")) continue
                val (left, obf) = trimmed.split(" -> ")
                val paren = left.indexOf('(')
                val member = if (paren < 0) {
                    val (type, name) = left.split(' ')
                    Member(name, obf, type, null)
                } else {
                    val head = left.substring(0, paren).substringAfterLast(':')
                    val (type, name) = head.split(' ')
                    val args = left.substring(paren + 1, left.lastIndexOf(')'))
                        .split(',').filter { it.isNotEmpty() }
                    Member(name, obf, type, args)
                }
                members.getOrPut(owner) { ArrayList() }.add(member)
            }
        }

        fun descriptor(type: String): String {
            var base = type
            var dims = 0
            while (base.endsWith("[]")) {
                base = base.dropLast(2)
                dims++
            }
            val element = when (base) {
                "boolean" -> "Z"; "byte" -> "B"; "char" -> "C"; "short" -> "S"; "int" -> "I"
                "long" -> "J"; "float" -> "F"; "double" -> "D"; "void" -> "V"
                else -> "L" + (mojangToObf[base] ?: base).replace('.', '/') + ";"
            }
            return "[".repeat(dims) + element
        }

        val classToRuntime = HashMap<String, String>(mojangToObf.size * 2)
        val classToMojang = HashMap<String, String>(mojangToObf.size * 2)
        val fieldToMojang = HashMap<String, MutableMap<String, String>>()
        val methodToMojang = HashMap<String, MutableMap<String, String>>()
        for ((mojang, obf) in mojangToObf) {
            val runtime = resolver.mapClassName("official", obf)
            classToRuntime[mojang] = runtime
            classToMojang[runtime] = mojang
            for (member in members[mojang].orEmpty()) {
                if (member.args == null) {
                    val runtimeName = resolver.mapFieldName("official", obf, member.obf, descriptor(member.type))
                    fieldToMojang.getOrPut(runtime) { HashMap() }[runtimeName] = member.mojang
                } else {
                    val desc = member.args.joinToString("", "(", ")") { descriptor(it) } + descriptor(member.type)
                    val runtimeName = resolver.mapMethodName("official", obf, member.obf, desc)
                    methodToMojang.getOrPut(runtime) { HashMap() }[runtimeName] = member.mojang
                }
            }
        }
        logger.info("Loaded the Minecraft 1.21.11 mappings for scripts (${classToRuntime.size} classes)")
        return Table(classToRuntime, classToMojang, fieldToMojang, methodToMojang)
    }
}
