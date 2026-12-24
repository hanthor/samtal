@file:OptIn(org.jetbrains.kotlin.gradle.ExperimentalWasmDsl::class)

import javax.xml.parsers.DocumentBuilderFactory
import org.w3c.dom.Element

plugins {
    kotlin("multiplatform") version libs.versions.kotlin
    alias(libs.plugins.kotlin.compose)
    kotlin("plugin.serialization") version libs.versions.kotlin
    id("org.jetbrains.compose") version "1.13.0"
}

val phone = rootDir.resolve("../app/src/main")
val texts = tasks.register<Texts>("texts") {
    phoneTexts.from(fileTree(phone.resolve("res")) { include("values*/strings.xml") })
    code.set(layout.buildDirectory.dir("texts/code"))
    files.set(layout.buildDirectory.dir("texts/files"))
}
val core = rootDir.resolve("core/dist")

kotlin {
    wasmJs {
        outputModuleName = "samtal"
        browser { commonWebpackConfig { outputFileName = "samtal.js" } }
        binaries.executable()
    }
    sourceSets {
        wasmJsMain {
            // The phone app's screens (shared/README.md) and its texts in every language.
            kotlin.srcDir(rootDir.resolve("../shared/src"))
            kotlin.srcDir(texts.flatMap { it.code })
            resources.srcDir(texts.flatMap { it.files })
            resources.srcDir(core)
            dependencies {
                val compose = "1.13.0"
                implementation("org.jetbrains.compose.foundation:foundation:$compose")
                implementation("org.jetbrains.compose.material3:material3:$compose")
                implementation("org.jetbrains.compose.ui:ui:$compose")
                implementation("org.jetbrains.compose.animation:animation:$compose")
                implementation("org.jetbrains.compose.material:material-icons-extended:1.7.3")
                implementation("androidx.graphics:graphics-shapes:1.1.0")
                implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.11.0")
                implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.11.0")
            }
        }
    }
}

tasks.named<Copy>("wasmJsProcessResources") {
    from(phone.resolve("res/font")) { into("font") }
}

/**
 * The phone app's texts for the browser: `R.string` and `R.plurals` as Android makes them, and one JSON file per
 * language with the texts in that order. A text without a translation is English there, as on the phone.
 */
@CacheableTask
abstract class Texts : DefaultTask() {
    @get:InputFiles @get:PathSensitive(PathSensitivity.RELATIVE) abstract val phoneTexts: ConfigurableFileCollection
    @get:OutputDirectory abstract val code: DirectoryProperty
    @get:OutputDirectory abstract val files: DirectoryProperty

    private class Language(val strings: Map<String, String>, val plurals: Map<String, Map<String, String>>)

    @TaskAction
    fun make() {
        val languages = phoneTexts.files.associate { it.parentFile.name.removePrefix("values").removePrefix("-") to read(it) }
        val english = languages.getValue("")
        val strings = english.strings.keys.toList()
        val plurals = english.plurals.keys.toList()
        code.get().file("R.kt").asFile.writeText(buildString {
            append("package dev.send.matrix\n\n/** The phone app's texts, by their place in texts/<language>.json. */\ninternal object R {\n")
            for ((kind, names) in listOf("string" to strings, "plurals" to plurals)) {
                append("    object $kind {\n")
                names.forEachIndexed { at, name -> append("        const val $name = $at\n") }
                append("    }\n")
            }
            append("}\n")
        })
        val folder = files.get().dir("texts").asFile.apply { deleteRecursively(); mkdirs() }
        for ((name, texts) in languages) {
            val json = strings.joinToString(",", "{\"string\":[", "],\"plurals\":[") { quote(texts.strings[it] ?: english.strings.getValue(it)) } +
                plurals.joinToString(",", postfix = "]}") { key ->
                    (texts.plurals[key] ?: english.plurals.getValue(key)).entries.joinToString(",", "{", "}") { (form, text) -> "${quote(form)}:${quote(text)}" }
                }
            folder.resolve("${name.ifEmpty { "en" }.replace("-r", "-")}.json").writeText(json)
        }
    }

    private fun read(file: java.io.File): Language {
        val root = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(file).documentElement
        val children = (0 until root.childNodes.length).mapNotNull { root.childNodes.item(it) as? Element }
        fun Element.name() = getAttribute("name")
        return Language(
            strings = children.filter { it.tagName == "string" }.associate { it.name() to plain(it.textContent) },
            plurals = children.filter { it.tagName == "plurals" }.associate { set ->
                val items = set.getElementsByTagName("item")
                set.name() to (0 until items.length).map { items.item(it) as Element }.associate { it.getAttribute("quantity") to plain(it.textContent) }
            },
        )
    }

    /** A text as Android reads it from the file: white space folded, then the escapes. */
    private fun plain(raw: String): String {
        val folded = raw.trim().replace(Regex("\\s+"), " ")
        val out = StringBuilder()
        var at = 0
        while (at < folded.length) {
            val c = folded[at++]
            when {
                c == '"' -> Unit
                c != '\\' || at == folded.length -> out.append(c)
                else -> when (val escaped = folded[at++]) {
                    'n' -> out.append('\n')
                    't' -> out.append('\t')
                    'u' -> { out.append(folded.substring(at, at + 4).toInt(16).toChar()); at += 4 }
                    else -> out.append(escaped)
                }
            }
        }
        return out.toString()
    }

    private fun quote(text: String) = buildString {
        append('"')
        for (c in text) when {
            c == '"' || c == '\\' -> append('\\').append(c)
            c < ' ' -> append("\\u%04x".format(c.code))
            else -> append(c)
        }
        append('"')
    }
}
