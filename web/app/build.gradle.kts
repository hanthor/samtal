@file:OptIn(org.jetbrains.kotlin.gradle.ExperimentalWasmDsl::class)

import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.security.MessageDigest
import java.time.Duration
import java.util.concurrent.Executors
import java.util.zip.ZipFile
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
/** The emoji lists of the phone app's picker. */
val emojiLists = configurations.create("emojiLists")
dependencies { emojiLists(variantOf(libs.androidx.emoji2.emojipicker) { artifactType("aar") }) { isTransitive = false } }
val emoji = tasks.register<Emoji>("emoji") {
    picker.from(emojiLists)
    files.set(layout.buildDirectory.dir("emoji"))
}
/** Compose's own sources name the fonts it fetches for emoji and for scripts that the app's font lacks. */
val composeSources = configurations.create("composeSources")
dependencies { composeSources("org.jetbrains.compose.ui:ui-wasm-js:1.13.0:sources@jar") { isTransitive = false } }
val noto = tasks.register<Noto>("noto") {
    compose.from(composeSources)
    checksum.set("98ce81983a2a8df15596c4af2efb9f0a47651deaf040e245d00b8caa2355eefc")
    files.set(layout.buildDirectory.dir("noto"))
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
            resources.srcDir(emoji.flatMap { it.files })
            resources.srcDir(noto.flatMap { it.files })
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
    // Beside notices.txt, which web/core/build.sh makes.
    from(rootDir.resolve("../LICENSE")) { rename { "LICENSE.txt" } }
    from(rootDir.resolve("../docs/brand/send-icon-rounded.svg")) { rename { "icon.svg" } }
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

/** emoji.json: the picker's lists in its order of tabs, and words to find each emoji by from Unicode's names. */
@CacheableTask
abstract class Emoji : DefaultTask() {
    @get:InputFiles @get:PathSensitive(PathSensitivity.NONE) abstract val picker: ConfigurableFileCollection
    @get:OutputDirectory abstract val files: DirectoryProperty

    @TaskAction
    fun make() {
        val lists = ZipFile(picker.singleFile).use { zip ->
            listOf("emotions", "people_gender_inclusive", "animals_nature", "food_drink", "travel_places", "activity", "objects", "symbols", "flags").map { name ->
                zip.getInputStream(zip.getEntry("res/raw/emoji_category_$name.csv")).bufferedReader().readLines().filter { it.isNotBlank() }
            }
        }
        val names = lists.flatten().flatMap { it.split(',') }.map { it.trim() }.filter { it.isNotEmpty() && it.codePoints().noneMatch { code -> code in 0x1F3FB..0x1F3FF } }.distinct()
        files.get().file("emoji.json").asFile.writeText(
            lists.joinToString(",", "{\"categories\":[", "],") { list -> list.joinToString(",", "[", "]") { "\"$it\"" } } +
                names.joinToString(",", "\"names\":{", "}}") { "\"$it\":\"${words(it)}\"" },
        )
    }

    /** As the phone app has them; a flag's country goes by its two letters, which the browser knows the names of. */
    private fun words(emoji: String): String {
        val name = StringBuilder()
        val region = StringBuilder()
        for (code in emoji.codePoints()) when (code) {
            in 0x1F1E6..0x1F1FF -> region.append('a' + (code - 0x1F1E6))
            in 0xE0061..0xE007A -> region.append('a' + (code - 0xE0061))
            in 0xE0020..0xE007F, 0x200D, 0xFE0E, 0xFE0F -> Unit
            0x20E3 -> name.append(" keycap")
            else -> Character.getName(code)?.let { name.append(' ').append(it) }
        }
        if (region.length >= 2) name.append(" flag ").append(region, 0, 2)
        return name.toString().lowercase().split(' ', '-', ',', '(', ')', '.').filter { it.isNotEmpty() }.distinct().joinToString(" ")
    }
}

/**
 * The fonts Compose would fetch from Google's server when a text needs one, for the site to serve itself (Main.kt). About
 * a thousand small files, 24 MB in all, of which a browser only takes what it has to draw.
 */
@CacheableTask
abstract class Noto : DefaultTask() {
    @get:InputFiles @get:PathSensitive(PathSensitivity.NONE) abstract val compose: ConfigurableFileCollection
    /** Of all of them together; another version of Compose may want others, and then the task says what it found. */
    @get:Input abstract val checksum: Property<String>
    @get:OutputDirectory abstract val files: DirectoryProperty

    @TaskAction
    fun make() {
        val list = ZipFile(compose.singleFile).use { zip ->
            val entry = zip.entries().asSequence().single { it.name.endsWith("/NotoFontFallbackData.web.kt") }
            Regex("url = \"([a-z0-9]+/v[0-9]+/[A-Za-z0-9._-]+)\"").findAll(zip.getInputStream(entry).bufferedReader().readText()).map { it.groupValues[1] }.toList()
        }
        val folder = files.get().dir("noto").asFile.apply { deleteRecursively() }
        val client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(20)).build()
        val pool = Executors.newFixedThreadPool(16)
        val sums = try {
            list.map { path -> pool.submit<String> { "$path ${sha256(fetch(client, path).also { folder.resolve(path).apply { parentFile.mkdirs() }.writeBytes(it) })}\n" } }.map { it.get() }
        } finally {
            pool.shutdownNow()
        }
        val found = sha256(sums.joinToString("").toByteArray())
        check(found == checksum.get()) { "The ${list.size} fonts aren't the ones expected: their checksum is $found." }
    }

    private fun fetch(client: HttpClient, path: String): ByteArray {
        val request = HttpRequest.newBuilder(URI("https://fonts.gstatic.com/s/$path")).timeout(Duration.ofSeconds(60)).build()
        repeat(3) { attempt ->
            try {
                val answer = client.send(request, HttpResponse.BodyHandlers.ofByteArray())
                if (answer.statusCode() == 200) return answer.body()
            } catch (failure: java.io.IOException) {
                logger.info("$path: ${failure.message}")
            }
            Thread.sleep(1000L * (attempt + 1))
        }
        error("https://fonts.gstatic.com/s/$path couldn't be fetched")
    }

    private fun sha256(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
}
