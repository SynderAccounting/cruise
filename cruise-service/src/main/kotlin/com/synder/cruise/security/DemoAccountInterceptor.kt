package com.synder.cruise.security

import com.synder.cruise.security.domain.DemoAccount
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import mu.KotlinLogging
import org.springframework.stereotype.Component
import org.springframework.web.servlet.HandlerInterceptor

private val logger = KotlinLogging.logger {}

/**
 * Turns a demo account's write away from what it may only look at ([DemoAccount]) before the handler runs, whatever roles it
 * holds beside the demo one: a 403 ([DemoAccountRefusal]) with the reason the pages show next to the controls it cannot use.
 */
@Component
class DemoAccountInterceptor : HandlerInterceptor {
    override fun preHandle(
        request: HttpServletRequest,
        response: HttpServletResponse,
        handler: Any,
    ): Boolean {
        if (Caller.isDemo() && DemoAccount.refuses(request.method, request.requestURI.removePrefix(request.contextPath))) {
            logger.info { "Refused the demo account ${Caller.email()}: ${request.method} ${request.requestURI}" }
            throw DemoAccountRefusal()
        }
        return true
    }
}
