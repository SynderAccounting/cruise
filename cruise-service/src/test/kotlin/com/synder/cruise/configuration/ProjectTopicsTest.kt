package com.synder.cruise.configuration

import java.util.UUID
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

class ProjectTopicsTest {
    private val project = UUID.randomUUID()
    private val task = UUID.randomUUID()
    private val chat = UUID.randomUUID()

    @Test
    fun `the server's topics name their project, and read back to it`() {
        assertThat(ProjectTopics.parse(ProjectTopics.taskLog(project, task.toString()))).isEqualTo(ProjectTopic(project, chatId = null))
        assertThat(ProjectTopics.parse(ProjectTopics.repoInit(project))).isEqualTo(ProjectTopic(project, chatId = null))
        assertThat(ProjectTopics.parse(ProjectTopics.chat(project, chat.toString()))).isEqualTo(ProjectTopic(project, chatId = chat))
    }

    @Test
    fun `any other spelling is no topic of the server's`() {
        listOf(
            "/topic/delivery/$task/log",
            "/topic/project/$project",
            "/topic/project/$project/",
            "/topic/project/$project/chat/",
            "/topic/project/$project/chat/not-a-chat",
            "/topic/project/$project/chat/${chat.toString().uppercase()}",
            "/topic/project/$project/chat/$chat/more",
            "/topic/project/${project.toString().uppercase()}/delivery/repo-init",
            "/topic/project/$project/delivery/repo-init/",
            "/topic/project/$project/delivery/$task",
            "/topic/project/$project/delivery/${task.toString().uppercase()}/log",
        ).forEach { assertThat(ProjectTopics.parse(it)).describedAs(it).isNull() }
    }

    /** A key names a project over HTTP; a topic names it by its id alone, the one spelling its access is checked by. */
    @Test
    fun `a topic naming its project by key is no topic of the server's`() {
        assertThat(ProjectTopics.parse("/topic/project/web/delivery/repo-init")).isNull()
    }
}
