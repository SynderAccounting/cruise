package com.synder.cruise.delivery.service

import com.synder.cruise.delivery.domain.DeliveryBugFix
import com.synder.cruise.delivery.domain.DeliveryTask
import java.lang.classfile.ClassFile
import java.lang.classfile.Opcode
import java.lang.classfile.instruction.FieldInstruction
import java.lang.classfile.instruction.InvokeInstruction
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import kotlin.io.path.extension
import kotlin.io.path.isDirectory
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/**
 * Nothing in the application writes a task's log or its activity time but [TaskLog].
 *
 * Both columns are mapped `updatable = false`, so a write made anywhere else lands on the entity and nowhere else: the
 * card never shows it, and nothing fails to say so. The scan reads the compiled classes rather than the sources because
 * the bytecode names the receiver's type — `fresh.logOutput = …` on a [DeliveryBugFix], which keeps a log of its own
 * the old way, is told apart from the same line on a [DeliveryTask] without guessing from variable names.
 */
class TaskLogWriterGuardTest {
    private val task = DeliveryTask::class.java.name.replace('.', '/')
    private val setters = setOf("setLogOutput", "setLastActivityAt")
    private val fields = setOf("logOutput", "lastActivityAt")

    @Test
    fun `only TaskLog sets a task's log or its activity time`() {
        val writers = writersIn(classesRoot())

        val allowed = TaskLog::class.java.name
        assertThat(writers.filterNot { it.substringBefore('#').let { owner -> owner == allowed || owner.startsWith("$allowed$") } })
            .describedAs("write DeliveryTask.logOutput and lastActivityAt through TaskLog, never directly")
            .isEmpty()
        // The scan has to be able to see a write at all: TaskLog's own are the proof.
        assertThat(writers).anyMatch { it.startsWith("$allowed#") }
    }

    /** Where the application's classes were compiled to — the directory this test's classpath loads them from. */
    private fun classesRoot(): Path {
        val root =
            Paths.get(
                DeliveryTask::class.java.protectionDomain.codeSource.location
                    .toURI(),
            )
        check(root.isDirectory()) { "expected the application's classes in a directory, found $root" }
        return root
    }

    /** Every method outside [DeliveryTask] that calls one of its [setters] or puts one of its [fields], as `Class#method`. */
    private fun writersIn(root: Path): List<String> =
        Files.walk(root).use { paths ->
            paths
                .filter { it.extension == "class" }
                .toList()
                .flatMap { path ->
                    val model = ClassFile.of().parse(Files.readAllBytes(path))
                    val owner = model.thisClass().asInternalName()
                    if (owner == task) return@flatMap emptyList()
                    model
                        .methods()
                        .filter { method ->
                            method.code().map { code -> code.any { writes(it) } }.orElse(false)
                        }.map { "${owner.replace('/', '.')}#${it.methodName().stringValue()}" }
                }
        }

    private fun writes(element: Any): Boolean =
        when (element) {
            is InvokeInstruction -> element.owner().asInternalName() == task && element.name().stringValue() in setters
            is FieldInstruction ->
                element.opcode() == Opcode.PUTFIELD && element.owner().asInternalName() == task && element.name().stringValue() in fields
            else -> false
        }
}
