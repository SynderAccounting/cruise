package com.synder.cruise.delivery.service

import com.fasterxml.jackson.databind.ObjectMapper
import com.synder.cruise.integration.figma.FigmaClient
import com.synder.cruise.integration.figma.FigmaNode
import com.synder.cruise.integration.figma.FigmaNodes
import com.synder.cruise.sources.canonicalSourceSettings
import com.synder.cruise.tenancy.Tenant
import com.synder.cruise.tenancy.TenantContext
import java.io.File
import java.nio.file.Files
import java.util.UUID
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.ArgumentMatchers
import org.mockito.Mock
import org.mockito.Mockito.never
import org.mockito.Mockito.times
import org.mockito.Mockito.verify
import org.mockito.Mockito.`when`
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.junit.jupiter.MockitoSettings
import org.mockito.quality.Strictness

/**
 * A mock-up the portal could not read is a worse prompt, never a failed phase — so most of what matters
 * here is that every unhappy path ends in an honest note instead of an exception, and that the note tells
 * "the ticket has no design" apart from "the portal could not fetch it".
 */
@ExtendWith(MockitoExtension::class)
@MockitoSettings(strictness = Strictness.LENIENT)
class FigmaDesignReaderTest {
    @Mock lateinit var figmaClient: FigmaClient

    @Mock lateinit var imageStore: JiraImageStore

    private lateinit var reader: FigmaDesignReader
    private lateinit var dir: File

    private val mapper = ObjectMapper()
    private val sources = canonicalSourceSettings()

    @BeforeEach
    fun setUp() {
        dir = Files.createTempDirectory("figma-test").toFile()
        `when`(imageStore.dirFor(anyOfType(String::class.java), anyOfType(String::class.java))).thenReturn(dir)
        `when`(imageStore.projectRoot()).thenReturn(dir.parentFile)
        `when`(figmaClient.isConfigured()).thenReturn(true)
        reader = FigmaDesignReader(figmaClient, imageStore, sources)
    }

    @Suppress("UNCHECKED_CAST")
    private fun <T> anyOfType(clazz: Class<T>): T = ArgumentMatchers.any(clazz) as T

    private fun frame(
        id: String,
        name: String,
    ) = FigmaNode(id = id, tree = mapper.readTree("""{"type":"FRAME","name":"$name","absoluteBoundingBox":{"width":320,"height":64}}"""))

    private val link = "https://www.figma.com/design/AbCdEf123456/Checkout?node-id=1-23"

    @Test
    fun `a ticket with no design links says exactly that`() {
        val designs = reader.read("ACME-1", "root", "nothing to see here")

        assertThat(designs.note).contains("no design links")
        assertThat(designs.text).isNull()
        verify(figmaClient, never()).nodes(anyOfType(String::class.java), ArgumentMatchers.anyList() ?: emptyList())
    }

    @Test
    fun `links but no token is not the same as no links, and the note says so`() {
        `when`(figmaClient.isConfigured()).thenReturn(false)

        val designs = reader.read("ACME-1", "root", "design: $link")

        assertThat(designs.note).contains("1 design link", "no Figma token is configured")
        assertThat(designs.imagePaths).isEmpty()
    }

    @Test
    fun `a linked frame is described and rendered next to the ticket's attachments`() {
        `when`(figmaClient.nodes("AbCdEf123456", listOf("1:23")))
            .thenReturn(FigmaNodes(fileName = "Checkout", version = "9911223344", nodes = listOf(frame("1:23", "Payment card"))))
        `when`(figmaClient.renderPngUrls("AbCdEf123456", listOf("1:23"), 2)).thenReturn(mapOf("1:23" to "https://figma.s3/img.png"))
        `when`(figmaClient.download("https://figma.s3/img.png")).thenReturn(byteArrayOf(1, 2, 3))

        val designs = reader.read("ACME-1", "root", "design: $link")

        assertThat(designs.text).contains("Payment card", "Checkout", "320x64")
        assertThat(designs.imagePaths).hasSize(1)
        val written = File(designs.imagePaths.single())
        assertThat(written).exists()
        // The version is in the name, so an edited design lands beside the one already looked at.
        assertThat(written.name).contains("9911223344")
        // And the leading index is what the agent API addresses an attachment by.
        assertThat(written.name.substringBefore('-').toInt()).isGreaterThanOrEqualTo(FigmaDesignReader.INDEX_BASE)
    }

    @Test
    fun `a render already on disk is not fetched again`() {
        `when`(figmaClient.nodes("AbCdEf123456", listOf("1:23")))
            .thenReturn(FigmaNodes(fileName = "Checkout", version = "v1", nodes = listOf(frame("1:23", "Card"))))
        `when`(figmaClient.renderPngUrls("AbCdEf123456", listOf("1:23"), 2)).thenReturn(mapOf("1:23" to "https://figma.s3/img.png"))
        `when`(figmaClient.download("https://figma.s3/img.png")).thenReturn(byteArrayOf(1))

        reader.read("ACME-1", "root", "design: $link")
        reader.read("ACME-1", "root", "design: $link")

        // Rendering is the slow, rate-limited half of the API; the second pass reads the file it wrote.
        verify(figmaClient).renderPngUrls("AbCdEf123456", listOf("1:23"), 2)
    }

    @Test
    fun `a second prompt build reuses the outline without asking Figma again`() {
        `when`(figmaClient.nodes("AbCdEf123456", listOf("1:23")))
            .thenReturn(FigmaNodes(fileName = "Checkout", version = "v1", nodes = listOf(frame("1:23", "Card"))))
        `when`(figmaClient.renderPngUrls("AbCdEf123456", listOf("1:23"), 2)).thenReturn(mapOf("1:23" to "https://figma.s3/img.png"))
        `when`(figmaClient.download("https://figma.s3/img.png")).thenReturn(byteArrayOf(1))

        val first = reader.read("ACME-1", "root", "design: $link")
        val second = reader.read("ACME-1", "root", "design: $link")

        assertThat(second.text).isEqualTo(first.text)
        assertThat(second.imagePaths).isEqualTo(first.imagePaths)
        // The tree read burns the same Tier-1 budget as the render does; one fetch serves every phase.
        verify(figmaClient).nodes("AbCdEf123456", listOf("1:23"))
    }

    /** A project may read Figma with a token of its own, which may not see the file: what one project read is asked again in another. */
    @Test
    fun `a design one project read is asked for again in another`() {
        `when`(figmaClient.nodes("AbCdEf123456", listOf("1:23")))
            .thenReturn(FigmaNodes(fileName = "Checkout", version = "v1", nodes = listOf(frame("1:23", "Card"))))
        `when`(figmaClient.renderPngUrls("AbCdEf123456", listOf("1:23"), 2)).thenReturn(mapOf("1:23" to "https://figma.s3/img.png"))
        `when`(figmaClient.download("https://figma.s3/img.png")).thenReturn(byteArrayOf(1))
        val web = Tenant(UUID.randomUUID(), UUID.randomUUID())
        val api = Tenant(web.orgId, UUID.randomUUID())

        TenantContext.run(web) { reader.read("ACME-1", "root", "design: $link") }
        TenantContext.run(web) { reader.read("ACME-1", "root", "design: $link") }
        TenantContext.run(api) { reader.read("ACME-1", "root", "design: $link") }

        verify(figmaClient, times(2)).nodes("AbCdEf123456", listOf("1:23"))
    }

    @Test
    fun `a fetch that failed is asked again on the next build`() {
        `when`(figmaClient.nodes("AbCdEf123456", listOf("1:23"))).thenThrow(RuntimeException("429 Too Many Requests"))

        reader.read("ACME-1", "root", "design: $link")
        val designs = reader.read("ACME-1", "root", "design: $link")

        // A refusal must not be remembered as the design: the next phase gets a fresh chance.
        verify(figmaClient, org.mockito.Mockito.times(2)).nodes("AbCdEf123456", listOf("1:23"))
        assertThat(designs.note).contains("Could not read")
    }

    @Test
    fun `a link with no node reads the file's top-level frames`() {
        `when`(figmaClient.topLevelFrames("AbCdEf123456"))
            .thenReturn(FigmaNodes(fileName = "Checkout", version = "v1", nodes = listOf(frame("1:1", "Desktop"), frame("1:2", "Mobile"))))

        val designs = reader.read("ACME-1", "root", "https://www.figma.com/design/AbCdEf123456/Checkout")

        assertThat(designs.text).contains("Desktop", "Mobile")
        assertThat(designs.note).contains("2 frame(s) read")
    }

    @Test
    fun `Figma refusing the file degrades to a note, not an exception`() {
        `when`(figmaClient.nodes("AbCdEf123456", listOf("1:23"))).thenThrow(RuntimeException("404 Not Found"))

        val designs = reader.read("ACME-1", "root", "design: $link")

        assertThat(designs.note).contains("Could not read", "404")
        assertThat(designs.text).isNull()
    }

    @Test
    fun `a link pointing at nothing hints at the likely reason`() {
        `when`(figmaClient.nodes("AbCdEf123456", listOf("1:23")))
            .thenReturn(FigmaNodes(fileName = "Checkout", version = "v1", nodes = emptyList()))

        val designs = reader.read("ACME-1", "root", "design: $link")

        assertThat(designs.note).contains("not be shared with the portal's Figma account")
    }

    @Test
    fun `more frames than the cap are not all rendered`() {
        val many = (1..20).map { frame("1:$it", "Frame $it") }
        `when`(figmaClient.topLevelFrames("AbCdEf123456"))
            .thenReturn(FigmaNodes(fileName = "Big", version = "v1", nodes = many))

        val designs = reader.read("ACME-1", "root", "https://www.figma.com/design/AbCdEf123456/Big")

        assertThat(designs.note).contains("${sources.figma().render.framesPerTask} frame(s) read")
    }
}
