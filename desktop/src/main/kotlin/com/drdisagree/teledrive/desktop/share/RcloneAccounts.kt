package com.drdisagree.teledrive.desktop.share

import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/**
 * The drives as accounts in an rclone configuration, which the RustyFiles file manager lists in
 * its sidebar. Ours carry a mark. Other accounts in the file stay byte for byte as they are.
 */
class RcloneAccounts(private val config: File) {

    /** Makes ours exactly [drives], a title and an address each. */
    fun set(drives: List<Pair<String, String>>, token: String) = edit { others ->
        val taken = others.map { it.trim() }.filter(::isHeader).mapTo(HashSet()) { it.lowercase() }
        others + drives.flatMap { (title, url) ->
            listOf(
                "[${freeName(title, taken)}]",
                "type = webdav",
                MARK,
                "url = $url",
                "vendor = other",
                "bearer_token = $token"
            )
        }
    }

    fun remove() {
        if (config.isFile) edit { it }
    }

    private fun edit(change: (List<String>) -> List<String>) {
        val before = if (config.isFile) config.readText() else ""
        // Only its owner can open a configuration locked with a password.
        if (before.lineSequence().any { it.startsWith("RCLONE_ENCRYPT_") }) return

        val after = change(withoutOurs(before)).joinToString("") { "$it\n" }
        if (after == before) return

        config.parentFile.mkdirs()
        val part = File(config.path + ".tg-cloud")
        part.writeText(after)
        Files.move(part.toPath(), config.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
    }

    private fun withoutOurs(text: String): List<String> {
        if (text.isEmpty()) return emptyList()
        val sections = mutableListOf(mutableListOf<String>())
        text.split("\n").forEach { line ->
            if (isHeader(line.trim())) sections += mutableListOf<String>()
            sections.last() += line
        }
        val kept = sections.filterNot { section -> section.any { it.trim() == MARK } }.flatten()
        return if (kept.lastOrNull()?.isEmpty() == true) kept.dropLast(1) else kept
    }

    private fun isHeader(line: String) = line.startsWith("[") && line.endsWith("]")

    /** rclone takes letters, digits and a few signs, and no sign or space at the ends. */
    private fun freeName(title: String, taken: MutableSet<String>): String {
        val clean = title.map { if (it.isLetterOrDigit() || it in "_-. ") it else ' ' }.joinToString("")
            .replace(Regex(" +"), " ").trim(' ', '-', '.').ifEmpty { "TG-Cloud" }
            .let { if (it.length == 1) "TG-Cloud $it" else it }
        var name = clean
        var number = 2
        while (!taken.add("[${name.lowercase()}]")) name = "$clean ${number++}"
        return name
    }

    private companion object {
        const val MARK = "description = TG-Cloud drive"
    }
}

/**
 * RustyFiles up to 1.3.4 reads the last of [places]. Later versions read the first, and move the
 * last there while the first is empty.
 */
fun rcloneConfig(places: List<File>): File? =
    places.firstOrNull { it.length() > 0 } ?: places.lastOrNull()
