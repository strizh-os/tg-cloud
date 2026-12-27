package com.drdisagree.teledrive.core.dav

/** [name] is unique within its folder and safe to use as one path segment. */
data class DavNode(
    val id: String?,
    val name: String,
    val isFolder: Boolean,
    val size: Long = 0,
    val mimeType: String = "",
    val createdAt: Long = 0,
    val modifiedAt: Long = 0
)
