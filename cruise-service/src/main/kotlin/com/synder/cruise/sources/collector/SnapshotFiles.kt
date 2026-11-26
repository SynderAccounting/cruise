package com.synder.cruise.sources.collector

import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.StandardOpenOption
import org.springframework.core.io.InputStreamResource
import org.springframework.core.io.Resource
import org.springframework.http.ContentDisposition
import org.springframework.http.HttpHeaders
import org.springframework.http.MediaType
import org.springframework.http.ResponseEntity

/**
 * A file of a snapshot as an answer — for the people's API and the agents' alike: markdown, pictures and text to look at,
 * anything else to download. An SVG or an HTML file is downloaded too: it can carry a script, and it came from a ticket.
 */
internal fun snapshotFile(file: Path): ResponseEntity<Resource> {
    val name = file.fileName.toString()
    val (type, inline) =
        when (name.substringAfterLast('.', "").lowercase()) {
            "md" -> MediaType("text", "markdown", Charsets.UTF_8) to true
            "png" -> MediaType.IMAGE_PNG to true
            "jpg", "jpeg" -> MediaType.IMAGE_JPEG to true
            "gif" -> MediaType.IMAGE_GIF to true
            "webp" -> MediaType("image", "webp") to true
            "txt", "log" -> MediaType("text", "plain", Charsets.UTF_8) to true
            else -> MediaType.APPLICATION_OCTET_STREAM to false
        }
    val disposition = if (inline) ContentDisposition.inline() else ContentDisposition.attachment()
    return ResponseEntity
        .ok()
        .contentType(type)
        .header(HttpHeaders.CONTENT_DISPOSITION, disposition.filename(name, Charsets.UTF_8).build().toString())
        // Opened without following a link: the snapshot is in a tree sessions write in ([SnapshotFolder.resolve] checked the rest).
        .body(InputStreamResource(Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS, StandardOpenOption.READ)))
}
