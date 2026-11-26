package com.synder.cruise.sources.collector

import java.time.Duration

/** Where the collector's work runs — its own threads in the portal, the calling thread in a test. */
interface SourceCollectorRunner {
    fun submit(work: Runnable)

    /** Runs [work] every [period], the first time one period from now. */
    fun every(
        period: Duration,
        work: Runnable,
    )
}
