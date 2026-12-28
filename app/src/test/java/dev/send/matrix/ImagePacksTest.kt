package dev.send.matrix

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** JVM unit coverage for the pure image-pack parsing and sticker content builders. */
class ImagePacksTest {
    private val source: (String) -> String? = { url -> "{\"url\":\"$url\"}" }

    private fun parse(json: String, resolve: (String) -> String? = source) =
        parseImagePack("p", "Fallback", JSONObject(json), resolve)

    @Test
    fun packWithoutImagesIsNull() {
        assertNull(parse("""{"pack":{"display_name":"x"}}"""))
    }

    @Test
    fun usesDisplayNameThenFallback() {
        assertEquals("Named", parse("""{"pack":{"display_name":"Named"},"images":{}}""")!!.name)
        assertEquals("Fallback", parse("""{"images":{}}""")!!.name)
    }

    @Test
    fun skipsImagesWithoutMxcUrlOrSource() {
        val json = """{"images":{"a":{"url":"https://x/a.png"},"b":{"url":"mxc://s/b"},"c":{"url":"mxc://s/c"}}}"""
        val pack = parse(json) { url -> if (url.endsWith("/c")) null else "{}" }!!
        assertEquals(listOf("b"), pack.images.map { it.shortcode })
    }

    @Test
    fun readsInfoAndDefaultsBodyToShortcode() {
        val image = parse("""{"images":{"cat":{"url":"mxc://s/cat","info":{"mimetype":"image/png","w":10,"h":20,"size":30}}}}""")!!.images.single()
        assertEquals("cat", image.body)
        assertEquals("image/png", image.mimetype)
        assertEquals(10, image.width)
        assertEquals(20, image.height)
        assertEquals(30L, image.sizeBytes)
        assertFalse(image.animated)
        assertEquals("""{"url":"mxc://s/cat"}""", image.sourceJson)
    }

    @Test
    fun animatedFollowsMimetype() {
        val json = """{"images":{"g":{"url":"mxc://s/g","info":{"mimetype":"image/gif"}},
            "w":{"url":"mxc://s/w","info":{"mimetype":"image/webp"}},
            "aw":{"url":"mxc://s/aw","info":{"mimetype":"image/webp"},"animated":true}}}"""
        val byName = parse(json)!!.images.associateBy { it.shortcode }
        assertTrue(byName.getValue("g").animated)
        assertFalse(byName.getValue("w").animated)
        assertTrue(byName.getValue("aw").animated)
    }

    @Test
    fun stickerUsageDefaultsToPackThenImage() {
        val json = """{"pack":{"usage":["emoticon"]},"images":{
            "e":{"url":"mxc://s/e"},
            "s":{"url":"mxc://s/s","usage":["sticker"]},
            "n":{"url":"mxc://s/n","usage":[]}}}"""
        val byName = parse(json)!!.images.associateBy { it.shortcode }
        assertFalse(byName.getValue("e").sticker)
        assertTrue(byName.getValue("s").sticker)
        assertTrue("empty usage means usable as anything", byName.getValue("n").sticker)
    }

    @Test
    fun cacheAnswersWhileFreshAndExpires() {
        var now = 1_000L
        val cache = ImagePackCache(ttlMillis = 300_000) { now }
        val packs = listOf(ImagePack("user", "Your stickers", emptyList()))
        assertNull(cache.get("!room:s"))
        cache.put("!room:s", packs, cache.currentGeneration())
        assertEquals(packs, cache.get("!room:s"))
        assertNull("another room has its own entry", cache.get("!other:s"))
        assertNull(cache.get(null))
        now += 299_999
        assertEquals(packs, cache.get("!room:s"))
        now += 1
        assertNull("expired at the TTL", cache.get("!room:s"))
    }

    @Test
    fun cacheClearDropsEntriesAndStaleFetches() {
        val cache = ImagePackCache { 0L }
        val packs = listOf(ImagePack("user", "Your stickers", emptyList()))
        val startedBeforeClear = cache.currentGeneration()
        cache.put("!room:s", packs, startedBeforeClear)
        cache.clear()
        assertNull(cache.get("!room:s"))
        // A fetch that started before the clear (an add/remove landed meanwhile) must not put its answer back.
        cache.put("!room:s", packs, startedBeforeClear)
        assertNull(cache.get("!room:s"))
        cache.put("!room:s", packs, cache.currentGeneration())
        assertEquals(packs, cache.get("!room:s"))
    }

    @Test
    fun stickerContentOmitsMissingInfo() {
        val content = stickerContent("hi", "mxc://s/a", null, null, null, null)
        assertEquals("hi", content.getString("body"))
        assertEquals("mxc://s/a", content.getString("url"))
        assertEquals(0, content.getJSONObject("info").length())
    }

    @Test
    fun stickerContentCarriesInfo() {
        val info = stickerContent("hi", "mxc://s/a", "image/png", 1, 2, 3L).getJSONObject("info")
        assertEquals("image/png", info.getString("mimetype"))
        assertEquals(1, info.getInt("w"))
        assertEquals(2, info.getInt("h"))
        assertEquals(3L, info.getLong("size"))
    }
}
