package com.synder.cruise.tenancy

import com.synder.cruise.delivery.execution.PhaseExecutionStartupSweep
import com.synder.cruise.delivery.service.ChatStartupReconciler
import com.synder.cruise.delivery.service.DeliveryQaBugfixService
import com.synder.cruise.delivery.service.DeliveryStartupReconciler
import com.synder.cruise.delivery.service.WorkspaceJanitor
import com.synder.cruise.sources.collector.service.SourceCollectorService
import java.util.UUID
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.mockito.ArgumentCaptor
import org.mockito.Mockito.doAnswer
import org.mockito.Mockito.mock
import org.mockito.Mockito.times
import org.mockito.Mockito.verify
import org.springframework.boot.context.event.ApplicationReadyEvent
import org.springframework.context.event.EventListener
import org.springframework.core.annotation.Order

class TenantStartupTest {
    private val acme = Tenant(UUID.randomUUID(), UUID.randomUUID(), "acme")
    private val globex = Tenant(UUID.randomUUID(), UUID.randomUUID(), "globex")
    private val seen = mutableListOf<Pair<String, Tenant?>>()

    private fun <T> recording(
        name: String,
        type: Class<T>,
        call: (T) -> Unit,
    ): T =
        mock(type).also { target ->
            doAnswer {
                seen += name to TenantContext.get()
                null
            }.`when`(target).let(call)
        }

    @Test
    fun `every startup pass runs once per active project, as that project, off one shared listing`() {
        var listCalls = 0
        val startup =
            TenantStartup(
                Tenancy(
                    {
                        listCalls++
                        listOf(acme, globex)
                    },
                    { null },
                ),
                recording("janitor", WorkspaceJanitor::class.java) { it.onStartup() },
                recording("sweep", PhaseExecutionStartupSweep::class.java) { it.sweepOrphanedExecutions() },
                recording("reconcile", DeliveryStartupReconciler::class.java) { it.reconcileOnStartup() },
                recording("bug fixes", DeliveryQaBugfixService::class.java) { it.reconcileOnStartup() },
                recording("sources", SourceCollectorService::class.java) { it.recover() },
                recording("chat turns", ChatStartupReconciler::class.java) { it.reconcileOnStartup() },
            )

        startup.cleanWorkspaces()
        startup.failCutOffChatTurns()
        startup.abandonOrphanedRuns()
        startup.reconcileTasks()
        startup.reconcileBugFixes()
        startup.recoverSources()

        assertThat(seen).containsExactly(
            "janitor" to acme,
            "janitor" to globex,
            "chat turns" to acme,
            "chat turns" to globex,
            "sweep" to acme,
            "sweep" to globex,
            "reconcile" to acme,
            "reconcile" to globex,
            "bug fixes" to acme,
            "bug fixes" to globex,
            "sources" to acme,
            "sources" to globex,
        )
        // The whole startup lists the live projects once — the six passes above share that one list, not six of their own.
        assertThat(listCalls).isEqualTo(1)
    }

    @Test
    fun `the six startup passes are the portal's only ApplicationReadyEvent listeners, wired in that order`() {
        val passesInOrder =
            listOf("cleanWorkspaces", "failCutOffChatTurns", "abandonOrphanedRuns", "reconcileTasks", "reconcileBugFixes", "recoverSources")

        val orders =
            passesInOrder.map { name ->
                val method = TenantStartup::class.java.getDeclaredMethod(name)
                val eventListener = method.getAnnotation(EventListener::class.java)
                assertThat(eventListener).describedAs("%s carries @EventListener", name).isNotNull()
                assertThat(eventListener.value.toList()).describedAs("%s's @EventListener value", name).containsExactly(
                    ApplicationReadyEvent::class,
                )
                val order = method.getAnnotation(Order::class.java)
                assertThat(order).describedAs("%s carries @Order", name).isNotNull()
                order.value
            }
        assertThat(orders).containsExactly(1, 3, 5, 10, 20, 30)

        listOf(
            WorkspaceJanitor::class.java.getDeclaredMethod("onStartup"),
            ChatStartupReconciler::class.java.getDeclaredMethod("reconcileOnStartup"),
            PhaseExecutionStartupSweep::class.java.getDeclaredMethod("sweepOrphanedExecutions"),
            DeliveryStartupReconciler::class.java.getDeclaredMethod("reconcileOnStartup"),
            DeliveryQaBugfixService::class.java.getDeclaredMethod("reconcileOnStartup"),
            SourceCollectorService::class.java.getDeclaredMethod("recover"),
        ).forEach { method ->
            assertThat(method.getAnnotation(EventListener::class.java))
                .describedAs("%s.%s carries no @EventListener", method.declaringClass.simpleName, method.name)
                .isNull()
        }
    }

    @Test
    fun `a failure to list the live projects is not caught here — it fails the start, as it always did`() {
        val startup =
            TenantStartup(
                Tenancy({ error("the project repository is down") }, { null }),
                mock(WorkspaceJanitor::class.java),
                mock(PhaseExecutionStartupSweep::class.java),
                mock(DeliveryStartupReconciler::class.java),
                mock(DeliveryQaBugfixService::class.java),
                mock(SourceCollectorService::class.java),
                mock(ChatStartupReconciler::class.java),
            )

        assertThatThrownBy { startup.cleanWorkspaces() }.hasMessage("the project repository is down")
    }

    @Test
    fun `the sources pass registers its hourly sweep once, and running it covers both projects`() {
        val sweptAs = mutableListOf<Tenant?>()
        val sources = mock(SourceCollectorService::class.java)
        doAnswer {
            sweptAs += TenantContext.get()
            null
        }.`when`(sources).sweepQuietly()
        val startup =
            TenantStartup(
                Tenancy({ listOf(acme, globex) }, { null }),
                mock(WorkspaceJanitor::class.java),
                mock(PhaseExecutionStartupSweep::class.java),
                mock(DeliveryStartupReconciler::class.java),
                mock(DeliveryQaBugfixService::class.java),
                sources,
                mock(ChatStartupReconciler::class.java),
            )

        startup.recoverSources()

        // Mockito hands capture() a null placeholder, which a committed non-null `() -> Unit` would refuse (the Kotlin
        // parameter is non-null) — so the captor's type parameter stays nullable, and `?: {}` is the real call's argument.
        @Suppress("UNCHECKED_CAST")
        val captor = ArgumentCaptor.forClass(Function0::class.java) as ArgumentCaptor<(() -> Unit)?>
        verify(sources, times(1)).sweepEvery(captor.capture() ?: {})
        captor.value?.invoke()

        assertThat(sweptAs).containsExactly(acme, globex)
    }
}
