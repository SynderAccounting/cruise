package com.synder.cruise.skills

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import com.synder.cruise.security.accessTokenOf
import com.synder.cruise.security.jwt.JwtTokenProvider
import com.synder.cruise.security.repository.UserRepository
import java.io.ByteArrayOutputStream
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.util.UUID

/** The skills endpoints over HTTP on the test server at [base], each call with the access token of the person it names. */
class SkillsApi(
    private val base: () -> String,
    private val tokens: JwtTokenProvider,
    private val users: UserRepository,
) {
    private val http = HttpClient.newHttpClient()
    private val json = ObjectMapper()

    fun call(
        email: String,
        method: String,
        path: String,
        body: String? = null,
    ): HttpResponse<String> {
        val request =
            HttpRequest
                .newBuilder(URI("${base()}$path"))
                .header("Authorization", "Bearer ${tokens.accessTokenOf(email, users)}")
                .header("Content-Type", "application/json")
                .method(method, body?.let(HttpRequest.BodyPublishers::ofString) ?: HttpRequest.BodyPublishers.noBody())
        return http.send(request.build(), HttpResponse.BodyHandlers.ofString())
    }

    /** A multipart POST of [bytes] as the form's `file`, named [fileName], with the other [parts] given, each one part. */
    fun upload(
        email: String,
        path: String,
        bytes: ByteArray,
        fileName: String,
        parts: List<Pair<String, String>> = emptyList(),
    ): HttpResponse<String> {
        val boundary = "cruise-test-${UUID.randomUUID()}"
        val body = ByteArrayOutputStream()
        val line = { text: String -> body.write("$text\r\n".toByteArray()) }
        for ((name, value) in parts) {
            line("--$boundary")
            line("Content-Disposition: form-data; name=\"$name\"")
            line("")
            line(value)
        }
        line("--$boundary")
        line("Content-Disposition: form-data; name=\"file\"; filename=\"$fileName\"")
        line("Content-Type: application/zip")
        line("")
        body.write(bytes)
        line("")
        line("--$boundary--")
        val request =
            HttpRequest
                .newBuilder(URI("${base()}$path"))
                .header("Authorization", "Bearer ${tokens.accessTokenOf(email, users)}")
                .header("Content-Type", "multipart/form-data; boundary=$boundary")
                .POST(HttpRequest.BodyPublishers.ofByteArray(body.toByteArray()))
        return http.send(request.build(), HttpResponse.BodyHandlers.ofString())
    }

    /** A multipart POST no server can read: its file's part is opened and never closed. */
    fun unreadable(
        email: String,
        path: String,
    ): HttpResponse<String> {
        val boundary = "cruise-test-${UUID.randomUUID()}"
        val body = "--$boundary\r\nContent-Disposition: form-data; name=\"file\"; filename=\"skills.zip\"\r\nContent-Type: application/zip\r\n\r\nPK"
        val request =
            HttpRequest
                .newBuilder(URI("${base()}$path"))
                .header("Authorization", "Bearer ${tokens.accessTokenOf(email, users)}")
                .header("Content-Type", "multipart/form-data; boundary=$boundary")
                .POST(HttpRequest.BodyPublishers.ofString(body))
        return http.send(request.build(), HttpResponse.BodyHandlers.ofString())
    }

    fun json(response: HttpResponse<String>): JsonNode = json.readTree(response.body())
}
