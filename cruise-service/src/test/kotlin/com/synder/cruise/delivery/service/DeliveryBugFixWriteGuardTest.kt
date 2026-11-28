package com.synder.cruise.delivery.service

import com.synder.cruise.delivery.domain.DeliveryBugFix
import com.synder.cruise.delivery.repository.DeliveryBugFixPrRepository
import com.synder.cruise.delivery.repository.DeliveryBugFixRepository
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
 * Nothing in the application saves a bug fix or a fix pull request but [DeliveryBugFixWriter], and nothing sets a fix's log.
 *
 * A `save()` of a fix or a pull request loaded earlier is a merge: every field of that copy goes back over the row, and
 * whatever changed meanwhile — a status a session's end set, a merge the monitor recorded — is quietly undone. A log set on
 * the entity goes the same way, and takes every line written since with it; it is appended on the row
 * ([DeliveryBugFixRepository.appendLog]). The scan reads the compiled classes, as [DeliveryTaskSaveGuardTest] does: the
 * bytecode names the repository a `save` goes to and the class a setter belongs to, whatever the variables are called.
 */
class DeliveryBugFixWriteGuardTest {
    private val repositories = setOf(DeliveryBugFixRepository::class.java, DeliveryBugFixPrRepository::class.java).map { it.internalName() }
    private val saves = setOf("save", "saveAndFlush", "saveAll", "saveAllAndFlush")
    private val fix = DeliveryBugFix::class.java.internalName()

    @Test
    fun `only DeliveryBugFixWriter saves a bug fix or a fix pull request`() {
        val savers = callersIn(classesRoot()) { it.owner().asInternalName() in repositories && it.name().stringValue() in saves }

        val allowed = DeliveryBugFixWriter::class.java.name
        assertThat(savers.filterNot { it.substringBefore('#').let { owner -> owner == allowed || owner.startsWith("$allowed$") } })
            .describedAs("change a fix through DeliveryBugFixWriter.update or updatePr, and store a new one through create or createPr")
            .isEmpty()
        // The scan has to be able to see a save at all: the writer's own are the proof.
        assertThat(savers).anyMatch { it.startsWith("$allowed#") }
    }

    @Test
    fun `nothing sets a bug fix's log`() {
        val setters = callersIn(classesRoot()) { it.owner().asInternalName() == fix && it.name().stringValue() == "setLogOutput" }

        assertThat(setters)
            .describedAs("add to a fix's log through DeliveryBugFixRepository.appendLog")
            .isEmpty()
    }

    /** Where the application's classes were compiled to — the directory this test's classpath loads them from. */
    private fun classesRoot(): Path {
        val root =
            Paths.get(
                DeliveryBugFixRepository::class.java.protectionDomain.codeSource.location
                    .toURI(),
            )
        check(root.isDirectory()) { "expected the application's classes in a directory, found $root" }
        return root
    }

    /** Every method that makes a call [matching], as `Class#method`. */
    private fun callersIn(
        root: Path,
        matching: (InvokeInstruction) -> Boolean,
    ): List<String> =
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
                            method.code().map { code -> code.any { it is InvokeInstruction && matching(it) } }.orElse(false)
                        }.map { "${owner.replace('/', '.')}#${it.methodName().stringValue()}" }
                }
        }

    private fun Class<*>.internalName(): String = name.replace('.', '/')
}
