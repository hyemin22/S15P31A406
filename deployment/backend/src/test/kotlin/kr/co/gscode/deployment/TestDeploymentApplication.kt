package kr.co.gscode.deployment

import org.springframework.boot.fromApplication
import org.springframework.boot.with

fun main(args: Array<String>) {
    fromApplication<DeploymentApplication>().with(TestcontainersConfiguration::class).run(*args)
}
