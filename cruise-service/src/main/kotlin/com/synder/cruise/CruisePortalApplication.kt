package com.synder.cruise

import com.synder.cruise.shared.process.ProcessHardening
import java.util.TimeZone
import org.springframework.boot.autoconfigure.SpringBootApplication
import org.springframework.boot.runApplication
import org.springframework.data.jpa.repository.config.EnableJpaAuditing
import org.springframework.scheduling.annotation.EnableAsync
import org.springframework.transaction.annotation.EnableTransactionManagement

@SpringBootApplication
@EnableJpaAuditing
@EnableAsync
@EnableTransactionManagement
class CruisePortalApplication

fun main(args: Array<String>) {
    TimeZone.setDefault(TimeZone.getTimeZone("UTC"))
    runApplication<CruisePortalApplication>(*args) {
        // Here and nowhere else, so no test JVM runs it (see ProcessHardening).
        addListeners(ProcessHardening())
    }
}
