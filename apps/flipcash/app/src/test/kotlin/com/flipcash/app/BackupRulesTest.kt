package com.flipcash.app

import com.flipcash.shared.chat.media.ChatMediaUploads
import org.junit.Test
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import kotlin.test.assertTrue

/**
 * Staged chat photos are plaintext in `filesDir`, which backup copies by default. Each backup
 * section has to exclude their directory: `backup_rules` serves Android 11 and lower,
 * `data_extraction_rules` serves 12 and up.
 */
class BackupRulesTest {

    @Test
    fun `full backup excludes staged chat photos`() {
        assertExcludesStagedPhotos(rules("backup_rules.xml").documentElement, "full-backup-content")
    }

    @Test
    fun `cloud backup excludes staged chat photos`() {
        assertExcludesStagedPhotos(section("cloud-backup"), "cloud-backup")
    }

    @Test
    fun `device transfer excludes staged chat photos`() {
        assertExcludesStagedPhotos(section("device-transfer"), "device-transfer")
    }

    private fun section(tag: String): Element =
        rules("data_extraction_rules.xml").getElementsByTagName(tag).item(0) as Element

    private fun rules(name: String) =
        DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(File("src/main/res/xml/$name"))

    private fun assertExcludesStagedPhotos(section: Element, label: String) {
        val excludes = section.getElementsByTagName("exclude")
        val excluded = (0 until excludes.length).map { excludes.item(it) as Element }
            .filter { it.getAttribute("domain") == "file" }
            .map { it.getAttribute("path").trimEnd('/') }
        assertTrue(ChatMediaUploads.DIRECTORY in excluded, "$label must exclude file/${ChatMediaUploads.DIRECTORY}/, got $excluded")
    }
}
