package com.synder.cruise.integration

/**
 * A request Cruise does not send: an organization's address that is not https or resolves to a non-public one. [message] is
 * what Test connection shows and the jobs log; a request answers it 409. It has no cause, so no retry repeats it and no
 * circuit breaker counts it.
 */
class OutboundAddressRefused(
    override val message: String,
) : IntegrationException("Cruise", message)
