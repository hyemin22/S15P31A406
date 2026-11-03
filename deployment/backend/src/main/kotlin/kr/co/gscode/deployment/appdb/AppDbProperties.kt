package kr.co.gscode.deployment.appdb

import org.springframework.boot.context.properties.ConfigurationProperties
import org.springframework.util.unit.DataSize
import java.time.Duration

/**
 * 앱 전용 DB 설정입니다([ADR 0035](docs/wiki/02-architecture/adr/0035-app-database-rds-iam-versioned-clone.md)).
 *
 * - [enabled]가 기능 플래그입니다. 기본은 꺼져 있고, 확인용 배포(S15P31A406-346)·공개 승인 전환(S15P31A406-347)이 켭니다.
 *   꺼져 있으면 [AppDatabaseService]의 모든 작업이 [AppDbDisabledException]을 던집니다.
 * - 운영은 [AppDbAuth.IAM](RDS IAM 토큰·Pod Identity·CloudWatch), 로컬 E2E는 [AppDbAuth.PASSWORD](역할 이름의 HMAC 비밀번호·kubectl Secret)입니다.
 */
@ConfigurationProperties("gscode.app-db")
data class AppDbProperties(
    val enabled: Boolean = false,
    val auth: AppDbAuth = AppDbAuth.IAM,
    /** 앱 DB를 두는 PostgreSQL(운영 RDS) 주소입니다. 플랫폼 DB와 같은 인스턴스입니다. */
    val host: String = "",
    val port: Int = 5432,
    /** RDS가 있는 리전입니다. IAM 토큰과 CloudWatch·EKS 호출에 씁니다. */
    val region: String = "us-east-2",
    /** DB 제공 계정이 `CREATE DATABASE`·`DROP DATABASE`·역할 관리를 할 때 접속하는 기본 DB입니다. */
    val maintenanceDatabase: String = "postgres",
    /**
     * 회사 데이터를 두는 공용 데이터 DB 이름입니다(같은 서버, [ADR 0040](docs/wiki/02-architecture/adr/0040-shared-data-database.md)).
     * 비우면 공용 데이터 기능이 꺼지고, 테이블명이 있는 공용 PostgreSQL 데이터 소스는 지금처럼 등록·심사만 됩니다.
     */
    val sharedDataDatabase: String = "",
    /** DB 제공 계정(`CREATEDB`, `CREATEROLE`, `pg_signal_backend`)입니다. 운영은 IAM 토큰으로만 로그인합니다. */
    val provisionerUser: String = "gscode_app_provisioner",
    /** 로컬 E2E: DB 제공 계정의 비밀번호입니다. 운영은 비웁니다. */
    val provisionerPassword: String = "",
    /** 로컬 E2E: 앱 역할 비밀번호를 만드는 키입니다(`APP_DB_LOCAL_PASSWORD_KEY`). 비밀번호는 역할 이름의 HMAC이라 저장하지 않습니다. */
    val localPasswordKey: String = "",
    /** 운영: CloudWatch `FreeStorageSpace`를 읽을 RDS 인스턴스 이름(`DBInstanceIdentifier`)입니다. */
    val rdsInstanceId: String = "",
    /** 운영: 앱 pod의 Pod Identity 연결을 만들 EKS 클러스터 이름입니다. */
    val eksCluster: String = "",
    /** 운영: 연결에 넘기는 공용 역할 ARN(Terraform 출력 `app_db_connect_role_arn`)입니다. */
    val connectRoleArn: String = "",
    /** 로컬 E2E: Secret `app-db-<env>`를 쓸 Kubernetes 컨텍스트(예: `docker-desktop`)입니다. 비우면 Secret을 쓰지 않습니다. */
    val kubeContext: String = "",
    val kubectl: String = "kubectl",
    /** PostgreSQL 16 클라이언트 도구(`pg_dump`, `pg_restore`)가 있는 폴더입니다. 비우면 PATH에서 찾습니다. */
    val pgBin: String = "",
    /** 복제(`pg_dump | pg_restore`)·백업·복원 한 번의 제한 시간입니다(ADR 5절, 복제 10분). */
    val toolTimeout: Duration = Duration.ofMinutes(10),
    /** 쓰기 잠금 때 이미 시작한 쓰기 트랜잭션을 기다리는 시간입니다. 넘으면 그 세션을 끊습니다(ADR 5절). */
    val writeDrainTimeout: Duration = Duration.ofSeconds(10),
    val backup: Backup = Backup(),
    val capacity: Capacity = Capacity(),
) {
    /** 이전 공개 DB 백업을 두는 운영 관리 버킷입니다(`backup/{앱 ID}/db/{DB 이름}.dump`). 로컬은 SeaweedFS 주소와 키를 넣습니다. */
    data class Backup(
        val bucket: String = "",
        val endpoint: String = "",
        val accessKey: String = "",
        val secretKey: String = "",
        val kmsKeyId: String = "",
    )

    /** 용량 관리(ADR 13절)입니다. 새 앱 DB는 DB마다 [perDatabase]를 예약한 것으로 셉니다. */
    data class Capacity(
        /** DB 하나의 한도이자 예약 크기입니다. 크기 확인 함수(`gscode_guard.check_size`)에 숫자로 들어갑니다. */
        val perDatabase: DataSize = DataSize.ofMegabytes(500),
        /** 앱 DB 몫입니다. `perDatabase`로 나눈 값이 앱 DB 최대 개수(40)입니다. */
        val appShare: DataSize = DataSize.ofGigabytes(20),
        /** 실제 남은 공간(`FreeStorageSpace`)에서 새 DB 몫을 빼고도 남아야 하는 플랫폼 예약입니다. */
        val platformReserve: DataSize = DataSize.ofGigabytes(10),
    ) {
        val maxDatabases: Long get() = appShare.toBytes() / perDatabase.toBytes()
    }
}

/** 앱 DB 접속 방식입니다. */
enum class AppDbAuth {
    /** 운영: RDS IAM 토큰(15분), SSL 필수. 앱 역할에 `rds_iam`을 주고 pod는 Pod Identity로 접속합니다. */
    IAM,

    /** 로컬 E2E: 역할을 `WITH PASSWORD`로 만들고 앱 Namespace에 Secret `app-db-<env>`를 둡니다. */
    PASSWORD,
}
