package com.synder.cruise.delivery.config

import org.springframework.transaction.support.TransactionSynchronization
import org.springframework.transaction.support.TransactionSynchronizationManager

/**
 * The settings the transaction running now has written, until it ends. [DeliverySettingsResolver] reads them from the
 * database for the rest of it rather than from its cache, which keeps what is committed and is cleared once the write is:
 * the transaction reads what it wrote — a Save changes checks a value against the settings saved before it in the same
 * Save — and no other thread is handed a value a rollback may still take back.
 */
object SettingsWrittenNow {
    private val resource = SettingsWrittenNow::class.java.name

    /** Records that the transaction running now wrote [key]; nothing outside a transaction, where a write is committed at once. */
    fun mark(key: String) {
        if (!TransactionSynchronizationManager.isSynchronizationActive()) return
        val written = keys() ?: mutableSetOf<String>().also(::bind)
        written += key
    }

    /** Whether the transaction running now wrote [key]. */
    fun contains(key: String): Boolean = keys()?.contains(key) == true

    @Suppress("UNCHECKED_CAST")
    private fun keys(): MutableSet<String>? = TransactionSynchronizationManager.getResource(resource) as MutableSet<String>?

    private fun bind(keys: MutableSet<String>) {
        TransactionSynchronizationManager.bindResource(resource, keys)
        TransactionSynchronizationManager.registerSynchronization(
            object : TransactionSynchronization {
                override fun afterCompletion(status: Int) {
                    TransactionSynchronizationManager.unbindResourceIfPossible(resource)
                }
            },
        )
    }
}
