package com.drdisagree.teledrive.core.dav

/**
 * A drive may hold several items with one name, or names Windows refuses. Folders come first, so
 * a file never takes the name of a folder and hides what is inside.
 */
internal object DavNames {

    private const val FORBIDDEN = "\\/:*?\"<>|"

    fun unique(nodes: List<DavNode>): List<DavNode> {
        val taken = HashSet<String>()
        return nodes.sortedByDescending { it.isFolder }.map { node ->
            val clean = clean(node.name)
            var name = clean
            var number = 2
            while (!taken.add(name.lowercase())) name = numbered(clean, number++, node.isFolder)
            node.copy(name = name)
        }
    }

    private fun clean(name: String): String {
        val safe = name.map { if (it < ' ' || it in FORBIDDEN) '_' else it }.joinToString("")
        return safe.trim().trimEnd('.', ' ').ifEmpty { "_" }
    }

    private fun numbered(name: String, number: Int, isFolder: Boolean): String {
        val dot = if (isFolder) -1 else name.lastIndexOf('.')
        return if (dot <= 0) "$name ($number)" else "${name.take(dot)} ($number)${name.drop(dot)}"
    }
}
