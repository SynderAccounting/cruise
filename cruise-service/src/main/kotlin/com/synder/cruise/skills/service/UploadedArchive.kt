package com.synder.cruise.skills.service

import java.io.InputStream

/** An archive of skills as it was uploaded: the file's name as the browser gave it, its size, and its bytes. */
class UploadedArchive(
    val fileName: String?,
    val size: Long,
    val open: () -> InputStream,
)
