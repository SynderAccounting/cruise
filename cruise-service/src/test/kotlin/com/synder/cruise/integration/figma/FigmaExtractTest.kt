package com.synder.cruise.integration.figma

import com.fasterxml.jackson.databind.ObjectMapper
import com.synder.cruise.sources.canonicalSourceSettings
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/**
 * The render shows what the design looks like; this is what it *is*. The facts that matter are the ones a
 * developer would otherwise have to eyeball and get slightly wrong: exact text, exact colour, spacing.
 */
class FigmaExtractTest {
    private val mapper = ObjectMapper()
    private val limits = canonicalSourceSettings().figma().outline

    private fun node(json: String) = FigmaNode(id = "1:23", tree = mapper.readTree(json))

    /** The outline as a portal with the example's limits writes it. */
    private fun FigmaExtract.describe(node: FigmaNode): String = describe(node, limits)

    @Test
    fun `a frame reports its size, colour and auto-layout`() {
        val described =
            FigmaExtract.describe(
                node(
                    """
                    {"type":"FRAME","name":"Checkout card","absoluteBoundingBox":{"width":360.4,"height":200},
                     "fills":[{"type":"SOLID","color":{"r":0.114,"g":0.306,"b":0.847,"a":1}}],
                     "layoutMode":"VERTICAL","itemSpacing":12,"paddingTop":16,"paddingLeft":16,
                     "paddingRight":16,"paddingBottom":0,"cornerRadius":8}
                    """,
                ),
            )

        assertThat(described).contains("FRAME Checkout card")
        assertThat(described).contains("360x200")
        assertThat(described).contains("#1D4ED8")
        assertThat(described).contains("column, gap 12, padding 16/16/0/16")
        assertThat(described).contains("radius 8")
    }

    @Test
    fun `text layers keep their words exactly — that is the copy somebody has to type`() {
        val described =
            FigmaExtract.describe(
                node("""{"type":"FRAME","name":"Card","children":[{"type":"TEXT","name":"Label","characters":"Save changes"}]}"""),
            )

        assertThat(described).contains("\"Save changes\"")
    }

    @Test
    fun `a newline in a text layer stays on one line of the outline`() {
        val described =
            FigmaExtract.describe(node("""{"type":"TEXT","name":"Body","characters":"first\nsecond"}"""))

        assertThat(described.lines()).hasSize(1)
        assertThat(described).contains("first ⏎ second")
    }

    @Test
    fun `transparency is stated rather than rounded away`() {
        val described =
            FigmaExtract.describe(
                node("""{"type":"RECTANGLE","name":"Scrim","fills":[{"type":"SOLID","color":{"r":0,"g":0,"b":0,"a":0.5}}]}"""),
            )

        assertThat(described).contains("#000000 @ 50%")
    }

    @Test
    fun `a gradient is named, not decoded into numbers nobody asked for`() {
        val described =
            FigmaExtract.describe(node("""{"type":"RECTANGLE","name":"Hero","fills":[{"type":"GRADIENT_LINEAR"}]}"""))

        assertThat(described).contains("fill gradient linear")
    }

    @Test
    fun `a hidden layer is not described — it is not in the design`() {
        val described =
            FigmaExtract.describe(
                node(
                    """{"type":"FRAME","name":"Card","children":[
                        {"type":"TEXT","name":"Old copy","characters":"do not ship","visible":false},
                        {"type":"TEXT","name":"Live copy","characters":"ship this"}]}""",
                ),
            )

        assertThat(described).doesNotContain("do not ship")
        assertThat(described).contains("ship this")
    }

    @Test
    fun `nesting is shown by indentation`() {
        val described =
            FigmaExtract.describe(
                node("""{"type":"FRAME","name":"Outer","children":[{"type":"FRAME","name":"Inner"}]}"""),
            )

        assertThat(described.lines()[1]).startsWith("  FRAME Inner")
    }

    @Test
    fun `a frame with hundreds of layers is capped and says so`() {
        val children = (1..400).joinToString(",") { """{"type":"TEXT","name":"L$it","characters":"t$it"}""" }
        val described = FigmaExtract.describe(node("""{"type":"FRAME","name":"Huge","children":[$children]}"""))

        assertThat(described).contains("more layers not listed")
        assertThat(described.lines().size).isLessThan(210)
    }
}
