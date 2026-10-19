package kr.co.gscode.deployment

import org.springframework.boot.autoconfigure.SpringBootApplication
import org.springframework.boot.context.properties.ConfigurationPropertiesScan
import org.springframework.boot.runApplication

@SpringBootApplication
@ConfigurationPropertiesScan
class DeploymentApplication

fun main(args: Array<String>) {
    runApplication<DeploymentApplication>(*args)
}
