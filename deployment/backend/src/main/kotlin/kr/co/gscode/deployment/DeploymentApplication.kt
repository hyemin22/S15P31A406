package kr.co.gscode.deployment

import org.springframework.boot.autoconfigure.SpringBootApplication
import org.springframework.boot.runApplication

@SpringBootApplication
class DeploymentApplication

fun main(args: Array<String>) {
    runApplication<DeploymentApplication>(*args)
}
