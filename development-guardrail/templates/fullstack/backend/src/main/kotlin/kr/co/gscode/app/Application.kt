package kr.co.gscode.app

import kr.co.gscode.app.global.db.MigrateOnly
import org.springframework.boot.autoconfigure.SpringBootApplication
import org.springframework.boot.runApplication
import kotlin.system.exitProcess

@SpringBootApplication
class Application

fun main(args: Array<String>) {
    // 배포 플랫폼의 마이그레이션 Job은 웹 서버 없이 Flyway만 돌리고 끝냅니다(ADR 0035 4).
    if (MigrateOnly.requested()) exitProcess(MigrateOnly.run(args))
    runApplication<Application>(*args)
}
