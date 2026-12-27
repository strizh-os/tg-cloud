package com.drdisagree.teledrive.core.dav

import java.io.File

/** Changes to a [DavTree]. Folders are named by the ids the tree gives them. */
interface DavEdits {

    /** A new place on this computer for a file that is being received. */
    fun newFile(): File

    /** Takes [content] over and puts it in place of [replaced]. */
    suspend fun put(folderId: String, name: String, content: File, replaced: DavNode?): DavResult

    suspend fun createFolder(folderId: String, name: String): DavResult

    suspend fun remove(node: DavNode): DavResult

    suspend fun move(node: DavNode, folderId: String, name: String, replaced: DavNode?): DavResult

    suspend fun copy(node: DavNode, folderId: String, name: String, replaced: DavNode?): DavResult
}

enum class DavResult(val status: String) {
    DONE("201 Created"),
    REFUSED("403 Forbidden"),
    TAKEN("405 Method Not Allowed"),
    EMPTY("415 Unsupported Media Type"),
    FAILED("500 Internal Server Error"),
    NO_SPACE("507 Insufficient Storage")
}
