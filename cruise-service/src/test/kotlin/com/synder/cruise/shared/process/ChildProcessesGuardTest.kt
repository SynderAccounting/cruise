package com.synder.cruise.shared.process

import java.lang.classfile.ClassFile
import java.lang.classfile.instruction.InvokeInstruction
import java.lang.classfile.instruction.NewObjectInstruction
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import kotlin.io.path.extension
import kotlin.io.path.isDirectory
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/**
 * Nothing in the application starts a process but [ChildProcesses].
 *
 * A `ProcessBuilder` of its own, or `Runtime.exec`, hands the child the portal's whole environment — the database
 * password, the JWT secret — which is what no process the portal starts may have. The compiled classes are read rather
 * than the sources: the bytecode names the class being built, whatever the source calls it.
 */
class ChildProcessesGuardTest {
    private val allowed = ChildProcesses::class.java.name

    @Test
    fun `only ChildProcesses builds a process`() {
        val builders = buildersIn(classesRoot())

        assertThat(builders.filterNot { it.substringBefore('#').let { owner -> owner == allowed || owner.startsWith("$allowed$") } })
            .describedAs("start processes through ChildProcesses.builder, never with a ProcessBuilder or Runtime.exec of their own")
            .isEmpty()
        // The scan has to be able to see one at all: ChildProcesses' own is the proof.
        assertThat(builders).anyMatch { it.startsWith("$allowed#") }
    }

    /** Where the application's classes were compiled to — the directory this test's classpath loads them from. */
    private fun classesRoot(): Path {
        val root =
            Paths.get(
                ChildProcesses::class.java.protectionDomain.codeSource.location
                    .toURI(),
            )
        check(root.isDirectory()) { "expected the application's classes in a directory, found $root" }
        return root
    }

    /** Every method that creates a ProcessBuilder or calls Runtime.exec, as `Class#method`. */
    private fun buildersIn(root: Path): List<String> =
        Files.walk(root).use { paths ->
            paths
                .filter { it.extension == "class" }
                .toList()
                .flatMap { path ->
                    val model = ClassFile.of().parse(Files.readAllBytes(path))
                    val owner = model.thisClass().asInternalName().replace('/', '.')
                    model
                        .methods()
                        .filter { method -> method.code().map { code -> code.any { builds(it) } }.orElse(false) }
                        .map { "$owner#${it.methodName().stringValue()}" }
                }
        }

    private fun builds(element: Any): Boolean =
        when (element) {
            is NewObjectInstruction -> element.className().asInternalName() == "java/lang/ProcessBuilder"
            is InvokeInstruction -> element.owner().asInternalName() == "java/lang/Runtime" && element.name().stringValue() == "exec"
            else -> false
        }
}
