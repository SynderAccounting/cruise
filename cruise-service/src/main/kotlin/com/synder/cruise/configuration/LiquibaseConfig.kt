package com.synder.cruise.configuration

import javax.sql.DataSource
import liquibase.integration.spring.SpringLiquibase
import org.springframework.beans.factory.annotation.Value
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration

@Configuration
class LiquibaseConfig {
    @Bean
    fun liquibase(
        dataSource: DataSource,
        @Value("\${spring.liquibase.change-log}") changeLog: String,
    ): SpringLiquibase =
        SpringLiquibase().apply {
            this.dataSource = dataSource
            this.changeLog = changeLog
        }
}
