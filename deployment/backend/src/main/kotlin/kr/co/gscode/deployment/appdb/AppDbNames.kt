package kr.co.gscode.deployment.appdb

/** 앱 DB의 환경입니다. 플랫폼 DB의 `app_env`(`DEV`, `PROD`)와 같고, 역할·ServiceAccount 이름에는 [code]를 씁니다. */
enum class AppDbEnv(
    val code: String,
) {
    /** 확인용 pod가 쓰는 테스트 DB입니다. */
    DEV("dev"),

    /** 공개 pod가 쓰는 공개 DB입니다. */
    PROD("prod"),
}

/** 앱 로그인 계정 종류입니다. 플랫폼 DB의 `app_db_account`(`RW`, `ADMIN`)와 같습니다. */
enum class AppDbAccount(
    val code: String,
) {
    /** 제한 계정: `SELECT` + 쓰기 묶음(DML만). 앱 pod와 담당자 SQL 콘솔이 씁니다. */
    RW("rw"),

    /** 관리 계정: 그 앱 DB의 객체 소유자. 마이그레이션 Job·관리자 SQL 콘솔·복제·백업이 씁니다. */
    ADMIN("admin"),
}

/**
 * 앱 DB의 이름 규칙입니다(ADR 0035 1·2·3절).
 *
 * - 역할 `app-<앱 ID>.<env>-<rw|admin>`은 Namespace `app-<앱 ID>`와 ServiceAccount `<env>-<rw|admin>`을 점으로 이은 것입니다.
 *   공용 IAM 역할의 정책이 Pod Identity 세션 태그로 같은 이름의 DB 사용자에만 `rds-db:connect`를 허용합니다.
 * - 쓰기 묶음 `app-<앱 ID>.<env>-write`는 로그인하지 않고, 쓰기 잠금 때 제한 계정에서 뺍니다.
 * - DB 이름은 `app_database.name`(`app_<앱 ID>_<앱 DB ID>`)입니다.
 */
object AppDbNames {
    private val DATABASE_NAME = Regex("^app_[1-9][0-9]*_[1-9][0-9]*$")

    fun namespace(appId: Long): String = "app-${requireAppId(appId)}"

    fun serviceAccount(
        env: AppDbEnv,
        account: AppDbAccount,
    ): String = "${env.code}-${account.code}"

    fun role(
        appId: Long,
        env: AppDbEnv,
        account: AppDbAccount,
    ): String = "${namespace(appId)}.${serviceAccount(env, account)}"

    fun writeRole(
        appId: Long,
        env: AppDbEnv,
    ): String = "${namespace(appId)}.${env.code}-write"

    /** 앱 하나의 역할 여섯 개입니다(로그인 넷, 쓰기 묶음 둘). */
    fun allRoles(appId: Long): List<String> =
        AppDbEnv.entries.flatMap { env ->
            AppDbAccount.entries.map { role(appId, env, it) } + writeRole(appId, env)
        }

    /** 앱 Namespace에 라우팅 차트가 만드는 ServiceAccount 넷입니다. */
    val serviceAccounts: List<String> =
        AppDbEnv.entries.flatMap { env -> AppDbAccount.entries.map { serviceAccount(env, it) } }

    fun requireDatabaseName(name: String): String {
        require(DATABASE_NAME.matches(name)) { "앱 DB 이름이 아닙니다: $name" }
        return name
    }

    /** SQL 식별자로 감쌉니다. 이름은 위 규칙으로만 만들지만 큰따옴표도 이스케이프합니다. */
    fun quote(identifier: String): String = "\"" + identifier.replace("\"", "\"\"") + "\""

    private fun requireAppId(appId: Long): Long {
        require(appId > 0) { "앱 ID가 올바르지 않습니다: $appId" }
        return appId
    }
}
