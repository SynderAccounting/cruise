package com.synder.cruise.delivery.service

/** Thrown at a worker's check once its start was cancelled; [reason] is what the cancel said. Never leaves the worker. */
class StartCancelled(
    val reason: String,
) : RuntimeException(reason)
