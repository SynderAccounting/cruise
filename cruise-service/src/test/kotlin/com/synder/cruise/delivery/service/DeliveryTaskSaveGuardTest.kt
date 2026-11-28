package com.synder.cruise.delivery.service

import com.synder.cruise.delivery.repository.DeliveryTaskRepository
import java.lang.classfile.ClassFile
import java.lang.classfile.instruction.InvokeInstruction
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import kotlin.io.path.extension
import kotlin.io.path.isDirectory
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/**
 * Nothing in the application saves a task but [DeliveryTaskWriter].
 *
 * A `save()` of a task loaded earlier is a merge: every field of that copy goes back over the row, and whatever changed
 * meanwhile — a status a person set, a pull request the monitor read, a verdict an agent recorded — is quietly undone.
 * [DeliveryTaskWriter.update] changes the task as it is now, and [DeliveryTaskWriter.create] stores a new one. The scan
 * reads the compiled classes, as [TaskLogWriterGuardTest] does: the bytecode names the repository a `save` goes to,
 * whatever the variable holding it is called.
 */
class DeliveryTaskSaveGuardTest {
    private val repository = DeliveryTaskRepository::class.java.name.replace('.', '/')
    private val saves = setOf("save", "saveAndFlush", "saveAll", "saveAllAndFlush")

    @Test
    fun `only DeliveryTaskWriter saves a task`() {
        val savers = saversIn(classesRoot())

        val allowed = DeliveryTaskWriter::class.java.name
        assertThat(savers.filterNot { it.substringBefore('#').let { owner -> owner == allowed || owner.startsWith("$allowed$") } })
            .describedAs("change a task through DeliveryTaskWriter.update and store a new one through DeliveryTaskWriter.create")
            .isEmpty()
        // The scan has to be able to see a save at all: the writer's own is the proof.
        assertThat(savers).anyMatch { it.startsWith("$allowed#") }
    }

    /** Where the application's classes were compiled to — the directory this test's classpath loads them from. */
    private fun classesRoot(): Path {
        val root =
            Paths.get(
                DeliveryTaskRepository::class.java.protectionDomain.codeSource.location
                    .toURI(),
            )
        check(root.isDirectory()) { "expected the application's classes in a directory, found $root" }
        return root
    }

    /** Every method that calls one of the repository's [saves], as `Class#method`. */
    private fun saversIn(root: Path): List<String> =
        Files.walk(root).use { paths ->
            paths
                .filter { it.extension == "class" }
                .toList()
                .flatMap { path ->
                    val model = ClassFile.of().parse(Files.readAllBytes(path))
                    val owner = model.thisClass().asInternalName()
                    model
                        .methods()
                        .filter { method ->
                            method.code().map { code -> code.any { saves(it) } }.orElse(false)
                        }.map { "${owner.replace('/', '.')}#${it.methodName().stringValue()}" }
                }
        }

    private fun saves(element: Any): Boolean =
        element is InvokeInstruction && element.owner().asInternalName() == repository && element.name().stringValue() in saves
}
