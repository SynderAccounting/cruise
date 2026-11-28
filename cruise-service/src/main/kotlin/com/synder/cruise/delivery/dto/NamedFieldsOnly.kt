package com.synder.cruise.delivery.dto

import com.fasterxml.jackson.annotation.JsonAnySetter

/**
 * A request body that keeps the names of the fields it does not know instead of reading past them, so its endpoint can
 * refuse them ([refuseUnknown]). The portal reads past an unknown field everywhere else, which is right for a client newer
 * than the portal. Here it would change what is done: a client that names the server to deploy on by a name this portal
 * does not know would have a server picked for it, and nobody told.
 */
abstract class NamedFieldsOnly {
    private val unknown = sortedSetOf<String>()

    @JsonAnySetter
    fun unknownField(
        name: String,
        @Suppress("UNUSED_PARAMETER") value: Any?,
    ) {
        unknown += name
    }

    /** Refuses the body when it carried a field it does not know: [call] names the request, [known] what it takes. */
    fun refuseUnknown(
        call: String,
        known: String,
    ) {
        require(unknown.isEmpty()) {
            "$call does not take ${unknown.joinToString(", ")}: it takes $known. Update the client that sent the request."
        }
    }
}
