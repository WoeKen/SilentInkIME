package io.silentink.ime.updater

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class DictPackUpdaterTest {

    @Test
    fun candidateUrlsIncludeJsDelivrFailoverAndOfficialRaw() {
        val noMirror = DictPackUpdater.buildCandidateUrls("base.dict.yaml", "")
        assertEquals(3, noMirror.size)
        assertTrue(noMirror[0].startsWith("https://fastly.jsdelivr.net/gh/iDvel/rime-ice@main/cn_dicts/"))
        assertTrue(noMirror[1].startsWith("https://cdn.jsdelivr.net/gh/iDvel/rime-ice@main/cn_dicts/"))
        assertTrue(noMirror[2].startsWith("https://raw.githubusercontent.com/iDvel/rime-ice/main/cn_dicts/"))

        val withMirror = DictPackUpdater.buildCandidateUrls("others.dict.yaml", "https://gh-proxy.com/")
        assertEquals(4, withMirror.size)
        assertTrue(withMirror[0].startsWith("https://gh-proxy.com/https://raw.githubusercontent.com/"))
    }

    @Test
    fun validatesLongHeaderRimeDictsAndRejectsHtmlErrors() {
        val tmpDir = Files.createTempDirectory("silentink_dict_test").toFile()
        try {
            // Simulate base.dict.yaml with 3,500 lines of comments before "..."
            val longHeaderFile = File(tmpDir, "base.dict.yaml")
            longHeaderFile.bufferedWriter(Charsets.UTF_8).use { w ->
                w.write("# Rime dictionary\n")
                repeat(3500) { idx -> w.write("# changelog entry $idx\n") }
                w.write("---\nname: base\n...\n")
                w.write("你好\tni hao\t50000\n")
                w.write("知道\tzhi dao\t40000\n")
                w.write("老叟\tlao sou\t4875\n")
                repeat(100) { w.write("测试词\tce shi ci\t1000\n") }
            }
            DictPackUpdater.validateRimeDictYaml(longHeaderFile, "base.dict.yaml")

            // Also validate real bundled base.dict.yaml and others.dict.yaml if present
            val assetsCn = File("src/main/assets/rime/cn_dicts")
            val realBase = File(assetsCn, "base.dict.yaml")
            val realOthers = File(assetsCn, "others.dict.yaml")
            if (realBase.exists()) {
                DictPackUpdater.validateRimeDictYaml(realBase, "base.dict.yaml")
            }
            if (realOthers.exists()) {
                DictPackUpdater.validateRimeDictYaml(realOthers, "others.dict.yaml")
            }

            // Reject HTML error page
            val htmlFile = File(tmpDir, "bad.dict.yaml")
            htmlFile.writeText("<!DOCTYPE html><html><body>" + "x".repeat(2048) + "</body></html>")
            var threw = false
            try {
                DictPackUpdater.validateRimeDictYaml(htmlFile, "bad.dict.yaml")
            } catch (_: IllegalStateException) {
                threw = true
            } catch (_: IllegalArgumentException) {
                threw = true
            }
            assertTrue("HTML payload MUST fail YAML validation", threw)
        } finally {
            tmpDir.deleteRecursively()
        }
    }
}
