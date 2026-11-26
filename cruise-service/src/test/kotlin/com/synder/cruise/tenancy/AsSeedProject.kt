package com.synder.cruise.tenancy

import java.lang.reflect.Method
import org.junit.jupiter.api.extension.ExtensionContext
import org.junit.jupiter.api.extension.InvocationInterceptor
import org.junit.jupiter.api.extension.ReflectiveInvocationContext

/**
 * Runs each test of a class, with its set-up and tear-down, as the seed project ([TestTenancy.SEED]) on the test's own
 * thread. For the integration tests written before organizations: they read and write the seed project's data, and need
 * to name it — as every path of the portal itself does. Work a test hands to a thread of its own carries no tenant from here: the test sets it.
 */
class AsSeedProject : InvocationInterceptor {
    override fun interceptBeforeEachMethod(
        invocation: InvocationInterceptor.Invocation<Void?>,
        invocationContext: ReflectiveInvocationContext<Method>,
        extensionContext: ExtensionContext,
    ) = asSeed(invocation)

    override fun interceptTestMethod(
        invocation: InvocationInterceptor.Invocation<Void?>,
        invocationContext: ReflectiveInvocationContext<Method>,
        extensionContext: ExtensionContext,
    ) = asSeed(invocation)

    override fun interceptAfterEachMethod(
        invocation: InvocationInterceptor.Invocation<Void?>,
        invocationContext: ReflectiveInvocationContext<Method>,
        extensionContext: ExtensionContext,
    ) = asSeed(invocation)

    private fun asSeed(invocation: InvocationInterceptor.Invocation<Void?>) {
        TenantContext.run(TestTenancy.SEED) { invocation.proceed() }
    }
}
