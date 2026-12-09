package com.synder.cruise.tenancy

import jakarta.persistence.EntityManagerFactory
import jakarta.persistence.Table
import java.lang.reflect.Field
import javax.sql.DataSource
import org.assertj.core.api.Assertions.assertThat
import org.hibernate.annotations.TenantId
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.test.context.ActiveProfiles

/**
 * The three places that list a project's tables must agree: the entities Hibernate keeps to a project (`@TenantId`),
 * [MissingTenantInspector.TABLES], and the schema's `project_id` columns. A table added to one of them alone fails here.
 * Shares TenantIsolationIntegrationTest's application context.
 */
@SpringBootTest(properties = ["spring.quartz.auto-startup=false"])
@ActiveProfiles("test")
@Tag("integration")
class ProjectTablesIntegrationTest {
    @Autowired lateinit var entityManagerFactory: EntityManagerFactory

    @Autowired lateinit var dataSource: DataSource

    @Test
    fun `the entities under a project, the inspector's list and the schema's project_id columns name the same tables`() {
        val entities =
            entityManagerFactory.metamodel.entities
                .map { it.javaType }
                .filter { type -> generateSequence<Class<*>>(type) { it.superclass }.any { it.declaredFields.any(::isTenantId) } }
                .map { type -> requireNotNull(type.getAnnotation(Table::class.java)) { "${type.name} names no table" }.name }
                .toSet()
        val withProjectColumn =
            JdbcTemplate(dataSource)
                .queryForList(
                    "SELECT table_name FROM information_schema.columns WHERE column_name = 'project_id' AND table_schema = current_schema()",
                    String::class.java,
                ).filterNotNull()
                .toSet()

        assertThat(entities).hasSize(30)
        assertThat(MissingTenantInspector.TABLES).doesNotHaveDuplicates()
        assertThat(MissingTenantInspector.TABLES.toSet()).isEqualTo(entities)
        assertThat(withProjectColumn).containsAll(NOT_A_PROJECTS_DATA)
        assertThat(withProjectColumn - NOT_A_PROJECTS_DATA).isEqualTo(entities)
    }

    private fun isTenantId(field: Field) = field.isAnnotationPresent(TenantId::class.java)

    companion object {
        /**
         * Tables with a project_id that are not a project's own data: a setting or an audit entry may be the platform's or
         * an organization's (project_id empty), a project membership is a person's place in a project, and a pause of a
         * Claude subscription is the organization's, read by its token across the organization's projects. A
         * project an invitation gives is the invitation's, the organization's: read by its addressee in no project.
         * A prompt template is the organization's or one of its projects': every read names the organization.
         * A project's counter of task keys has no entity: TaskKeys takes the next number with one statement
         * that names the project itself. A person's GitHub token for a project is the person's: read by person and
         * project, whatever project a request runs in. A project's skills per phase have no entity either: every statement
         * names the project, or the organization whose skills page lists them across its projects. The projects a collection
         * of skills is for are the collection's, the organization's: every statement names the collection or the organization.
         */
        private val NOT_A_PROJECTS_DATA =
            setOf(
                "settings",
                "audit_logs",
                "project_members",
                "claude_credit_pauses",
                "org_invitation_projects",
                "prompt_templates",
                "task_key_sequences",
                "user_project_tokens",
                "project_phase_skills",
                "skill_collection_projects",
            )
    }
}
