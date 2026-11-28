package com.synder.cruise.tenancy

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

class MissingTenantInspectorTest {
    @Test
    fun `a statement on a project's table with no tenant set is reported once per table and caller`() {
        val warnings = mutableListOf<String>()
        val inspector = MissingTenantInspector { warnings += it }

        repeat(2) { inspector.inspect("select t.id from delivery_tasks t where t.id=?") }
        inspector.inspect("select u.id from users u where u.email=?")
        TenantContext.run(TestTenancy.SEED) { inspector.inspect("select t.id from delivery_tasks t") }

        assertThat(warnings).hasSize(1)
        assertThat(warnings.single()).contains("delivery_tasks").contains("MissingTenantInspectorTest")
    }

    /** Nobody is a choice — a signed-in person in no organization — not a path someone forgot to give a tenant. */
    @Test
    fun `a statement run as nobody is not reported`() {
        val warnings = mutableListOf<String>()
        val inspector = MissingTenantInspector { warnings += it }

        TenantContext.runAsNobody { inspector.inspect("select t.id from delivery_tasks t where t.id=?") }

        assertThat(warnings).isEmpty()
    }

    @Test
    fun `a table whose name only contains a project table's name is not one`() {
        val warnings = mutableListOf<String>()

        MissingTenantInspector { warnings += it }.inspect("select x from delivery_tasks_report x")

        assertThat(warnings).isEmpty()
    }

    @Test
    fun `two callers on the same table are both reported, and each of them once`() {
        val warnings = mutableListOf<String>()
        val inspector = MissingTenantInspector { warnings += it }

        repeat(2) { fromTheTaskList(inspector) }
        repeat(2) { fromTheTaskCard(inspector) }

        assertThat(warnings).hasSize(2)
        assertThat(warnings[0]).contains("on delivery_tasks, from MissingTenantInspectorTest.fromTheTaskList <- ")
        assertThat(warnings[1]).contains("on delivery_tasks, from MissingTenantInspectorTest.fromTheTaskCard <- ")
    }

    @Test
    fun `the caller is the first three frames of the portal's code, innermost first`() {
        val warnings = mutableListOf<String>()

        outer(MissingTenantInspector { warnings += it })

        assertThat(warnings.single())
            .contains("from MissingTenantInspectorTest.inner <- MissingTenantInspectorTest.middle <- MissingTenantInspectorTest.outer — ")
    }

    @Test
    fun `the report says what became of the statement`() {
        val warnings = mutableListOf<String>()

        MissingTenantInspector { warnings += it }.inspect("select t.id from delivery_tasks t")

        assertThat(warnings.single()).endsWith("ran it as no project: reads see nothing, inserts fail")
    }

    private fun fromTheTaskList(inspector: MissingTenantInspector) = inspector.inspect("select t.id from delivery_tasks t")

    private fun fromTheTaskCard(inspector: MissingTenantInspector) = inspector.inspect("select t.id from delivery_tasks t where t.id=?")

    private fun outer(inspector: MissingTenantInspector) = middle(inspector)

    private fun middle(inspector: MissingTenantInspector) = inner(inspector)

    private fun inner(inspector: MissingTenantInspector) = inspector.inspect("select t.id from delivery_tasks t")
}
