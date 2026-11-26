package com.synder.cruise.delivery.engine

/** How a provider authenticates its CLI. */
enum class AuthMethod {
    API_KEY,
    SUBSCRIPTION,
    ;

    companion object {
        fun fromSetting(
            value: String?,
            default: AuthMethod = API_KEY,
        ): AuthMethod = named(value) ?: default

        /** The method [value] names in any case — `apiKey`, `api_key`, `subscription` —, or null when it names none. */
        fun named(value: String?): AuthMethod? =
            when (value?.trim()?.lowercase()) {
                "apikey", "api_key" -> API_KEY
                "subscription" -> SUBSCRIPTION
                else -> null
            }
    }
}
