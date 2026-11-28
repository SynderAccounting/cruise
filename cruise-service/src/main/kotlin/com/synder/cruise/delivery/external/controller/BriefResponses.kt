package com.synder.cruise.delivery.external.controller

import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.util.HexFormat
import org.springframework.http.MediaType
import org.springframework.http.ResponseEntity
import org.springframework.web.servlet.support.ServletUriComponentsBuilder

private val MARKDOWN = MediaType("text", "markdown", StandardCharsets.UTF_8)

/**
 * An agent brief as the API answers it: markdown, with an ETag. A reader that sends it back as If-None-Match gets a 304
 * while the text is unchanged — Spring MVC answers that itself for a GET — so an agent can re-read its brief before every
 * cycle and download it only when a release changed it.
 */
internal fun briefResponse(text: String): ResponseEntity<String> {
    val digest = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(text.toByteArray(StandardCharsets.UTF_8)))
    return ResponseEntity
        .ok()
        .eTag("\"${digest.take(ETAG_LENGTH)}\"")
        .contentType(MARKDOWN)
        .body(text)
}

/**
 * This portal's address as the request reached it: the scheme and host the proxies forward (`server.request.header.forwarded.strategy`)
 * — `https://cruise.example.com` for a call through the public address. A brief names the API at the address its reader
 * already uses.
 */
internal fun portalUrl(): String = ServletUriComponentsBuilder.fromCurrentContextPath().build().toUriString()

/** Hex digits of the brief's SHA-256 in its ETag: enough to tell two versions apart. */
private const val ETAG_LENGTH = 16
