package com.synder.cruise.delivery.service

import com.fasterxml.jackson.databind.ObjectMapper
import com.synder.cruise.integration.CredentialResolver
import com.synder.cruise.integration.figma.FigmaClient
import com.synder.cruise.integration.unguardedHttp
import com.synder.cruise.sources.canonicalSourceSettings
import org.mockito.Mockito

/**
 * A design reader for tests that are not about designs: real, over a Figma client with no token.
 *
 * A mocked reader would hand back null where the context builder expects a result and NPE before the
 * test's own assertion; an unconfigured real one answers "no token configured", reads nothing and calls
 * nowhere — which is what every one of these tests means by "no Figma in play".
 */
internal fun noFigma(): FigmaDesignReader {
    val sources = canonicalSourceSettings()
    return FigmaDesignReader(
        FigmaClient(Mockito.mock(CredentialResolver::class.java), ObjectMapper(), unguardedHttp(), sources),
        Mockito.mock(JiraImageStore::class.java),
        sources,
    )
}
