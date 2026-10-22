package kr.co.gscode.management

import org.springframework.boot.autoconfigure.SpringBootApplication
import org.springframework.boot.context.properties.ConfigurationPropertiesScan
import org.springframework.boot.runApplication

@SpringBootApplication
@ConfigurationPropertiesScan
class OpsApplication

fun main(args: Array<String>) {
    runApplication<OpsApplication>(*args)
}
