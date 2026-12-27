package com.drdisagree.teledrive.desktop.share

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class RcloneAccountsTest {

    @get:Rule
    val folder = TemporaryFolder()

    private val config by lazy { File(folder.root, "rclone/rclone.conf") }
    private val accounts by lazy { RcloneAccounts(config) }

    private fun existing(text: String) {
        config.parentFile.mkdirs()
        config.writeText(text)
    }

    @Test
    fun `the account is written where there was nothing`() {
        accounts.set(listOf("Home" to "http://127.0.0.1:5000/"), "one")
        assertTrue(config.readText().startsWith("[Home]\ntype = webdav\ndescription = TG-Cloud drive\nurl = http://127.0.0.1:5000/\n"))
    }

    @Test
    fun `adding twice leaves one account with the new token`() {
        accounts.set(listOf("Home" to "http://127.0.0.1:5000/"), "one")
        accounts.set(listOf("Home" to "http://127.0.0.1:5001/"), "two")

        val text = config.readText()
        assertEquals(1, text.split("[Home]").size - 1)
        assertFalse(text.contains("one"))
        assertTrue(text.contains("bearer_token = two"))
    }

    @Test
    fun `other accounts survive on both sides`() {
        val others = "[a]\r\ntype = drive\r\ntoken = {\"x\":1}\r\n\r\n[b]\r\ntype = s3\r\n"
        existing(others)
        accounts.set(listOf("Home" to "http://127.0.0.1:5000/"), "one")
        config.appendText("\n[c]\ntype = ftp\n")
        accounts.remove()

        assertEquals(others + "[c]\ntype = ftp\n", config.readText())
    }

    @Test
    fun `every drive has a name rclone takes, and a gone drive goes`() {
        existing("[home]\ntype = s3\n")
        val titles = listOf("Home", "Курс: «Мода»", "***", "Home", "K")
        accounts.set(titles.map { it to "http://127.0.0.1:5000/1/" }, "one")
        val names = config.readLines().filter { it.startsWith("[") }
        assertEquals(listOf("[home]", "[Home 2]", "[Курс Мода]", "[TG-Cloud]", "[Home 3]", "[TG-Cloud K]"), names)

        accounts.set(emptyList(), "one")
        assertEquals("[home]\ntype = s3\n", config.readText())
    }

    @Test
    fun `a locked configuration is not touched`() {
        val locked = "# Encrypted rclone configuration File\n\nRCLONE_ENCRYPT_V0:\nabc"
        existing(locked)
        accounts.set(listOf("Home" to "http://127.0.0.1:5000/"), "one")
        assertEquals(locked, config.readText())
    }

    @Test
    fun `removing from nothing makes no file`() {
        accounts.remove()
        assertFalse(config.exists())
    }

    @Test
    fun `the configuration in use is chosen for old and new versions`() {
        val new = File(folder.root, "new.conf")
        val old = File(folder.root, "old.conf")
        assertEquals(old, rcloneConfig(listOf(new, old)))
        old.writeText("[a]")
        assertEquals(old, rcloneConfig(listOf(new, old)))
        new.writeText("[a]")
        assertEquals(new, rcloneConfig(listOf(new, old)))
    }
}
