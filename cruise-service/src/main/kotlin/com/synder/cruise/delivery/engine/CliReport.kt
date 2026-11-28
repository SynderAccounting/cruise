package com.synder.cruise.delivery.engine

/**
 * What the CLI itself said about a run on one line of its output ([ClaudeEngine.cliReport]): the values of the fields the
 * credit patterns read, one at a time, and the words a person reads.
 */
class CliReport(
    /** Each named field's value, as text: what the patterns are matched against — never the whole line. */
    val fields: List<String>,
    /** The CLI's own words: an error result's or an API error's text, else the fields run together. */
    val words: String,
    /** An error of the run — an API error, a failed result, an API retry — rather than a plain line of the CLI's. */
    val error: Boolean,
    /**
     * An `api_retry` event: an error the CLI is retrying, which may still pass — never a rate limit given up
     * ([ClaudeCreditWatch]).
     */
    val retry: Boolean = false,
)
