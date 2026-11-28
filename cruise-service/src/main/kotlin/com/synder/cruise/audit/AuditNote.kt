package com.synder.cruise.audit

/**
 * A detail the acting code wants in the audit summary when the response body cannot carry it — e.g. which
 * repositories a rework was scoped to, which is a property of the *request*. Set it inside an [Audited] call;
 * [AuditAspect] takes it (clearing it) on the way out, so a note never leaks into the next request on the
 * same thread.
 */
object AuditNote {
    private val note = ThreadLocal<String?>()

    private val actor = ThreadLocal<String?>()

    private val target = ThreadLocal<Pair<String, String>?>()

    /** The `target_entity` of an action taken on an organization — every platform admin's action names the one it touched. */
    const val ORGANIZATION = "organization"

    fun set(text: String) = note.set(text)

    /**
     * What the audited call acted on — [entity] ([ORGANIZATION] for a platform admin's action) and its [id] — for the row's
     * `target_entity` and `target_id`, whatever its outcome: set it before anything can refuse the call, so a refusal names
     * its target too. [AuditAspect] takes it on the way out, as it takes the note.
     */
    fun target(
        entity: String,
        id: Any,
    ) = target.set(entity to id.toString())

    /** The target [target] named, once: whoever reads it clears it. */
    fun takeTarget(): Pair<String, String>? = target.get().also { target.remove() }

    fun take(): String? = note.get().also { note.remove() }

    /**
     * Whose action the audited call was when its caller only relayed it — a QA person's Approve a QA agent pressed for them
     * ([com.synder.cruise.delivery.service.DeliveryService.approveQaRelayed]). Set by the acting code only once it has
     * checked that [username] may take the action in the request's own project. [AuditAspect] records them as the row's
     * user when the call succeeds — a refused call stays its caller's — and the row stays in the request's organization and
     * project whoever is named: the caller's, which [username] was checked against.
     */
    fun actingFor(username: String) = actor.set(username)

    /** The user [actingFor] named, once: whoever reads it clears it. */
    fun takeActor(): String? = actor.get().also { actor.remove() }
}
