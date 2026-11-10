package kr.co.gscode.deployment.manifest

import kr.co.gscode.deployment.appenv.AppEnvRelease
import kr.co.gscode.deployment.deploy.domain.pipelineJobName
import kr.co.gscode.deployment.project.domain.App
import kr.co.gscode.deployment.project.domain.AppType
import java.security.MessageDigest

/*
 * 배포 정의 저장소의 앱 파일입니다. 형식은 저장소 README와 차트(charts/gscode-app, charts/gscode-routing)의 values와 같고,
 * 로컬 샘플 스크립트(infra/k8s/local/publish-sample.sh)도 같은 모양으로 씁니다.
 * 플랫폼이 정한 단순한 YAML(최상위 키와 두 칸 들여쓴 하위 키, 따옴표 없는 값)이라 YAML 라이브러리 없이 읽고 씁니다.
 */

/** 앱 하나의 파일 위치와 Argo CD Application 이름입니다. 디렉터리 이름은 Jenkins 앱 Job과 같은 `<도메인>-<프로젝트 ID>`입니다. */
class AppDirectory(
    app: App,
) {
    val name: String = app.pipelineJobName
    val namespace: String = "app-${checkNotNull(app.id)}"
    val path: String = "apps/$name"
    val appFile: String = "$path/app.yaml"
    val routingFile: String = "$path/routing.yaml"
    val releasesPath: String = "$path/releases"

    fun releaseFile(release: String) = "$releasesPath/$release/values.yaml"

    /** [path]가 release의 값 파일([releaseFile])이면 그 release 이름이고, 아니면 null입니다. */
    fun releaseOf(path: String): String? =
        path
            .removePrefix("$releasesPath/")
            .takeIf { it != path }
            ?.removeSuffix("/values.yaml")
            ?.takeIf { it.isNotEmpty() && '/' !in it && path == releaseFile(it) }

    /** ApplicationSet(gscode-releases)이 만드는 이름 `<앱>-r<배포 ID sha256 앞 10자>`와 같아야 합니다. */
    fun releaseApplication(release: String) = "$name-r${sha256Hex(release).take(10)}"

    val routingApplication: String = "$name-routing"

    /** 정적 앱의 S3 경로(`/<앱>/sha256-<digest>`)입니다. 정적 게이트웨이가 이 아래 파일을 제공합니다. */
    fun staticRoot(artifact: Artifact) = "/$name/sha256-${artifact.digestHex}"

    private fun sha256Hex(value: String): String =
        MessageDigest
            .getInstance("SHA-256")
            .digest(value.toByteArray())
            .joinToString("") { "%02x".format(it) }

    companion object {
        /** release·주소 Application 이름(`<도메인>-<프로젝트 ID>-r<해시 10자>`, `<도메인>-<프로젝트 ID>-routing`)입니다. 도메인에도 숫자와 하이픈이 들어갈 수 있습니다. */
        private val APPLICATION_NAME = Regex("^[a-z0-9-]+-([1-9][0-9]{0,18})-(?:r[0-9a-f]{10}|routing)$")

        /** 사용자 앱 Application 이름에서 프로젝트 ID를 꺼냅니다. 형식이 다르면(플랫폼 Application 등) null입니다. */
        fun projectIdOf(applicationName: String): Long? =
            APPLICATION_NAME
                .matchEntire(applicationName)
                ?.groupValues
                ?.get(1)
                ?.toLongOrNull()
    }
}

/** digest로 고정한 산출물 참조(`<저장소>@sha256:<64자>`)입니다. 컨테이너 앱은 이미지, 정적 앱은 OCI 아티팩트입니다. */
data class Artifact(
    val reference: String,
    val digestHex: String,
) {
    companion object {
        private val FORMAT = Regex("^[^@\\s]+@sha256:([0-9a-f]{64})$")

        /** digest가 없는 참조(더미 파이프라인의 `dummy/<앱>:<빌드 번호>` 등)는 null입니다. */
        fun parse(reference: String): Artifact? = FORMAT.matchEntire(reference)?.let { Artifact(reference, it.groupValues[1]) }
    }
}

val AppType.isStatic: Boolean
    get() = this == AppType.STATIC_WEBSITE

/**
 * `app.yaml`. 포트·헬스체크·리소스는 차트 기본값을 씁니다.
 * [appDatabase]가 true면 라우팅 차트가 앱 DB용 ServiceAccount 넷을 만듭니다([ADR 0035](docs/wiki/02-architecture/adr/0035-app-database-rds-iam-versioned-clone.md) 3절).
 * [sharedData]가 true면 앱 DB가 없어도 공용 데이터 DB에 접속할 공개 제한 계정 ServiceAccount(`prod-rw`)를 만듭니다
 * ([ADR 0041](docs/wiki/02-architecture/adr/0041-shared-data-database.md)). [dataLake]도 같은 ServiceAccount를 만들게 합니다
 * (Athena·오브젝트 스토리지, [ADR 0043](docs/wiki/02-architecture/adr/0043-athena-s3-pod-identity-session-policy.md)).
 * 셋 다 한 번 켜면 끄지 않습니다. false면 줄을 쓰지 않아 쓰지 않는 앱의 파일은 그대로입니다.
 */
data class AppManifest(
    val name: String,
    val domain: String,
    val type: AppType,
    val namespace: String,
    val appDatabase: Boolean = false,
    val sharedData: Boolean = false,
    val dataLake: Boolean = false,
) {
    fun render(): String =
        renderFlat(
            "name" to name,
            "domain" to domain,
            "type" to type.name,
            "namespace" to namespace,
            "appDatabase" to "true".takeIf { appDatabase },
            "sharedData" to "true".takeIf { sharedData },
            "dataLake" to "true".takeIf { dataLake },
        )

    companion object {
        /** 지금 파일([current])에 `appDatabase: true`·`sharedData: true`·`dataLake: true`가 있으면 그대로 둡니다. */
        fun of(
            app: App,
            directory: AppDirectory,
            current: String? = null,
            appDatabase: Boolean = false,
            sharedData: Boolean = false,
            dataLake: Boolean = false,
        ) = AppManifest(
            directory.name,
            app.domain,
            app.type,
            directory.namespace,
            appDatabase || isAppDatabaseOn(current),
            sharedData || isSharedDataOn(current),
            dataLake || isOn(current, "dataLake"),
        )

        /** `app.yaml`에 `appDatabase: true`가 있는지입니다. */
        fun isAppDatabaseOn(text: String?): Boolean = text != null && SimpleYaml.parse(text)["appDatabase"] == "true"

        /** `app.yaml`에 `sharedData: true`가 있는지입니다. */
        fun isSharedDataOn(text: String?): Boolean = isOn(text, "sharedData")

        private fun isOn(
            text: String?,
            key: String,
        ): Boolean = text != null && SimpleYaml.parse(text)[key] == "true"
    }
}

/** release가 쓰는 앱 DB입니다(`database: {name, env}`, ADR 0035 3절). [env]는 `dev`·`prod`입니다. */
data class ReleaseDatabase(
    val name: String,
    val env: String,
)

/**
 * release가 쓰는 공용 데이터 DB입니다(`sharedData: {database, env}`, ADR 0041). 공용 데이터 권한을 받은 공개 release에 적고,
 * 앱 차트는 그 pod를 공개 제한 계정(`prod-rw`)으로 띄워 공용 데이터 DB 접속 환경 변수를 넣습니다.
 * 확인용 release에는 샘플 DB를 [env] `dev`로 적고, 앱 차트는 확인용 계정(`dev-rw`)으로 접속하게 합니다
 * ([ADR 0055](docs/wiki/02-architecture/adr/0055-dev-sample-datasets.md)). [env]가 없으면 `prod`이고 그 줄을 쓰지 않습니다.
 */
data class ReleaseSharedData(
    val database: String,
    val env: String? = null,
) {
    /** 확인용 샘플 값인지입니다. 승격할 때 지웁니다. */
    val isSample: Boolean get() = env == SAMPLE_ENV
}

/** 확인용 샘플 값의 `env`입니다(ADR 0055 5절). */
const val SAMPLE_ENV = "dev"

/**
 * release가 쓰는 Athena 설정입니다(`dataLake: {region, workgroup, database, outputLocation}`, ADR 0043). Athena·오브젝트 스토리지 권한을 받은
 * 공개 release에 적고, 앱 차트는 그 pod를 공개 제한 계정(`prod-rw`)으로 띄워 환경 변수 `GSCODE_DATA_LAKE_*`를 넣습니다. 비밀값은 없습니다.
 * 확인용 release에는 샘플 Glue DB와 샘플 버킷([sampleBucket])을 [env] `dev`로 적습니다(ADR 0055). [env]가 없으면 `prod`입니다.
 */
data class ReleaseDataLake(
    val region: String,
    val workgroup: String,
    val database: String,
    val outputLocation: String,
    val env: String? = null,
    val sampleBucket: String? = null,
) {
    /** 확인용 샘플 값인지입니다. 승격할 때 지웁니다. */
    val isSample: Boolean get() = env == SAMPLE_ENV
}

/**
 * `releases/<배포 ID>/values.yaml`. 컨테이너 앱은 [image], 정적 앱은 [artifact]만 적습니다.
 * [replicas]는 운영 관리가 실행을 멈출 때만 0으로 적고, 비어 있으면 앱 차트 기본값(1)입니다.
 * [envKeys]·[envVersion]은 앱 환경 변수의 이름(쉼표로 이음)과 버전이고 값은 적지 않습니다(ADR 0034). 변수가 없으면 비어 있습니다.
 * [database]는 앱 DB를 쓰는 release만 적습니다(ADR 0035). 앱 차트가 DB 환경 변수와 PreSync 마이그레이션 Job을 그립니다.
 * [sharedData]는 공용 데이터 권한을 받은 공개 release에 적습니다(ADR 0041). [dataLake]도 같습니다(Athena·오브젝트 스토리지, ADR 0043).
 * 확인용 release에는 둘 다 샘플 값(`env: dev`, [ADR 0055](docs/wiki/02-architecture/adr/0055-dev-sample-datasets.md))만 적습니다.
 */
data class ReleaseManifest(
    val release: String,
    val namespace: String,
    val image: String? = null,
    val artifact: String? = null,
    val replicas: Int? = null,
    val envKeys: String? = null,
    val envVersion: String? = null,
    val database: ReleaseDatabase? = null,
    val sharedData: ReleaseSharedData? = null,
    val dataLake: ReleaseDataLake? = null,
) {
    /** 환경 변수를 [env]로 바꿉니다. null이면 지웁니다. */
    fun withEnv(env: AppEnvRelease?) = copy(envKeys = env?.keys?.joinToString(","), envVersion = env?.version)

    /** 이 release의 산출물 참조입니다. 공개 요청의 `imageName`과 비교합니다. */
    val reference: String?
        get() = image ?: artifact

    fun render(): String =
        renderFlat(
            "release" to release,
            "namespace" to namespace,
            "image" to image,
            "artifact" to artifact,
            "replicas" to replicas?.toString(),
            "envKeys" to envKeys,
            "envVersion" to envVersion,
        ) + (database?.let { "database:\n  name: ${it.name}\n  env: ${it.env}\n" } ?: "") +
            (sharedData?.let { "sharedData:\n  database: ${it.database}\n" + (it.env?.let { env -> "  env: $env\n" } ?: "") } ?: "") +
            (
                dataLake?.let {
                    "dataLake:\n  region: ${it.region}\n  workgroup: ${it.workgroup}\n  database: ${it.database}\n" +
                        "  outputLocation: ${it.outputLocation}\n" +
                        (it.env?.let { env -> "  env: $env\n" } ?: "") +
                        (it.sampleBucket?.let { bucket -> "  sampleBucket: $bucket\n" } ?: "")
                } ?: ""
            )

    /** 확인용 샘플 값(`env: dev`)을 지운 release입니다. 공개 주소로 승격할 때 씁니다(ADR 0055 5절). */
    fun withoutSample(): ReleaseManifest =
        copy(sharedData = sharedData?.takeUnless { it.isSample }, dataLake = dataLake?.takeUnless { it.isSample })

    companion object {
        fun parse(text: String?): ReleaseManifest? {
            val values = SimpleYaml.parse(text ?: return null)
            val release = values["release"] as? String ?: return null
            return ReleaseManifest(
                release,
                values["namespace"] as? String ?: "",
                values["image"] as? String,
                values["artifact"] as? String,
                (values["replicas"] as? String)?.toIntOrNull(),
                values["envKeys"] as? String,
                values["envVersion"] as? String,
                (values["database"] as? Map<*, *>)?.let { database ->
                    val name = database["name"] as? String
                    val env = database["env"] as? String
                    if (name != null && env != null) ReleaseDatabase(name, env) else null
                },
                (values["sharedData"] as? Map<*, *>)?.let { sharedData ->
                    (sharedData["database"] as? String)?.let { ReleaseSharedData(it, sharedData["env"] as? String) }
                },
                (values["dataLake"] as? Map<*, *>)?.let { dataLake ->
                    val region = dataLake["region"] as? String
                    val workgroup = dataLake["workgroup"] as? String
                    val database = dataLake["database"] as? String
                    val outputLocation = dataLake["outputLocation"] as? String
                    if (region != null && workgroup != null && database != null && outputLocation != null) {
                        ReleaseDataLake(
                            region,
                            workgroup,
                            database,
                            outputLocation,
                            dataLake["env"] as? String,
                            dataLake["sampleBucket"] as? String,
                        )
                    } else {
                        null
                    }
                },
            )
        }
    }
}

/** 앱 주소의 환경입니다. 개발 주소(dev)와 공개 주소(prod)에 대응합니다. */
enum class RouteEnv { DEV, PROD }

/** 주소 하나가 가리키는 release입니다. 정적 앱은 S3 경로를 함께 적습니다. */
data class RouteTarget(
    val release: String,
    val staticRoot: String? = null,
)

/** `routing.yaml`. 개발 주소([dev])와 공개 주소([prod])가 가리키는 release입니다. 비어 있으면 그 주소가 없습니다. */
data class Routing(
    val dev: RouteTarget? = null,
    val prod: RouteTarget? = null,
) {
    val releases: Set<String>
        get() = setOfNotNull(dev?.release, prod?.release)

    fun render(): String =
        buildString {
            listOf("dev" to dev, "prod" to prod).forEach { (key, target) ->
                target ?: return@forEach
                append("$key:\n  release: ${target.release}\n")
                target.staticRoot?.let { append("  staticRoot: $it\n") }
            }
        }

    companion object {
        fun parse(text: String?): Routing {
            val values = SimpleYaml.parse(text ?: return Routing())
            return Routing(target(values["dev"]), target(values["prod"]))
        }

        private fun target(value: Any?): RouteTarget? {
            val map = value as? Map<*, *> ?: return null
            val release = map["release"] as? String ?: return null
            return RouteTarget(release, map["staticRoot"] as? String)
        }
    }
}

private fun renderFlat(vararg entries: Pair<String, String?>): String =
    entries.filter { it.second != null }.joinToString("") { (key, value) -> "$key: $value\n" }

/** 최상위 `key: value`, `key:` 아래 두 칸 들여쓴 `key: value`만 읽습니다. 주석과 빈 줄은 건너뜁니다. */
internal object SimpleYaml {
    fun parse(text: String): Map<String, Any> {
        val result = linkedMapOf<String, Any>()
        var section: MutableMap<String, String>? = null
        text.lineSequence().forEach { raw ->
            val line = raw.substringBefore(" #").trimEnd()
            if (line.isBlank() || line.trimStart().startsWith("#")) return@forEach
            val nested = line.startsWith(" ")
            val key = line.trim().substringBefore(':').trim()
            val rawValue = line.trim().substringAfter(':', "").trim()
            when {
                nested -> section?.put(key, rawValue.unquote())
                // 값이 없는 키(`dev:`)는 하위 키의 시작입니다. 빈 문자열(`""`)은 값입니다.
                rawValue.isEmpty() -> section = linkedMapOf<String, String>().also { result[key] = it }
                else -> {
                    section = null
                    result[key] = rawValue.unquote()
                }
            }
        }
        return result
    }

    private fun String.unquote(): String =
        if (length >= 2 && (startsWith('"') && endsWith('"') || startsWith('\'') && endsWith('\''))) substring(1, length - 1) else this
}
