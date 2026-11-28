package com.synder.cruise.delivery.dto

data class AgentJiraPayload(
    val description: String?,
    val comments: List<String>,
    val attachmentUrls: List<String>,
    val issueType: String? = null,
    val affectedProducts: String? = null,
    /**
     * The fields named in `delivery.jira-context-fields`, in that setting's order. A local session gets
     * them as prompt sections right after DESCRIPTION; without them here an external agent would be
     * strictly worse informed than a local one about the same ticket.
     */
    val sections: List<AgentJiraSection> = emptyList(),
    /**
     * What the portal managed to read, in plain words — the same anti-guessing device the local prompt
     * carries. The agent cannot reach Jira, so without it "the ticket has no attachments" and "I was
     * given none" are indistinguishable, and it fills the gap with a confident guess.
     */
    val sourceNotes: List<String> = emptyList(),
)
