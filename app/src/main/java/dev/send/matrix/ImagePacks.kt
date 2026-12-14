package dev.send.matrix

/*
 * MSC2545 image-pack parsing and sticker event content. Pure JSON in, values out: nothing here needs a live
 * Client, so it is unit-tested on the JVM. MatrixRepository keeps the network and account-data calls.
 */

/**
 * Parses one pack's account-data / state JSON. [sourceJson] turns an `mxc://` URL into the SDK media-source JSON
 * (null drops the image), so the SDK's native MediaSource stays out of this file.
 */
internal fun parseImagePack(id: String, fallbackName: String, json: org.json.JSONObject, sourceJson: (String) -> String?): ImagePack? {
    val images = json.optJSONObject("images") ?: return null
    val packUsage = json.optJSONObject("pack")?.optJSONArray("usage")?.let { usage -> List(usage.length()) { usage.optString(it) } }
    val name = json.optJSONObject("pack")?.optString("display_name").orEmpty().ifBlank { fallbackName }
    val parsed = images.keys().asSequence().mapNotNull { shortcode ->
        val image = images.optJSONObject(shortcode) ?: return@mapNotNull null
        val url = image.optString("url").takeIf { it.startsWith("mxc://") } ?: return@mapNotNull null
        val info = image.optJSONObject("info")
        val usage = image.optJSONArray("usage")?.let { list -> List(list.length()) { list.optString(it) } } ?: packUsage
        val mimetype = info?.optString("mimetype")?.takeIf { it.isNotBlank() }
        val source = sourceJson(url) ?: return@mapNotNull null
        PackImage(
            shortcode = shortcode,
            body = image.optString("body").ifBlank { shortcode },
            url = url,
            sourceJson = source,
            mimetype = mimetype,
            width = info?.optInt("w")?.takeIf { it > 0 },
            height = info?.optInt("h")?.takeIf { it > 0 },
            sizeBytes = info?.optLong("size")?.takeIf { it > 0 },
            animated = mimetype == "image/gif" || mimetype == "image/apng" || (mimetype == "image/webp" && image.optBoolean("animated", false)),
            sticker = usage == null || usage.isEmpty() || "sticker" in usage,
        )
    }.toList()
    return ImagePack(id, name, parsed)
}

/** Content of an `m.sticker` event, or of the `m.image` a GIF is sent as. */
internal fun stickerContent(body: String, url: String, mimetype: String?, width: Int?, height: Int?, size: Long?): org.json.JSONObject {
    val info = org.json.JSONObject()
    mimetype?.let { info.put("mimetype", it) }
    width?.let { info.put("w", it) }
    height?.let { info.put("h", it) }
    size?.let { info.put("size", it) }
    return org.json.JSONObject().put("body", body).put("url", url).put("info", info)
}
