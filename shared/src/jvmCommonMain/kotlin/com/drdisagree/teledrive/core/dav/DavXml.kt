package com.drdisagree.teledrive.core.dav

import java.net.URLEncoder
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter

internal object DavXml {

    fun listing(entries: List<Pair<List<String>, DavNode>>): String = buildString {
        append("""<?xml version="1.0" encoding="utf-8"?>""")
        append("""<D:multistatus xmlns:D="DAV:">""")
        entries.forEach { (path, node) -> entry(path, node) }
        append("</D:multistatus>")
    }

    fun date(millis: Long): String =
        DateTimeFormatter.RFC_1123_DATE_TIME.format(Instant.ofEpochMilli(millis).atOffset(ZoneOffset.UTC))

    private fun StringBuilder.entry(path: List<String>, node: DavNode) {
        append("<D:response><D:href>").append(href(path, node.isFolder)).append("</D:href>")
        append("<D:propstat><D:prop>")
        append("<D:displayname>").append(escape(node.name)).append("</D:displayname>")
        if (node.isFolder) {
            append("<D:resourcetype><D:collection/></D:resourcetype>")
        } else {
            append("<D:resourcetype/>")
            append("<D:getcontentlength>").append(node.size).append("</D:getcontentlength>")
            if (node.mimeType.isNotBlank()) {
                append("<D:getcontenttype>").append(escape(node.mimeType)).append("</D:getcontenttype>")
            }
        }
        if (node.createdAt > 0) {
            append("<D:creationdate>").append(Instant.ofEpochMilli(node.createdAt)).append("</D:creationdate>")
        }
        if (node.modifiedAt > 0) {
            append("<D:getlastmodified>").append(date(node.modifiedAt)).append("</D:getlastmodified>")
        }
        append("</D:prop><D:status>HTTP/1.1 200 OK</D:status></D:propstat></D:response>")
    }

    private fun href(path: List<String>, isFolder: Boolean): String {
        val joined = path.joinToString("/") { URLEncoder.encode(it, "UTF-8").replace("+", "%20") }
        return if (isFolder && joined.isNotEmpty()) "/$joined/" else "/$joined"
    }

    private fun escape(text: String): String = buildString {
        text.forEach { char ->
            when {
                char == '&' -> append("&amp;")
                char == '<' -> append("&lt;")
                char == '>' -> append("&gt;")
                char < ' ' || char == '\uFFFE' || char == '\uFFFF' -> Unit
                else -> append(char)
            }
        }
    }
}
