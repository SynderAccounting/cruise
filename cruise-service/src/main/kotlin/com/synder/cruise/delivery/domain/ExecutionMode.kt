package com.synder.cruise.delivery.domain

/**
 * What a run is asked to do with the work that already exists. An external agent receives it as `mode`, because
 * the three need different things from its git: nothing is there yet, amend what is there, or start it over.
 */
enum class ExecutionMode { INITIAL, REQUEST_CHANGES, FULL_REWORK }
