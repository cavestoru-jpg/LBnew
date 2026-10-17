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

import dev.detekt.gradle.DetektCreateBaselineTask
import groovy.json.JsonOutput
import org.gradle.kotlin.dsl.support.listFilesOrdered
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

// This script is applied to every Stonecutter node (versions/<minecraft version>); the controller is
// stonecutter.gradle.kts. Version-specific values come from stonecutter.properties.toml via sc.properties.

plugins {
    // Applies the remapping Loom on obfuscated versions (1.21.11) and the plain one on 26.1+
    id("dev.kikugie.loom-back-compat")
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.gradleGitProperties)
    alias(libs.plugins.detekt)
    alias(libs.plugins.dokka)
}

/** The Java release of the node's Minecraft version: 21 for 1.21.11, 25 for 26.1+. */
val javaVersion = sc.properties.get<String>("java").toInt()

/** The 26.1.2 jar keeps its historical name (a renamed jar next to the old one = duplicate mod id). */
val isPrimaryNode = sc.current.version == "26.1.2"

base {
    archivesName = project.property("archives_base_name") as String
    val modVersion = project.property("mod_version") as String
    version = if (isPrimaryNode) modVersion else "$modVersion+${sc.current.version}"
    group = project.property("maven_group") as String
}

/** Includes dependency recursively in the JAR file */
val jij: Configuration by configurations.creating

jij.excludeProvidedLibs()

allprojects {
    repositories {
        mavenCentral()
        mavenLocal()
        maven {
            name = "CCBlueX Releases"
            url = uri("https://maven.ccbluex.net/releases")
        }
        maven {
            name = "CCBlueX Snapshots"
            url = uri("https://maven.ccbluex.net/snapshots")
        }
        maven {
            name = "Fabric"
            url = uri("https://maven.fabricmc.net/")
        }
        maven {
            name = "Jitpack"
            url = uri("https://jitpack.io")
        }
        maven {
            name = "TerraformersMC"
            url = uri("https://maven.terraformersmc.com/")
        }
        maven {
            name = "ViaVersion"
            url = uri("https://repo.viaversion.com/")
        }
        maven {
            name = "modrinth"
            url = uri("https://api.modrinth.com/maven")
        }
        maven {
            name = "OpenCollab Snapshots"
            url = uri("https://repo.opencollab.dev/maven-snapshots/")
        }
        maven {
            name = "Lenni0451"
            url = uri("https://maven.lenni0451.net/everything")
        }
        maven {
            url = uri("https://maven.shedaniel.me/")
        }
    }
}

// Version-only sources: the compat layer that gives each Minecraft version the API shape src/main is
// written against (26.1). Plain Kotlin/Java, never processed by Stonecutter; see AGENTS.md.
sourceSets.main {
    java.srcDir(rootProject.file("src/compat/${sc.current.version}/java"))
}
kotlin.sourceSets.main {
    kotlin.srcDir(rootProject.file("src/compat/${sc.current.version}/kotlin"))
}

// Vanilla types that implement a 26.1 interface src/main relies on (TypedInstance on 1.21.11) are declared to
// implement it for the compiler (Loom interface injection) and really implement it through compat mixins.
// Loom 1.16 reads injected interfaces only from the project's mod metadata (FabricModJsonHelpers
// .getModsInProject; interfaceInjectionSourceSets is deprecated and unused), which it uses for nothing but
// these Minecraft jar processors - so this node points it at a metadata file holding just the injection.
// It is never packaged; the jar keeps src/main/resources/fabric.mod.json.
val interfaceInjectionJson = rootProject.file("src/compat/${sc.current.version}/interface-injection/fabric.mod.json")
if (interfaceInjectionJson.isFile) {
    loom.fabricModJsonPath = interfaceInjectionJson
}

loom {
    // The header is rewritten per node by stonecutter.gradle.kts (official on 26.1, named on 1.21.11)
    accessWidenerPath = sc.process(
        rootProject.file("src/main/resources/liquidbounce.accesswidener"),
        "build/processed.accesswidener"
    )
}

dependencies {
    fun dep(key: String) = sc.properties.get<String>("deps.$key")

    // Minecraft (Mojang names on both nodes: 26.1 ships them, 1.21.11 gets the official mappings)
    minecraft("com.mojang:minecraft:${sc.current.version}")
    loomx.applyMojangMappings()

    // Fabric. `mod*` configurations remap on 1.21.11; loom-back-compat aliases them on 26.1.
    modApi(libs.fabric.loader)
    modApi("net.fabricmc.fabric-api:fabric-api:${dep("fabric_api")}")
    modApi(libs.fabric.kotlin)

    // Mod menu
    modApi("maven.modrinth:modmenu:${dep("modmenu")}")

    // Recommended mods (on IDE)
    modApi("maven.modrinth:sodium:${dep("sodium")}")
    modApi("maven.modrinth:lithium:${dep("lithium")}")
    dep("immediately_fast").takeIf { it.isNotEmpty() }?.let { modRuntimeOnly("maven.modrinth:ImmediatelyFast:$it") }
    modRuntimeOnly("maven.modrinth:iris:${dep("iris")}")

    // ViaFabricPlus
    modApi("com.viaversion:viafabricplus-api:${dep("viafabricplus")}")
    modRuntimeOnly("com.viaversion:viafabricplus:${dep("viafabricplus")}")

    // Exploit Preventer
    modApi(libs.exploitPreventer.api)
    modRuntimeOnly("maven.modrinth:exploitpreventer:${dep("exploit_preventer_mod")}")

    // CometRenderer (HUD render) — temporarily disabled (artifact not available)
    // api("com.ferra13671:crm:26.1-fabric-2.8")
    // include("com.ferra13671:crm:26.1-fabric-2.8")

    // Minecraft Authlib
    jij(libs.mcAuthlib)

    // LWJGL EGL (must match the LWJGL the game ships)
    jij("org.lwjgl:lwjgl-egl:${dep("lwjgl")}")

    // HTTP server: the OAuth login callback and the Axochat client
    jij(libs.httpServer)

    // Discord RPC Support
    jij(libs.discordIpc)

    // ScriptAPI
    jij(libs.polyglot)
    jij(libs.polyglot.js)
    jij(libs.polyglot.tools)

    // Machine Learning
    jij(libs.djl.api)
    jij(libs.djl.pytorch)

    // HTTP library
    jij(libs.bundles.okhttp)

    // SOCKS5 & HTTP Proxy Support
    jij(libs.netty.handler.proxy)

    // Update Checker
    jij(libs.semver4j)

    // Name Protect
    jij(libs.ahocorasick)

    // External utils
    compileOnlyApi(libs.fastutil4k.extensionsOnly)
    jij(libs.fastutil4k.moreCollections)

    // Test libraries
//    testImplementation(kotlin("test"))
//    testImplementation(libs.fabric.loader.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(platform(libs.junit.bom))
    testImplementation(libs.junit.jupiter)
    testRuntimeOnly(libs.junit.platform.launcher)
}

addResolvedDependencies(jij, "compileOnly", "include", "api")

tasks.processResources {
    val modVersion = providers.gradleProperty("mod_version")
    // Per node: providers.gradleProperty only sees the root gradle.properties
    val minecraftVersion = provider { sc.properties.get<String>("mod.mc_compat") }
    val fabricVersion = provider { sc.properties.get<String>("deps.fabric_api") }
    val loaderVersion = libs.versions.fabric.loader
    val minLoaderVersion = libs.versions.fabric.loaderMin
    val fabricKotlinVersion = libs.versions.fabric.kotlin
    val viafabricplusVersion = provider { sc.properties.get<String>("deps.viafabricplus") }
    val mixinJavaLevel = "JAVA_$javaVersion"
    val isGitHubCi = providers.environmentVariable("GITHUB_ACTIONS")
        .map { it.toBoolean() }
        .orElse(false)

    val contributorsJson by lazy {
        if (!isGitHubCi.get()) {
            logger.lifecycle("Skipping contributor fetch outside GitHub CI")
            "[]"
        } else {
            val contributors = getContributors("CCBlueX", "LiquidBounce")
            logger.lifecycle("Fetched ${contributors.size} contributors on GitHub CI")
            JsonOutput.prettyPrint(JsonOutput.toJson(contributors))
        }
    }
    val contributors = provider { contributorsJson }

    inputs.property("version", modVersion)
    inputs.property("minecraft_version", minecraftVersion)
    inputs.property("fabric_version", fabricVersion)
    inputs.property("loader_version", loaderVersion)
    inputs.property("min_loader_version", minLoaderVersion)
    inputs.property("fabric_kotlin_version", fabricKotlinVersion)
    inputs.property("viafabricplus_version", viafabricplusVersion)
    inputs.property("contributors", contributors)
    inputs.property("mixin_java_level", mixinJavaLevel)

    filesMatching("liquidbounce.mixins.json") {
        expand(mapOf("java" to mixinJavaLevel))
    }

    // A mixin whose whole class sits in a Stonecutter version block compiles to nothing on the other
    // node, so its entry is dropped there instead of keeping one list per version. An entry with no
    // source file at all is a typo and fails the build on every node.
    val mixinClassesDir = tasks.compileJava.flatMap { it.destinationDirectory }
    val mixinSourceDirs = listOf(rootProject.file("src/main/java")) +
        rootProject.file("src/compat").listFiles().orEmpty().map { it.resolve("java") }
    dependsOn(tasks.compileJava)
    inputs.dir(mixinClassesDir)
    doLast {
        val configFile = destinationDir.resolve("liquidbounce.mixins.json")
        @Suppress("UNCHECKED_CAST")
        val config = groovy.json.JsonSlurper().parse(configFile) as MutableMap<String, Any?>
        val packagePath = (config["package"] as String).replace('.', '/')
        val dropped = mutableListOf<String>()
        for (side in listOf("mixins", "client", "server")) {
            @Suppress("UNCHECKED_CAST")
            val entries = config[side] as? List<String> ?: continue
            val kept = entries.filter { entry ->
                val path = "$packagePath/${entry.replace('.', '/')}"
                check(mixinSourceDirs.any { it.resolve("$path.java").isFile }) {
                    "liquidbounce.mixins.json lists $entry, but no $path.java exists in src/main or src/compat"
                }
                mixinClassesDir.get().file("$path.class").asFile.isFile.also { if (!it) dropped += entry }
            }
            config[side] = kept
        }
        // The other direction: a compiled mixin the config does not list is silently never applied.
        val listed = listOf("mixins", "client", "server").flatMap {
            @Suppress("UNCHECKED_CAST")
            config[it] as? List<String> ?: emptyList()
        }.toSet()
        val mixinRoot = mixinClassesDir.get().dir(packagePath).asFile
        val unlisted = mixinRoot.walkTopDown()
            .filter { it.isFile && it.extension == "class" && '$' !in it.name }
            .filter { "Lorg/spongepowered/asm/mixin/Mixin;" in it.readBytes().toString(Charsets.ISO_8859_1) }
            .map { it.relativeTo(mixinRoot).invariantSeparatorsPath.removeSuffix(".class").replace('/', '.') }
            .filter { it !in listed }
            .toList()
        check(unlisted.isEmpty()) {
            "Mixins compiled for Minecraft ${sc.current.version} but missing from liquidbounce.mixins.json: " +
                unlisted.joinToString()
        }
        if (dropped.isNotEmpty()) {
            logger.lifecycle("Mixins not compiled for Minecraft ${sc.current.version}, left out: ${dropped.joinToString()}")
            configFile.writeText(JsonOutput.prettyPrint(JsonOutput.toJson(config)))
        }
    }

    filesMatching("fabric.mod.json") {
        expand(
            mapOf(
                "version" to modVersion.get(),
                "minecraft_version" to minecraftVersion.get(),
                "fabric_version" to fabricVersion.get(),
                "loader_version" to loaderVersion.get(),
                "min_loader_version" to minLoaderVersion.get(),
                "contributors" to contributors.get(),
                "fabric_kotlin_version" to fabricKotlinVersion.get(),
                "viafabricplus_version" to viafabricplusVersion.get()
            )
        )
    }
}

// ensure that the encoding is set to UTF-8, no matter what the system default is
// this fixes some edge cases with special characters not displaying correctly
// see http://yodaconditions.net/blog/fix-for-java-file-encoding-problems-with-gradle.html
tasks.withType<JavaCompile>().configureEach {
    // ensure that the encoding is set to UTF-8, no matter what the system default is
    // this fixes some edge cases with special characters not displaying correctly
    // see http://yodaconditions.net/blog/fix-for-java-file-encoding-problems-with-gradle.html
    // If Javadoc is generated, this must be specified in that task too.
    options.encoding = "UTF-8"

    options.release = javaVersion
}

tasks.test {
    useJUnitPlatform()
}

// Detekt check

detekt {
    config.setFrom(file("${rootProject.projectDir}/config/detekt/detekt.yml"))
    buildUponDefaultConfig = true
    baseline = file("${rootProject.projectDir}/config/detekt/baseline.xml")
}

tasks.register<DetektCreateBaselineTask>("detektProjectBaseline") {
    description = "Overrides current baseline."
    ignoreFailures.set(true)
    parallel.set(true)
    buildUponDefaultConfig.set(true)
    setSource(files(rootDir))
    config.setFrom(files("$rootDir/config/detekt/detekt.yml"))
    baseline.set(file("$rootDir/config/detekt/baseline.xml"))
    include("**/*.kt")
    include("**/*.kts")
    exclude("**/resources/**")
    exclude("**/build/**")
}

// i18n check

tasks.register<CompareJsonKeysTask>("verifyI18nJsonKeys") {
    val baselineFileName = "en_us.json"

    group = "verification"
    description = "Compare i18n JSON files with $baselineFileName as the baseline and report missing keys."

    val languageFolder = rootProject.file("src/main/resources/resources/liquidbounce/lang")
    baselineFile.set(languageFolder.resolve(baselineFileName))
    files.from(languageFolder.listFilesOrdered { it.extension.equals("json", ignoreCase = true) })
    consoleOutputCount.set(5)
}

tasks.register<JavaExec>("liquidInstruction") {
    group = "other"
    description = "Run LiquidInstruction class."

    classpath = sourceSets.main.get().runtimeClasspath
    mainClass.set("net.ccbluex.liquidbounce.LiquidInstruction")
}

java {
    // Loom will automatically attach sourcesJar to a RemapSourcesJar task and to the "build" task
    // if it is present.
    // If you remove this line, sources will not be generated.
    withSourcesJar()

    toolchain {
        languageVersion.set(JavaLanguageVersion.of(javaVersion))
    }
}

kotlin {
    compilerOptions {
        suppressWarnings = true
        jvmToolchain(javaVersion)
        jvmTarget = JvmTarget.fromTarget(javaVersion.toString())
        freeCompilerArgs.add("-Xexplicit-backing-fields")
        freeCompilerArgs.add("-Xcontext-parameters")
        // Kotlin mangles internal members with the module name (Java mixins call
        // ...$liquidbounce accessors). Keep it stable regardless of archives_base_name.
        moduleName = "liquidbounce"
    }
}

tasks.jar {
    val archivesBaseName = providers.gradleProperty("archives_base_name")
    val modVersion = providers.gradleProperty("mod_version")
    val mavenGroup = providers.gradleProperty("maven_group")

    inputs.property("archives_base_name", archivesBaseName)
    inputs.property("mod_version", modVersion)
    inputs.property("maven_group", mavenGroup)

    manifest {
        attributes["Main-Class"] = "net.ccbluex.liquidbounce.LiquidInstruction"
        attributes["Implementation-Title"] = archivesBaseName.get()
        attributes["Implementation-Version"] = modVersion.get()
        attributes["Implementation-Vendor"] = mavenGroup.get()
    }

    // Rename the project's license file to LICENSE_<project_name> to avoid conflicts
    from(rootProject.file("LICENSE")) {
        rename {
            "${it}_${archivesBaseName.get()}"
        }
    }
}

tasks.register<Copy>("copyZipInclude") {
    from(rootProject.file("zip_include/"))
    into(layout.buildDirectory.dir("libs/zip"))
}

// Collects the deployable jar of every node into the root build/libs, so the deploy path stays
// build/libs/LBnew-<version>[+<mc>].jar (AGENTS.md, Deploy).
val collectJar = tasks.register<Copy>("collectJar") {
    group = "build"
    description = "Copies this node's deployable jar into the root build/libs"
    from(loomx.modJar.flatMap { it.archiveFile })
    into(rootProject.layout.buildDirectory.dir("libs"))
}

tasks.named("build") {
    dependsOn("copyZipInclude")
    finalizedBy(collectJar)
}
