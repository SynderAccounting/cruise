package com.synder.cruise.delivery.service

/**
 * The addresses a ticket body points at, minus the ones the portal follows itself.
 *
 * A description routinely links the thing that actually specifies the work — a doc page, a report, the
 * tool that shows the bug. The portal reads none of those, so they arrive as text in the middle of a
 * paragraph and stay unread: nothing tells the agent they are there, or that opening one is its job.
 *
 * Figma is deliberately absent. [FigmaDesignReader] fetches those with the portal's own token, describes
 * the frames and puts their pictures on disk; an agent fetching the same URL over plain HTTP would get
 * the app shell and nothing else.
 */
object DescriptionLinks {
    private val URL = Regex("""https?://[^\s<>"'\]\)]+""")

    /** `figma.com` and its subdomains — but not a lookalike host that merely ends in it. */
    private val FIGMA = Regex("""^https?://(?:[\w-]+\.)*figma\.com/""", RegexOption.IGNORE_CASE)

    /**
     * The links in [text], in the order it mentions them, one entry however many times an address repeats.
     * Trailing sentence punctuation is not part of a link — a body writes "see https://x/y." far more often
     * than it links a page whose path ends in a full stop.
     */
    fun find(text: String?): List<String> =
        URL
            .findAll(text.orEmpty())
            .map { it.value.trimEnd('.', ',', ';', ':', '!', '?') }
            .filterNot { FIGMA.containsMatchIn(it) }
            .distinct()
            .toList()
}
