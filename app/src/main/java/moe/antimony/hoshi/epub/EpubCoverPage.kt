package moe.antimony.hoshi.epub

import java.io.File
import java.net.URI
import org.jsoup.Jsoup
import org.jsoup.parser.Parser

/**
 * Resolve the raster shown by an undeclared cover page: a spine document whose body is one image and no text.
 * Pages with text, several images, drawn SVG content or embedded media are not treated as covers.
 */
internal fun findEpubCoverPageImage(root: File, chapter: EpubChapter, rasterDimensions: (File) -> Pair<Int, Int>?): String? {
    val canonicalRoot = root.canonicalFile
    val source = canonicalRoot.coverPageChild(chapter.href)?.takeIf { it.isFile } ?: return null
    val parser = if (chapter.mediaType == "application/xhtml+xml") Parser.xmlParser() else Parser.htmlParser()
    val document = runCatching { Jsoup.parse(source.readText(), "", parser) }.getOrNull() ?: return null
    if (document.selectFirst("base[href]") != null) return null
    val body = document.selectFirst("body") ?: return null
    if (body.text().isNotBlank()) return null
    val elements = body.getAllElements()
    if (elements.any { it.normalName() in coverPageDisqualifyingElements }) return null
    val image = elements.filter { it.normalName() in setOf("img", "image") }.singleOrNull() ?: return null
    val reference = image.attr("src").ifBlank { image.attr("href") }.ifBlank { image.attr("xlink:href") }.trim()
    if (reference.isEmpty() || reference.startsWith('/')) return null
    val uri = runCatching { URI(reference.replace(" ", "%20")) }.getOrNull() ?: return null
    if (uri.isAbsolute || uri.rawAuthority != null || uri.rawQuery != null || uri.rawFragment != null) return null
    val path = resolveEpubImageReference(chapter.href, reference) ?: return null
    val raster = canonicalRoot.coverPageChild(path)?.takeIf { it.isFile && it.length() > 0 } ?: return null
    if (raster.extension.lowercase() !in setOf("jpg", "jpeg", "png", "gif", "webp")) return null
    val dimensions = runCatching { rasterDimensions(raster) }.getOrNull() ?: return null
    return path.takeIf { dimensions.first > 0 && dimensions.second > 0 }
}

private fun File.coverPageChild(href: String): File? =
    resolve(href).canonicalFile.takeIf { it.path.startsWith(path + File.separator) }

private val coverPageDisqualifyingElements = setOf(
    "video", "audio", "object", "embed", "iframe", "canvas", "picture", "math",
    "path", "rect", "circle", "ellipse", "line", "polyline", "polygon", "text", "use", "foreignobject",
)
