package com.drdisagree.teledrive.core.dav

import com.drdisagree.teledrive.core.media.MediaByteSource

interface DavTree {

    /** Contents of a folder; null is the top of the drive. */
    suspend fun children(folderId: String?): List<DavNode>

    /** Null when the file cannot be read now, for example without its key. */
    suspend fun open(fileId: String): MediaByteSource?
}
