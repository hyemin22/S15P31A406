package kr.co.gscode.deployment.appdb.guard

import kr.co.gscode.deployment.appdb.IamAppDbCredentials
import kr.co.gscode.deployment.appdb.PgEndpoint
import kr.co.gscode.deployment.appdb.RdsTokenSigner
import kotlin.system.exitProcess

/**
 * 마이그레이션 Job의 본 컨테이너 `size-guard`가 실행하는 진입점입니다(ADR 0035 4·13절).
 * Flyway(initContainer `migrate`)가 끝난 뒤 같은 관리 계정으로 접속해 `public`의 모든 테이블에 크기 확인 트리거를 다시 붙입니다.
 * Spring을 띄우지 않고, 실패하면 종료 코드 1로 끝나 Job(PreSync 훅)이 실패합니다.
 *
 * 이미지는 배포 플랫폼 이미지(`gscode/deployment-backend`)이고 명령은 다음과 같습니다. 배포 정의 저장소의 `env.databaseServer.sizeGuard`에 넣습니다.
 * ```
 * command: ["java", "-cp", "/app/app.jar", "-Dloader.main=kr.co.gscode.deployment.appdb.guard.SizeGuardMainKt",
 *           "org.springframework.boot.loader.launch.PropertiesLauncher"]
 * ```
 *
 * 환경 변수(앱 차트가 넣음): `PGHOST`, `PGPORT`, `PGDATABASE`, `PGUSER`, `GSCODE_DB_AUTH`(`iam`|`password`).
 * 운영(`iam`)은 `PGSSLMODE=require`·`AWS_REGION`을 더 받고 Pod Identity로 IAM 토큰을 만듭니다. 로컬(`password`)은 `PGPASSWORD`를 받습니다.
 */
fun main() {
    exitProcess(runSizeGuard(System.getenv()) { println(it) })
}

/** 환경 변수로 접속해 트리거를 다시 붙입니다. 종료 코드를 돌려줍니다. 비밀번호·토큰은 출력하지 않습니다. */
fun runSizeGuard(
    env: Map<String, String>,
    signerFactory: (String) -> RdsTokenSigner = { IamAppDbCredentials.rdsSigner(it) },
    out: (String) -> Unit,
): Int {
    fun required(name: String): String = env[name]?.takeIf { it.isNotBlank() } ?: throw IllegalArgumentException("$name 환경 변수가 없습니다.")
    return try {
        val host = required("PGHOST")
        val port = env["PGPORT"]?.takeIf { it.isNotBlank() }?.toInt() ?: 5432
        val database = required("PGDATABASE")
        val user = required("PGUSER")
        val endpoint =
            when (val auth = required("GSCODE_DB_AUTH")) {
                "iam" -> {
                    val signer = signerFactory(required("AWS_REGION"))
                    PgEndpoint(host, port, database, user, signer.sign(host, port, user), env["PGSSLMODE"]?.ifBlank { null } ?: "require")
                }
                "password" -> PgEndpoint(host, port, database, user, required("PGPASSWORD"), env["PGSSLMODE"]?.ifBlank { null } ?: "prefer")
                else -> throw IllegalArgumentException("GSCODE_DB_AUTH는 iam 또는 password여야 합니다: $auth")
            }
        val count = endpoint.connect().use { SizeGuard.reattach(it) }
        out("gscode size-guard: $database 테이블 ${count}개에 크기 확인 트리거를 붙였습니다.")
        0
    } catch (e: Exception) {
        // SQLException 메시지에는 접속 정보가 들어갈 수 있지만 비밀번호·토큰은 들어가지 않습니다.
        out("gscode size-guard: 실패했습니다. ${e.javaClass.simpleName}: ${e.message}")
        1
    }
}
