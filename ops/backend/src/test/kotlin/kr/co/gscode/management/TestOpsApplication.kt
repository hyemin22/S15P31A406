package kr.co.gscode.management

import org.springframework.boot.fromApplication
import org.springframework.boot.with

// 매번 새 Testcontainers PostgreSQL로 앱을 띄웁니다 (데이터 유지 안 됨): ./gradlew bootTestRun
fun main(args: Array<String>) {
    fromApplication<OpsApplication>().with(TestcontainersConfiguration::class).run(*args)
}
