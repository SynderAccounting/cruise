package com.synder.cruise.delivery.docs

import java.security.MessageDigest

/** The SHA-256 of a document's text, in hex — what an edit names as the text it was opened with. */
object DocumentHash {
    fun of(text: String): String =
        MessageDigest
            .getInstance("SHA-256")
            .digest(text.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
}
