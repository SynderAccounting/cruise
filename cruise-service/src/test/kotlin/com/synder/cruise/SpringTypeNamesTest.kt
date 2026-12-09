package com.synder.cruise

import kotlin.reflect.KClass
import kotlin.reflect.KParameter
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.AnnotatedBeanDefinition
import org.springframework.context.annotation.ClassPathScanningCandidateComponentProvider
import org.springframework.core.type.filter.AnnotationTypeFilter
import org.springframework.core.type.filter.AssignableTypeFilter
import org.springframework.core.type.filter.TypeFilter
import org.springframework.data.repository.Repository
import org.springframework.stereotype.Component
import org.springframework.stereotype.Controller
import org.springframework.stereotype.Service

/**
 * A reader finds a class by its name and its kind by its package: a service ends in `Service` and lives in a feature's
 * `service` package, a controller ends in `Controller` in its `controller` package, a Spring Data repository ends in
 * `Repository` in its `repository` package — and a bean names a service it is given after the service's type
 * (`notifierService: NotifierService`), unless it is given two of one type.
 */
class SpringTypeNamesTest {
    @Test
    fun `a service ends in Service and lives in a service package`() {
        assertThat(misplaced(AnnotationTypeFilter(Service::class.java), "Service")).isEmpty()
    }

    @Test
    fun `a controller ends in Controller and lives in a controller package`() {
        assertThat(misplaced(AnnotationTypeFilter(Controller::class.java), "Controller")).isEmpty()
    }

    @Test
    fun `a repository ends in Repository and lives in a repository package`() {
        assertThat(misplaced(AssignableTypeFilter(Repository::class.java), "Repository")).isEmpty()
    }

    @Test
    fun `a bean names each service it is given after the service's type`() {
        val misnamed =
            typesOf(AnnotationTypeFilter(Component::class.java)).flatMap { type ->
                type.kotlin.constructors.flatMap { constructor ->
                    constructor.parameters
                        .mapNotNull { parameter -> parameter.service()?.let { it to parameter } }
                        .groupBy({ it.first }, { it.second })
                        .filterValues { it.size == 1 }
                        .mapNotNull { (service, given) ->
                            val name = service.simpleName.replaceFirstChar(Char::lowercaseChar)
                            given.single().takeIf { it.name != name }?.let { "${type.simpleName}(${it.name}: ${service.simpleName})" }
                        }
                }
            }
        assertThat(misnamed).isEmpty()
    }

    /** The types [filter] finds whose name does not end in [kind], or whose package is not named after it. */
    private fun misplaced(
        filter: TypeFilter,
        kind: String,
    ): List<String> =
        typesOf(filter)
            .filterNot { it.simpleName.endsWith(kind) && it.packageName.substringAfterLast('.') == kind.lowercase() }
            .map { it.name }

    /** The application's own types [filter] finds — interfaces too, as a repository is one; the tests' types are not read. */
    private fun typesOf(filter: TypeFilter): List<Class<*>> {
        val application = CruisePortalApplication::class.java.protectionDomain.codeSource.location
        return object : ClassPathScanningCandidateComponentProvider(false) {
            override fun isCandidateComponent(beanDefinition: AnnotatedBeanDefinition) = true
        }.apply { addIncludeFilter(filter) }
            .findCandidateComponents("com.synder.cruise")
            .map { Class.forName(it.beanClassName, false, javaClass.classLoader) }
            .filter { it.protectionDomain.codeSource?.location == application }
    }

    /** The service this parameter is given, if it is one. */
    private fun KParameter.service(): Class<*>? = (type.classifier as? KClass<*>)?.java?.takeIf { it.isAnnotationPresent(Service::class.java) }
}
