package moe.antimony.hoshi.epub

import java.awt.image.BufferedImage
import java.io.File
import javax.imageio.ImageIO
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class EpubCoverCandidatesTest {
    @get:Rule val temp = TemporaryFolder()
    private val parser by lazy {
        EpubBookParser(temp.newFolder("cache")) { file -> ImageIO.read(file)?.let { it.width to it.height } }
    }

    @Test fun emptyOrMissingSvgFallsBackToExplicitMetadataCoverIncludingCachedOpening() {
        for (contents in listOf("", null)) {
            val root = fixture()
            if (contents != null) root.resolve("OPS/preferred.svg").writeText(contents)
            val book = parser.parse(root)
            assertEquals("OPS/images/alternate.jpg", book.coverHref)
            assertArrayEquals(root.resolve("OPS/images/alternate.jpg").readBytes(), book.readResource(book.coverHref!!))
            val cached = parser.parse(root, cachedBookInfo = book.bookInfo)
            assertEquals(book.coverHref, cached.coverHref)
            assertSame(book.bookInfo, cached.bookInfo)
        }
    }

    @Test fun brokenBitmapFallsBackToAnotherDeclaredCover() {
        val root = fixture(preferredName = "broken.jpg", preferredType = "image/jpeg")
        root.resolve("OPS/broken.jpg").writeText("not an image")
        assertEquals("OPS/images/alternate.jpg", parser.parse(root).coverHref)
    }

    @Test fun validPreferredBitmapAndSimpleSvgKeepPriorityOverMetadataCover() {
        val bitmap = fixture(preferredName = "preferred.jpg", preferredType = "image/jpeg")
        writeRaster(bitmap.resolve("OPS/preferred.jpg"))
        assertEquals("OPS/preferred.jpg", parser.parse(bitmap).coverHref)
        val svg = fixture()
        writeRaster(svg.resolve("OPS/images/wrapped.jpg"))
        svg.resolve("OPS/preferred.svg").writeText("""<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 10 20"><image href="images/wrapped.jpg" width="10" height="20"/></svg>""")
        assertEquals("OPS/images/wrapped.jpg", parser.parse(svg).coverHref)
    }

    @Test fun triesRemainingCoverImageDeclarationsBeforeLegacyMetadata() {
        val root = fixture()
        root.resolve("OPS/preferred.svg").writeText("")
        writeRaster(root.resolve("OPS/images/second.jpg"))
        root.resolve("OPS/package.opf").apply {
            writeText(readText().replace("</manifest>", """<item id="second" href="images/second.jpg" media-type="image/jpeg" properties="cover-image"/></manifest>"""))
        }
        assertEquals("OPS/images/second.jpg", parser.parse(root).coverHref)
    }

    @Test fun keepsDecodablePreferredCoversWithOtherRasterMimeTypes() {
        for ((extension, type) in listOf("jpg" to "image/jpg", "bmp" to "image/bmp")) {
            val root = fixture(preferredName = "preferred.$extension", preferredType = type)
            ImageIO.write(BufferedImage(10, 20, BufferedImage.TYPE_INT_RGB), extension, root.resolve("OPS/preferred.$extension"))
            assertEquals("OPS/preferred.$extension", parser.parse(root).coverHref)
        }
    }

    @Test fun unusableDeclarationsDoNotPromoteAnUnrelatedIllustration() {
        val root = fixture()
        root.resolve("OPS/preferred.svg").writeText("")
        root.resolve("OPS/images/alternate.jpg").writeText("broken JPEG")
        writeRaster(root.resolve("OPS/images/body.jpg"))
        root.resolve("OPS/package.opf").apply {
            writeText(readText().replace("</manifest>", """<item id="illustration" href="images/body.jpg" media-type="image/jpeg"/></manifest>"""))
        }
        assertNull(parser.parse(root).coverHref)
    }

    @Test fun rejectsExternalAndEscapingAlternativePathsBeforeReadingThem() {
        for (href in listOf("../../outside.jpg", "https://example.com/image.jpg", "//example.com/image.jpg")) {
            val root = fixture(alternateHref = href)
            root.resolve("OPS/preferred.svg").writeText("")
            writeRaster(root.parentFile.resolve("outside.jpg"))
            val inspected = mutableListOf<File>()
            val guarded = EpubBookParser(temp.newFolder()) { file -> inspected += file; 10 to 20 }
            assertNull(href, guarded.parse(root).coverHref)
            assertTrue(href, inspected.isEmpty())
        }
    }

    @Test fun complexSvgWithoutUsableAlternativeRemainsUnchanged() {
        val root = fixture()
        root.resolve("OPS/preferred.svg").writeText("""<svg xmlns="http://www.w3.org/2000/svg"><text>Cover</text></svg>""")
        root.resolve("OPS/images/alternate.jpg").writeText("broken JPEG")
        assertEquals("OPS/preferred.svg", parser.parse(root).coverHref)
    }

    @Test fun undeclaredSvgWrappedCoverPageSuppliesTheCoverIncludingCachedOpening() {
        val root = coverPageFixture(
            """<div style="text-align: center;"><svg xmlns="http://www.w3.org/2000/svg" xmlns:xlink="http://www.w3.org/1999/xlink" width="100%" height="100%" viewBox="0 0 600 875"><image width="600" height="875" xlink:href="../Images/embed0002_HD.jpg" href="../Images/embed0002_HD.jpg"></image></svg></div>""",
        )
        val book = parser.parse(root)
        assertEquals("item/Images/embed0002_HD.jpg", book.coverHref)
        assertEquals(book.coverHref, parser.parse(root, cachedBookInfo = book.bookInfo).coverHref)
    }

    @Test fun undeclaredImgCoverPageSuppliesTheCover() {
        val root = coverPageFixture("""<p><img src="../Images/embed0002_HD.jpg" alt=""/></p>""")
        assertEquals("item/Images/embed0002_HD.jpg", parser.parse(root).coverHref)
    }

    @Test fun firstPagesWithTextSeveralImagesOrDrawingsAreNotCoverPages() {
        for (body in listOf(
            """<p>Chapter one</p><img src="../Images/embed0002_HD.jpg"/>""",
            """<img src="../Images/embed0002_HD.jpg"/><img src="../Images/embed0000.gif"/>""",
            """<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 10 20"><rect width="5" height="5"/><image href="../Images/embed0002_HD.jpg" width="10" height="20"/></svg>""",
            """<img src="https://example.com/cover.jpg"/>""",
            """<img src="../../../outside.jpg"/>""",
            """<img src="../Images/missing.jpg"/>""",
        )) {
            assertNull(body, parser.parse(coverPageFixture(body)).coverHref)
        }
    }

    @Test fun declaredCoverKeepsPriorityOverCoverPage() {
        val root = coverPageFixture("""<img src="../Images/embed0002_HD.jpg"/>""")
        root.resolve("item/standard.opf").apply {
            writeText(readText().replace("""id="image-0" """, """id="image-0" properties="cover-image" """))
        }
        assertEquals("item/Images/embed0000.gif", parser.parse(root).coverHref)
    }

    /** Mirrors store-converted EPUBs that declare no cover and use generic image IDs. */
    private fun coverPageFixture(coverBody: String): File = temp.newFolder().also { root ->
        root.resolve("META-INF").mkdirs()
        root.resolve("META-INF/container.xml").writeText("""
            <?xml version="1.0"?>
            <container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container">
              <rootfiles><rootfile full-path="item/standard.opf" media-type="application/oebps-package+xml"/></rootfiles>
            </container>
        """.trimIndent())
        root.resolve("item/xhtml").mkdirs()
        root.resolve("item/Images").mkdirs()
        ImageIO.write(BufferedImage(4, 4, BufferedImage.TYPE_INT_RGB), "gif", root.resolve("item/Images/embed0000.gif"))
        writeRaster(root.resolve("item/Images/embed0002_HD.jpg"))
        root.resolve("item/xhtml/p-cover.xhtml").writeText("""
            <?xml version="1.0" encoding="UTF-8"?>
            <html xmlns="http://www.w3.org/1999/xhtml" xml:lang="ja"><head><title>Cover page</title></head><body>$coverBody</body></html>
        """.trimIndent())
        root.resolve("item/xhtml/p-001.xhtml").writeText(
            """<html xmlns="http://www.w3.org/1999/xhtml"><head><title>One</title></head><body><p>本文</p><img src="../Images/embed0000.gif"/></body></html>""",
        )
        root.resolve("item/standard.opf").writeText("""
            <package xmlns="http://www.idpf.org/2007/opf" version="3.0" unique-identifier="uid">
              <metadata xmlns:dc="http://purl.org/dc/elements/1.1/">
                <dc:identifier id="uid">cover-page</dc:identifier><dc:title>Cover page</dc:title>
              </metadata>
              <manifest>
                <item media-type="image/gif" id="image-0" href="Images/embed0000.gif"/>
                <item media-type="image/jpeg" id="image-1" href="Images/embed0002_HD.jpg"/>
                <item media-type="application/xhtml+xml" id="xhtml-0" href="xhtml/p-cover.xhtml" properties="svg"/>
                <item media-type="application/xhtml+xml" id="xhtml-1" href="xhtml/p-001.xhtml"/>
              </manifest>
              <spine><itemref linear="yes" idref="xhtml-0"/><itemref linear="yes" idref="xhtml-1"/></spine>
            </package>
        """.trimIndent())
    }

    private fun fixture(
        preferredName: String = "preferred.svg",
        preferredType: String = "image/svg+xml",
        alternateHref: String = "images/alternate.jpg",
    ): File = temp.newFolder().also { root ->
        writeMinimalExtractedEpub(root)
        writeRaster(root.resolve("OPS/images/alternate.jpg"))
        root.resolve("OPS/package.opf").writeText("""
            <package xmlns="http://www.idpf.org/2007/opf" version="3.0" unique-identifier="uid">
              <metadata xmlns:dc="http://purl.org/dc/elements/1.1/">
                <dc:identifier id="uid">fixture</dc:identifier><dc:title>Cover candidates</dc:title>
                <meta name="cover" content="alternate"/>
              </metadata>
              <manifest>
                <item id="preferred" href="$preferredName" media-type="$preferredType" properties="cover-image"/>
                <item id="alternate" href="$alternateHref" media-type="image/jpeg"/>
                <item id="chapter" href="text/chapter-1.xhtml" media-type="application/xhtml+xml"/>
                <item id="wrapped" href="images/wrapped.jpg" media-type="image/jpeg"/>
              </manifest>
              <spine><itemref idref="chapter"/></spine>
            </package>
        """.trimIndent())
    }

    private fun writeRaster(file: File) {
        file.parentFile.mkdirs()
        ImageIO.write(BufferedImage(10, 20, BufferedImage.TYPE_INT_RGB), "jpg", file)
    }
}
