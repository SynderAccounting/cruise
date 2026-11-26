package com.synder.cruise.email

import org.springframework.web.util.HtmlUtils

/**
 * The one look of the portal's messages: the Cruise logo and name above a white card on a quiet ground — a heading,
 * "Hello,", the lead, facts, a button with its raw link under it, extra lines, the note, and the signature — then a footer
 * naming the portal. The same content as plain text. A message passes only its words ([Content]); every value is escaped
 * in the HTML, links included.
 *
 * The HTML is built for mail clients: tables and inline styles, no style sheet, light only. The logo is not fetched from
 * anywhere: it travels inside the message as an inline part, [LOGO_CID] ([SmtpEmailSender]).
 */
object EmailLayout {
    /** The Content-ID of the logo part, which the HTML shows as `cid:cruise-logo`. */
    const val LOGO_CID = "cruise-logo"

    /** The logo on the classpath: a 96 by 96 PNG, shown at 32 by 32. */
    const val LOGO_RESOURCE = "/email/cruise-logo.png"

    /** A link and what it reads: a button's label, or the linked words of a line. */
    data class Link(
        val label: String,
        val href: String,
    )

    /** A line after the button: [text], then [link] if any — "Forgot your password? Set a new one". */
    data class Line(
        val text: String,
        val link: Link? = null,
    )

    /** One message's words, in the order they read. [portal] is the portal's address, which the signature and footer name. */
    data class Content(
        val heading: String,
        val lead: List<String>,
        val facts: List<Pair<String, String>> = emptyList(),
        val button: Link? = null,
        val extra: List<Line> = emptyList(),
        val note: String? = null,
        val portal: String,
    )

    data class Rendered(
        val text: String,
        val html: String,
    )

    fun render(content: Content): Rendered = Rendered(text(content), html(content))

    /**
     * The plain text: "Hello,", the lead, the facts one per line, the link, the extra lines and the note, a blank line
     * between each, then the signature and the footer. The link follows its button's label ("Sign in: …") unless the lead
     * ends with a colon and so already introduces it.
     */
    fun text(content: Content): String {
        val blocks = mutableListOf(GREETING)
        blocks += content.lead
        if (content.facts.isNotEmpty()) blocks += content.facts.joinToString("\n") { (label, value) -> "$label: $value" }
        content.button?.let { button ->
            blocks += if (content.lead.lastOrNull()?.endsWith(":") == true) button.href else "${button.label}: ${button.href}"
        }
        content.extra.forEach { line -> blocks += line.link?.let { "${line.text} ${it.label}: ${it.href}" } ?: line.text }
        content.note?.let { blocks += it }
        blocks += "$SIGNATURE\n${content.portal}"
        blocks += footer(content.portal)
        return blocks.joinToString("\n\n")
    }

    fun html(content: Content): String {
        val card = StringBuilder()
        card
            .append("<h1 style=\"margin:0 0 12px;font-family:$FONT;font-size:22px;line-height:1.3;font-weight:700;color:$INK;\">")
            .append(esc(content.heading))
            .append("</h1>\n")
        card.append(paragraph(esc(GREETING)))
        content.lead.forEach { card.append(paragraph(esc(it))) }
        if (content.facts.isNotEmpty()) {
            val facts = content.facts.joinToString("<br>") { (label, value) -> "<b style=\"color:$INK;\">${esc(label)}:</b> ${esc(value)}" }
            card.append(paragraph(facts))
        }
        content.button?.let { card.append(button(it)) }
        content.extra.forEach { line ->
            card.append(paragraph(esc(line.text) + (line.link?.let { " ${anchor(it, "color:$INK;")}." } ?: "")))
        }
        content.note?.let { card.append(paragraph(esc(it))) }
        card.append(signature(content.portal))
        return page(card.toString(), content.portal)
    }

    /** How every message begins, whoever it is for: never a typed name. */
    private const val GREETING = "Hello,"
    private const val SIGNATURE = "The Cruise team"
    private const val INK = "#0b0c0e"
    private const val BODY = "#33363b"
    private const val MUTED = "#6b6f75"
    private const val FONT = "-apple-system,'Segoe UI',Roboto,Helvetica,Arial,sans-serif"

    private fun footer(portal: String): String = "This is an automatic message about your Cruise account at $portal."

    private fun esc(text: String): String = HtmlUtils.htmlEscape(text, Charsets.UTF_8.name())

    /** [inner], already escaped, as a body paragraph. */
    private fun paragraph(inner: String): String =
        "<p style=\"margin:0 0 14px;font-family:$FONT;font-size:15px;line-height:1.6;color:$BODY;\">$inner</p>\n"

    private fun anchor(
        link: Link,
        style: String,
    ): String = "<a href=\"${esc(link.href)}\" style=\"$style\">${esc(link.label)}</a>"

    /** A link drawn as a button, and the raw link under it for a client that hides the button. */
    private fun button(link: Link): String {
        val style =
            "display:inline-block;background-color:$INK;color:#ffffff;text-decoration:none;font-weight:600;font-size:15px;" +
                "line-height:1.2;padding:12px 22px;border-radius:8px;border-bottom:3px solid #ffb224;"
        val raw = Link(link.href, link.href)
        return "<table role=\"presentation\" cellpadding=\"0\" cellspacing=\"0\" border=\"0\" style=\"margin:22px 0;\"><tr>" +
            "<td style=\"border-radius:8px;background-color:$INK;\">${anchor(link, style)}</td></tr></table>\n" +
            "<p style=\"margin:0 0 14px;font-family:$FONT;font-size:12.5px;line-height:1.6;color:$MUTED;word-break:break-all;\">" +
            "Or open this link: ${anchor(raw, "color:$MUTED;")}</p>\n"
    }

    private fun signature(portal: String): String =
        "<table role=\"presentation\" width=\"100%\" cellpadding=\"0\" cellspacing=\"0\" border=\"0\" style=\"margin-top:22px;\"><tr>" +
            "<td style=\"padding-top:16px;border-top:1px solid #ecebe6;font-family:$FONT;font-size:14px;line-height:1.6;color:$BODY;\">" +
            "<b style=\"color:$INK;\">$SIGNATURE</b><br>${anchor(Link(portal, portal), "color:$BODY;")}</td></tr></table>\n"

    /** The document: the ground, the brand row, the card holding [card], and the footer naming [portal]. */
    private fun page(
        card: String,
        portal: String,
    ): String = HEAD + card + "</td></tr>\n" + FOOT_OPEN + esc(footer(portal)) + "</td></tr>\n" + TAIL

    private val HEAD =
        """
        |<!DOCTYPE html>
        |<html lang="en">
        |<head>
        |<meta charset="UTF-8">
        |<meta name="viewport" content="width=device-width, initial-scale=1">
        |<meta name="color-scheme" content="light">
        |<meta name="supported-color-schemes" content="light">
        |</head>
        |<body style="margin:0;padding:0;background-color:#f4f3f0;">
        |<table role="presentation" width="100%" cellpadding="0" cellspacing="0" border="0" style="background-color:#f4f3f0;"><tr>
        |<td align="center" style="padding:24px 16px;">
        |<table role="presentation" width="100%" cellpadding="0" cellspacing="0" border="0" style="max-width:560px;">
        |<tr><td style="padding:8px 4px 16px;">
        |<table role="presentation" cellpadding="0" cellspacing="0" border="0"><tr>
        |<td style="vertical-align:middle;"><img src="cid:$LOGO_CID" width="32" height="32" alt="Cruise" style="display:block;border:0;"></td>
        |<td style="vertical-align:middle;padding-left:10px;font-family:$FONT;font-size:18px;font-weight:700;color:$INK;">Cruise</td>
        |</tr></table>
        |</td></tr>
        |<tr><td style="background-color:#ffffff;border:1px solid #e2e0da;border-radius:12px;padding:32px 32px 28px;font-family:$FONT;">
        |
        """.trimMargin()

    private const val FOOT_OPEN = "<tr><td style=\"padding:16px 4px 4px;font-family:$FONT;font-size:12px;line-height:1.6;color:#75797f;\">"

    private val TAIL =
        """
        |</table>
        |</td></tr></table>
        |</body>
        |</html>
        |
        """.trimMargin()
}
