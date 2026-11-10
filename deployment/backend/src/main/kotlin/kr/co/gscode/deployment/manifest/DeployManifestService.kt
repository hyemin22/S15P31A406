package kr.co.gscode.deployment.manifest

import kr.co.gscode.deployment.appenv.AppEnvRelease
import kr.co.gscode.deployment.appenv.AppEnvStore
import kr.co.gscode.deployment.appenv.DisabledAppEnvStore
import kr.co.gscode.deployment.argocd.ArgoCdClient
import kr.co.gscode.deployment.argocd.JobContainerState
import kr.co.gscode.deployment.deploy.domain.DeploymentId
import kr.co.gscode.deployment.global.error.BusinessException
import kr.co.gscode.deployment.global.error.ErrorCode
import kr.co.gscode.deployment.project.domain.App
import kr.co.gscode.deployment.project.domain.DevelopDeployStatus
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import java.time.Clock
import java.time.Duration
import java.time.OffsetDateTime

/**
 * 배포 정의 저장소에 개발 배포와 승격을 커밋하고, Argo CD가 그 커밋을 클러스터에 반영했는지 읽습니다([ADR 0014](docs/wiki/02-architecture/adr/0014-gitops-deploy-repo-argocd.md)).
 *
 * - 앱마다 `apps/<도메인>-<프로젝트 ID>/`에 앱 정의(`app.yaml`), 주소(`routing.yaml`), release(`releases/<배포 ID>/values.yaml`)를 둡니다.
 * - 개발 주소(dev)와 공개 주소(prod)가 가리키지 않는 release는 같은 커밋에서 지웁니다. 앱마다 release는 최대 2개입니다.
 * - 바뀐 내용이 없으면 커밋하지 않으므로 같은 웹훅이 다시 와도 결과가 같습니다.
 * - 저장소 설정이 없으면 아무것도 하지 않습니다. digest가 없는 산출물(더미 파이프라인)도 배포 정의에 넣지 않습니다.
 *
 * - 컨테이너 앱의 release에는 앱 환경 변수의 이름과 버전을 적습니다(값은 적지 않음, [ADR 0034](docs/wiki/02-architecture/adr/0034-app-env-parameter-store-external-secrets.md)).
 *
 * 같은 앱의 커밋은 호출하는 쪽이 앱 행을 잠가 차례로 실행합니다. 커밋에 실패하면 ERR-COMMON-07(502)을 던지고, 호출하는 쪽의 트랜잭션이 되돌려집니다.
 */
@Service
class DeployManifestService(
    private val store: DeployManifestStore,
    private val argoCd: ArgoCdClient,
    private val clock: Clock = Clock.systemDefaultZone(),
    private val appEnvStore: AppEnvStore = DisabledAppEnvStore,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    /** 배포 정의 저장소를 쓸 수 있게 설정됐는지입니다. */
    val isEnabled: Boolean
        get() = store.isEnabled

    /**
     * 앱 DB를 처음 켤 때 `app.yaml`에 `appDatabase: true`를 커밋합니다([ADR 0035](docs/wiki/02-architecture/adr/0035-app-database-rds-iam-versioned-clone.md) 3절
     * 「커밋 순서」 1). 라우팅 차트가 앱 Namespace에 ServiceAccount 넷을 만듭니다. 커밋했으면 그 커밋, 이미 켜져 있거나 저장소 설정이 없으면 null입니다.
     */
    fun enableAppDatabase(app: App): ManifestCommit? {
        if (!store.isEnabled) return null
        val directory = AppDirectory(app)
        val current = store.read(directory.appFile)
        if (AppManifest.isAppDatabaseOn(current)) return null
        val content = AppManifest.of(app, directory, current, appDatabase = true).render()
        return commitIfChanged(directory, "deploy: ${directory.name} 앱 DB 켜기", listOf(FileChange(directory.appFile, content, current)))
    }

    /**
     * 「커밋 순서」 2: 라우팅 Application이 [commit] 이후 리비전으로 Synced·Healthy인지입니다. 그래야 ServiceAccount가 있습니다.
     * 저장소나 Argo CD 설정이 없으면 기다릴 것이 없으므로 true입니다.
     */
    fun isRoutingReady(
        app: App,
        commit: ManifestCommit,
    ): Boolean {
        if (!store.isEnabled || !argoCd.isEnabled) return true
        val application = argoCd.findApplication(AppDirectory(app).routingApplication) ?: return false
        val reflected = application.syncRevision?.let { store.isAncestor(commit.sha, it) } == true
        return reflected && application.isSynced && application.isHealthy
    }

    /**
     * release의 앱 DB 마이그레이션 Job(`<release Application>-migrate`, ADR 0035 4절)에서 Flyway 컨테이너(`migrate`) 상태를 읽습니다.
     * Job이 없거나(앱 DB를 쓰지 않는 release, 아직 PreSync 전) 읽지 못하면 null입니다.
     */
    fun migrationJob(
        app: App,
        deploymentId: DeploymentId,
    ): JobContainerState? {
        if (!argoCd.isEnabled) return null
        val application = AppDirectory(app).releaseApplication(deploymentId.value)
        return argoCd.findJobContainer(application, migrationJobName(application), MIGRATE_CONTAINER)
    }

    /** 마이그레이션 Job의 Flyway 로그 끝 [tailLines]줄입니다. 읽지 못하면 null입니다(Argo CD RBAC `logs, get`이 필요). */
    fun migrationLog(
        app: App,
        deploymentId: DeploymentId,
        job: JobContainerState,
        tailLines: Int,
    ): String? =
        argoCd.readLogs(AppDirectory(app).releaseApplication(deploymentId.value), job.namespace, job.podName, MIGRATE_CONTAINER, tailLines)

    /**
     * 웹훅(HOOK-01)으로 받은 성공한 빌드를 개발 주소에 배포합니다. release를 추가하고 개발 주소가 그 release를 가리키게 합니다.
     * 배포 정의에 넣었으면(이미 같아 커밋하지 않은 경우 포함) true, 저장소 설정이 없거나 digest가 없어 넣지 않았으면 false입니다.
     * 앱 DB를 쓰는 배포는 [database]에 테스트 DB를 적습니다(`database: {name, env: dev}`, ADR 0035 3절 「커밋 순서」 4).
     * 개발용 샘플 데이터를 받는 앱은 [sharedData]·[dataLake]에 샘플 값(`env: dev`)을 적고, `app.yaml`에도 켜서 ServiceAccount를 만들게 합니다
     * ([ADR 0056](docs/wiki/02-architecture/adr/0056-dev-sample-datasets.md) 5절).
     */
    fun deployDev(
        app: App,
        deploymentId: DeploymentId,
        imageName: String,
        database: ReleaseDatabase? = null,
        sharedData: ReleaseSharedData? = null,
        dataLake: ReleaseDataLake? = null,
    ): Boolean {
        if (!store.isEnabled) return false
        val artifact =
            Artifact.parse(imageName) ?: run {
                log.warn("digest가 없는 산출물이라 배포 정의에 넣지 않습니다. projectId={} imageName={}", app.id, imageName)
                return false
            }
        val directory = AppDirectory(app)
        val release = deploymentId.value
        val routingText = store.read(directory.routingFile)
        val routing =
            Routing
                .parse(
                    routingText,
                ).copy(dev = RouteTarget(release, directory.staticRoot(artifact).takeIf { app.type.isStatic }))
        val releaseManifest =
            if (app.type.isStatic) {
                ReleaseManifest(release, directory.namespace, artifact = artifact.reference)
            } else {
                ReleaseManifest(
                    release,
                    directory.namespace,
                    image = artifact.reference,
                    database = database,
                    sharedData = sharedData,
                    dataLake = dataLake,
                ).withEnv(currentEnv(app))
            }

        val appText = store.read(directory.appFile)
        val appManifest =
            AppManifest.of(
                app,
                directory,
                appText,
                sharedData = sharedData != null && !app.type.isStatic,
                dataLake = dataLake != null && !app.type.isStatic,
            )
        val changes =
            listOf(
                FileChange(directory.appFile, appManifest.render(), appText),
                FileChange(directory.releaseFile(release), releaseManifest.render(), store.read(directory.releaseFile(release))),
                FileChange(directory.routingFile, routing.render(), routingText),
            ) + unreferencedReleases(directory, routing)
        commitIfChanged(directory, "deploy: ${directory.name} 개발 배포 $release", changes)
        return true
    }

    /**
     * 앱 DB를 쓰는 확인용 배포가 실패로 끝났을 때 배포 정의를 그 배포 전으로 되돌립니다([ADR 0035](docs/wiki/02-architecture/adr/0035-app-database-rds-iam-versioned-clone.md)
     * 16절, S15P31A406-390). 실패한 release는 PreSync 마이그레이션 Job이 지운 테스트 DB를 향해 다시 뜨고, 개발 주소도 뜨지 못한 release를 가리키기 때문입니다.
     * - 개발 주소가 아직 이 배포의 release를 가리킬 때만 되돌립니다. 그사이 다른 배포가 커밋했으면 아무것도 하지 않고 null입니다.
     * - 이 release를 만든 커밋 바로 앞에 개발 주소가 가리키던 release가 있으면, 지워진 그 release 파일을 되살리고(환경 변수는 지금 것) 개발 주소가 가리키게 합니다.
     *   공개 주소가 같은 release를 가리켜 파일이 남아 있으면 그대로 씁니다. 없으면 개발 주소를 비웁니다.
     * - 이 release는 같은 커밋에서 지웁니다. Argo CD가 release Application과 그 마이그레이션 Job을 지웁니다.
     */
    fun rollbackDevRelease(
        app: App,
        deploymentId: DeploymentId,
    ): DevReleaseRollback? {
        if (!store.isEnabled) return null
        val directory = AppDirectory(app)
        val release = deploymentId.value
        val routingText = store.read(directory.routingFile)
        val routing = Routing.parse(routingText)
        if (routing.dev?.release != release) return null
        val created = store.findCreatingCommit(directory.releaseFile(release)) ?: return null
        val previous = Routing.parse(store.readBefore(directory.routingFile, created.sha)).dev?.takeIf { it.release != release }
        var restoredFile: FileChange? = null
        val restored =
            previous?.let { target ->
                val path = directory.releaseFile(target.release)
                val current = store.read(path)
                if (current != null) return@let ReleaseManifest.parse(current)?.let { target to it }
                val manifest = ReleaseManifest.parse(store.readBefore(path, created.sha)) ?: return@let null
                val content = if (app.type.isStatic) manifest else manifest.withEnv(currentEnv(app))
                restoredFile = FileChange(path, content.render(), null)
                target to content
            }
        val next = routing.copy(dev = restored?.first)
        val changes =
            listOfNotNull(FileChange(directory.routingFile, next.render(), routingText), restoredFile) +
                unreferencedReleases(directory, next)
        val commit = commitIfChanged(directory, "deploy: ${directory.name} 개발 배포 실패 되돌리기 $release", changes)
        log.info("실패한 확인용 배포를 되돌렸습니다. app={} release={} restored={}", directory.name, release, restored?.first?.release)
        return DevReleaseRollback(restored?.first?.release, restored?.second?.reference, commit)
    }

    /**
     * 공개 배포 승인(APR-03) 때 지금 개발 주소의 release를 공개 주소로 승격합니다. 다시 빌드·배포하지 않습니다([ADR 0011](docs/wiki/02-architecture/adr/0011-promote-dev-pod-on-approval.md)).
     * 개발 주소의 release가 심사한 산출물([imageName])이 아니면 ERR-DEP-09(409)입니다.
     * 확인용 샘플 값(`env: dev`인 `sharedData`·`dataLake`, [ADR 0056](docs/wiki/02-architecture/adr/0056-dev-sample-datasets.md))은 같은 커밋에서 지웁니다.
     * 공개 pod가 샘플에 접속하지 않게 하고, 회사 데이터 값은 승인 반영이 따로 적습니다.
     */
    fun promote(
        app: App,
        imageName: String,
    ) {
        if (!store.isEnabled) return
        if (Artifact.parse(imageName) == null) {
            log.warn("digest가 없는 산출물이라 배포 정의를 승격하지 않습니다. projectId={} imageName={}", app.id, imageName)
            return
        }
        val directory = AppDirectory(app)
        val routingText = store.read(directory.routingFile)
        val current = Routing.parse(routingText)
        val dev = current.dev ?: throw BusinessException(ErrorCode.RELEASE_VERSION_NOT_DEPLOYED)
        val releasePath = directory.releaseFile(dev.release)
        val releaseText = store.read(releasePath)
        val devRelease = ReleaseManifest.parse(releaseText)
        if (devRelease?.reference != imageName) {
            log.warn("개발 주소의 release가 심사한 산출물이 아닙니다. projectId={} release={} imageName={}", app.id, dev.release, imageName)
            throw BusinessException(ErrorCode.RELEASE_VERSION_NOT_DEPLOYED)
        }
        val routing = current.copy(prod = dev)
        val changes =
            listOf(
                FileChange(directory.routingFile, routing.render(), routingText),
                FileChange(releasePath, devRelease.withoutSample().render(), releaseText),
            ) + unreferencedReleases(directory, routing)
        commitIfChanged(directory, "deploy: ${directory.name} 승격 ${dev.release}", changes)
    }

    /**
     * 공개 승인 전환([ADR 0035](docs/wiki/02-architecture/adr/0035-app-database-rds-iam-versioned-clone.md) 6절)에서 심사한 release입니다.
     * 개발 주소가 가리키는 release가 심사한 산출물([imageName])이면 그 release 이름이고, 아니면 ERR-DEP-09(409)입니다.
     * 저장소 설정이 없거나 digest가 없는 산출물이면 배포 정의를 바꾸지 않으므로 null입니다.
     */
    fun reviewedRelease(
        app: App,
        imageName: String,
    ): String? {
        if (!store.isEnabled || Artifact.parse(imageName) == null) return null
        val directory = AppDirectory(app)
        val dev = Routing.parse(store.read(directory.routingFile)).dev ?: throw BusinessException(ErrorCode.RELEASE_VERSION_NOT_DEPLOYED)
        val release = ReleaseManifest.parse(store.read(directory.releaseFile(dev.release)))
        if (release?.reference != imageName) throw BusinessException(ErrorCode.RELEASE_VERSION_NOT_DEPLOYED)
        return dev.release
    }

    /**
     * 앱 DB 전환 없이 공개 승인(APR-03)할 때, 공개할 release가 테스트 DB(`database.env: dev`)를 쓰면 ERR-ADB-14(409)입니다.
     * 그대로 승격하면 공개 pod가 확인용 계정으로 테스트 DB에 붙고, 앱 차트가 공개 release에만 받는 공용 데이터·Athena 설정을 거부해
     * 공개 pod가 데이터를 받지 못합니다(S15P31A406-511). 배포 정의를 바꾸기 전에 부릅니다.
     * 공개된 버전과 같은 버전([imageName])이면 공개 주소의 release를, 아니면 개발 주소의 release를 봅니다.
     */
    fun requireNoTestDatabase(
        app: App,
        imageName: String,
    ) {
        if (!store.isEnabled || Artifact.parse(imageName) == null) return
        val directory = AppDirectory(app)
        val routing = Routing.parse(store.read(directory.routingFile))
        val target = (if (imageName == app.deployImageName) routing.prod else routing.dev) ?: return
        val release = ReleaseManifest.parse(store.read(directory.releaseFile(target.release))) ?: return
        if (release.database?.env == "dev") {
            log.warn("공개할 release가 테스트 DB를 씁니다. projectId={} release={}", app.id, target.release)
            throw BusinessException(ErrorCode.APP_DB_SOURCE_REQUIRED)
        }
    }

    /**
     * [release]의 `database`를 [database]로 바꿔 커밋합니다. 공개 승인 전환의 3·4단계(`database: {새 공개 DB, env: prod}`)와
     * 실패 처리 1(테스트 DB로 되돌리기)이 부릅니다. 이미지는 그대로라 같은 이미지 pod가 다른 계정·DB로 다시 뜨고, 그 전에 PreSync 마이그레이션 Job이 돕니다.
     * 공용 데이터 DB([sharedData], ADR 0041)와 Athena 설정([dataLake], ADR 0043)도 함께 적습니다. 공개 DB로 바꿀 때만 넘기고,
     * 테스트 DB로 되돌릴 때는 비워 지웁니다.
     * 커밋했으면 그 커밋, 이미 같거나 release가 없으면 null입니다.
     */
    fun setReleaseDatabase(
        app: App,
        release: String,
        database: ReleaseDatabase?,
        sharedData: ReleaseSharedData? = null,
        dataLake: ReleaseDataLake? = null,
    ): ManifestCommit? {
        if (!store.isEnabled) return null
        val directory = AppDirectory(app)
        val path = directory.releaseFile(release)
        val text = store.read(path) ?: return null
        val current = ReleaseManifest.parse(text) ?: return null
        val target = database?.env ?: "dev"
        return commitIfChanged(
            directory,
            "deploy: ${directory.name} release $release 앱 DB ${database?.name ?: "없음"}($target)",
            listOf(FileChange(path, current.copy(database = database, sharedData = sharedData, dataLake = dataLake).render(), text)),
        )
    }

    /** 공개 주소가 가리키는 release입니다. 저장소 설정이 없거나 공개 주소가 없으면 null입니다. */
    fun prodRelease(app: App): String? {
        if (!store.isEnabled) return null
        return Routing.parse(store.read(AppDirectory(app).routingFile)).prod?.release
    }

    /** [release]의 값 파일입니다. 저장소 설정이 없거나 release가 없으면 null입니다. */
    fun releaseManifest(
        app: App,
        release: String,
    ): ReleaseManifest? {
        if (!store.isEnabled) return null
        return ReleaseManifest.parse(store.read(AppDirectory(app).releaseFile(release)))
    }

    /**
     * [release]의 공용 데이터 DB(`sharedData`, [ADR 0041](docs/wiki/02-architecture/adr/0041-shared-data-database.md))와
     * Athena 설정(`dataLake`, [ADR 0043](docs/wiki/02-architecture/adr/0043-athena-s3-pod-identity-session-policy.md))을 한 커밋으로 바꿉니다.
     * 앱 DB 전환이 없는 공개 승인([kr.co.gscode.deployment.approval.service.ApprovalPublisher])이 공개 주소를 바꾸기 전에 부르고,
     * 반영하지 못하면 승인 전 값으로 되돌릴 때도 부릅니다. 값이 바뀌면 그 release pod가 다시 뜹니다.
     * 켤 때는 `app.yaml`에 `sharedData: true`·`dataLake: true`도 적어 라우팅 차트가 공개 제한 계정 ServiceAccount를 만들게 합니다
     * (한번 켠 표시는 그대로 둡니다. ServiceAccount가 늦게 생기면 ReplicaSet이 pod 만들기를 다시 시도).
     * 저장소 설정이 없거나 release가 없거나 이미 같으면 커밋하지 않고 null입니다.
     */
    fun setReleaseData(
        app: App,
        release: String,
        sharedData: ReleaseSharedData?,
        dataLake: ReleaseDataLake?,
    ): ManifestCommit? {
        if (!store.isEnabled) return null
        val directory = AppDirectory(app)
        val path = directory.releaseFile(release)
        val text = store.read(path) ?: return null
        val current = ReleaseManifest.parse(text) ?: return null
        val appText = store.read(directory.appFile)
        val appManifest = AppManifest.of(app, directory, appText, sharedData = sharedData != null, dataLake = dataLake != null)
        val summary =
            "공용 데이터 ${sharedData?.database ?: "없음"}, Athena·오브젝트 스토리지 ${if (dataLake != null) "켬" else "없음"}"
        return commitIfChanged(
            directory,
            "deploy: ${directory.name} release $release $summary",
            listOf(
                FileChange(directory.appFile, appManifest.render(), appText),
                FileChange(path, current.copy(sharedData = sharedData, dataLake = dataLake).render(), text),
            ),
        )
    }

    /**
     * 공개 승인 전환에서 [commit]으로 바꾼 [release]가 반영됐는지입니다. 저장소나 Argo CD 설정이 없으면 기다릴 것이 없어 성공입니다.
     * - 그 커밋 이후 리비전의 동기화 작업이 `Failed`·`Error`면 PreSync 마이그레이션이 실패한 것입니다(Deployment는 바뀌지 않음).
     * - 그 커밋 뒤에 시작한 마이그레이션 Job이 성공했거나 그 리비전의 동기화 작업이 성공했으면 마이그레이션이 끝난 것입니다.
     * - 그 리비전으로 Synced·Healthy이고 마이그레이션이 끝났으면 새 pod가 뜬 것입니다.
     */
    fun promotionRollout(
        app: App,
        release: String,
        commit: ManifestCommit?,
    ): PromotionRollout {
        if (!store.isEnabled || !argoCd.isEnabled || commit == null) return PromotionRollout(migrated = true, healthy = true)
        val name = AppDirectory(app).releaseApplication(release)
        val application = argoCd.findApplication(name)
        val operationOnCommit = application?.operationRevision?.let { store.isAncestor(commit.sha, it) } == true
        val job =
            argoCd.findJobContainer(name, migrationJobName(name), MIGRATE_CONTAINER)?.takeIf { job ->
                job.startedAt?.let { !it.isBefore(commit.committedAt) } == true
            }
        val migrated = job?.isSucceeded == true || (operationOnCommit && application?.operationPhase == "Succeeded")
        val reflected = application?.syncRevision?.let { store.isAncestor(commit.sha, it) } == true
        return PromotionRollout(
            migrated = migrated,
            healthy = migrated && reflected && application?.isSynced == true && application.isHealthy,
            failed = operationOnCommit && application?.isOperationFailed == true,
            job = job,
        )
    }

    /** 공개 승인 전환에서 실패한 마이그레이션 Job의 Flyway 로그 끝 [tailLines]줄입니다. 읽지 못하면 null입니다. */
    fun promotionMigrationLog(
        app: App,
        release: String,
        job: JobContainerState,
        tailLines: Int,
    ): String? = argoCd.readLogs(AppDirectory(app).releaseApplication(release), job.namespace, job.podName, MIGRATE_CONTAINER, tailLines)

    /**
     * 롤백(DEP-13, S15P31A406-56·351)의 첫 커밋입니다. 되돌릴 산출물([imageName])로 새 release([release])를 추가하고 공개 주소는 아직 바꾸지 않습니다.
     * Argo CD가 release Application을 만들어 새 pod를 띄우고, 앱 DB를 쓰는 앱은 [database](복원한 공개 DB, `env: prod`)에 PreSync 마이그레이션 Job을 먼저 돌립니다.
     * 환경 변수, 공용 데이터 DB(`sharedData`, ADR 0041), Athena 설정(`dataLake`, ADR 0043)은 지금 공개 release의 것을 적습니다.
     * 데이터 권한은 버전이 아니라 앱의 지금 승인 상태를 따르기 때문입니다.
     * 컨테이너 앱만 부르고, 정적 앱은 [switchProdRelease]가 release와 주소를 한 커밋에 바꿉니다.
     * 이 release는 아직 주소가 가리키지 않으므로, 주소를 바꿀 때까지 같은 앱의 다른 커밋(확인용 배포 등)을 받지 않습니다(ERR-DEP-17).
     * 커밋했으면 그 커밋, 저장소 설정이 없거나 digest가 없는 산출물이면 null입니다.
     */
    fun addRollbackRelease(
        app: App,
        release: String,
        imageName: String,
        database: ReleaseDatabase?,
    ): ManifestCommit? {
        if (!store.isEnabled) return null
        val artifact = Artifact.parse(imageName) ?: return null
        val directory = AppDirectory(app)
        val path = directory.releaseFile(release)
        val prodRelease =
            Routing
                .parse(store.read(directory.routingFile))
                .prod
                ?.let { ReleaseManifest.parse(store.read(directory.releaseFile(it.release))) }
        val content =
            ReleaseManifest(
                release,
                directory.namespace,
                image = artifact.reference,
                database = database,
                sharedData = prodRelease?.sharedData,
                dataLake = prodRelease?.dataLake,
            ).withEnv(currentEnv(app))
        return commitIfChanged(
            directory,
            "deploy: ${directory.name} 롤백 release 추가 $release",
            listOf(FileChange(path, content.render(), store.read(path))),
        )
    }

    /**
     * 롤백의 공개 주소 전환입니다. 공개 주소가 [release]를 가리키게 하고, 이제 어느 주소도 가리키지 않는 이전 공개 release는 같은 커밋에서 지웁니다.
     * 정적 앱은 release(산출물)와 주소(S3 경로)를 이 커밋에서 함께 적습니다. 컨테이너 앱은 [addRollbackRelease]로 넣은 release가 있어야 합니다.
     */
    fun switchProdRelease(
        app: App,
        release: String,
        imageName: String,
    ) {
        if (!store.isEnabled) return
        val artifact = Artifact.parse(imageName) ?: return
        val directory = AppDirectory(app)
        val path = directory.releaseFile(release)
        val text = store.read(path)
        val releaseChange =
            if (app.type.isStatic) {
                FileChange(path, ReleaseManifest(release, directory.namespace, artifact = artifact.reference).render(), text)
            } else {
                checkNotNull(text) { "롤백 release가 배포 정의에 없습니다: $release" }
                null
            }
        val routingText = store.read(directory.routingFile)
        val routing =
            Routing
                .parse(routingText)
                .copy(prod = RouteTarget(release, directory.staticRoot(artifact).takeIf { app.type.isStatic }))
        val changes =
            listOfNotNull(FileChange(directory.routingFile, routing.render(), routingText), releaseChange) +
                unreferencedReleases(directory, routing)
        commitIfChanged(directory, "deploy: ${directory.name} 롤백 공개 주소 전환 $release", changes)
    }

    /**
     * 롤백이 공개 주소를 바꾸기 전에 실패했을 때, [addRollbackRelease]로 넣은 release를 지웁니다. Argo CD가 그 release Application과 pod를 지웁니다.
     * 주소가 그 release를 가리키면(이미 바꿈) 지우지 않습니다. 이미 없으면 커밋하지 않습니다.
     */
    fun removeRollbackRelease(
        app: App,
        release: String,
    ) {
        if (!store.isEnabled) return
        val directory = AppDirectory(app)
        if (release in Routing.parse(store.read(directory.routingFile)).releases) return
        val changes =
            store
                .listFiles(directory.releasesPath)
                .filter { it.removePrefix("${directory.releasesPath}/").substringBefore('/') == release }
                .map { FileChange(it, null, store.read(it)) }
        commitIfChanged(directory, "deploy: ${directory.name} 롤백 실패 release 지우기 $release", changes)
    }

    /**
     * 개발 배포 단계(DEP-06의 `Deploy Dev`) 결과입니다. 저장소나 Argo CD 설정이 없으면 null이고, 그때는 Jenkins 결과만 봅니다.
     *
     * release를 추가한 커밋 이후의 리비전으로 release와 주소 Application이 모두 Synced·Healthy이면 성공입니다. Argo CD는 이전 커밋 기준으로도
     * Synced라고 하므로 리비전을 함께 봅니다. 커밋 뒤 [DEGRADED_GRACE]가 지났는데도 그 리비전에서 release Application이 Degraded이거나,
     * 커밋 뒤 [SYNC_TIMEOUT] 안에 성공하지 못하면 실패입니다. 앱 DB를 쓰는 release는 PreSync 마이그레이션 Job이 끝나야 pod가 바뀌므로 두 시간에
     * [MIGRATION_ALLOWANCE]를 더합니다. Job 제한 시간(600초)보다 먼저 끊어 실패 원인을 놓치지 않게 합니다(S15P31A406-390).
     * - 주소 Application은 release의 Service가 생기기 전까지 잠깐 Degraded이므로(HTTPRoute가 가리킬 Service가 아직 없음), 바로 실패로 보지 않고
     *   시간 초과로만 실패로 봅니다.
     * - release Application도 새 pod가 startup·readiness probe를 기다리거나 앱 환경 변수 ExternalSecret이 아직 Secret을 만들지 못한 동안
     *   잠깐 Degraded일 수 있어(ExternalSecret은 Ready=False면 Degraded), 유예 안에서는 실패로 보지 않습니다(S15P31A406-372).
     */
    fun devDeployStage(
        app: App,
        deploymentId: DeploymentId,
    ): DevDeployStage? {
        if (!store.isEnabled || !argoCd.isEnabled) return null
        val directory = AppDirectory(app)
        val release = deploymentId.value
        // 웹훅이 커밋하지 않은 배포(공개 심사 중에 끝난 빌드, digest 없는 산출물)입니다.
        val created = store.findCreatingCommit(directory.releaseFile(release)) ?: return DevDeployStage.NOT_DEPLOYED
        // 다음 개발 배포로 바뀌어 release가 지워졌으면 지금 상태를 볼 수 없으므로, 커밋까지 됐던 것으로 성공이라고 봅니다.
        if (release !in Routing.parse(store.read(directory.routingFile)).releases) return DevDeployStage.SUCCEEDED

        val elapsed = Duration.between(created.committedAt, OffsetDateTime.now(clock))
        // 앱 DB를 쓰는 release는 PreSync 마이그레이션 Job이 실패하면 동기화 작업이 실패로 끝나고 Deployment가 바뀌지 않으므로 바로 실패입니다(ADR 0035 6절).
        val usesDatabase = ReleaseManifest.parse(store.read(directory.releaseFile(release)))?.database != null
        val grace = degradedGrace(usesDatabase)
        val states =
            listOf(directory.releaseApplication(release) to true, directory.routingApplication to false).map { (name, isRelease) ->
                val application = argoCd.findApplication(name)
                val reflected = application?.syncRevision?.let { store.isAncestor(created.sha, it) } == true
                val operationFailed =
                    usesDatabase &&
                        isRelease &&
                        application?.isOperationFailed == true &&
                        application.operationRevision?.let { store.isAncestor(created.sha, it) } == true
                when {
                    operationFailed -> DevDeployStage.FAILED
                    application == null || !reflected -> DevDeployStage.IN_PROGRESS
                    application.isDegraded && isRelease && elapsed > grace -> DevDeployStage.FAILED
                    application.isSynced && application.isHealthy -> DevDeployStage.SUCCEEDED
                    else -> DevDeployStage.IN_PROGRESS
                }
            }
        return when {
            DevDeployStage.FAILED in states -> DevDeployStage.FAILED
            states.all { it == DevDeployStage.SUCCEEDED } -> DevDeployStage.SUCCEEDED
            elapsed > syncTimeout(usesDatabase) -> DevDeployStage.FAILED
            else -> DevDeployStage.IN_PROGRESS
        }
    }

    /**
     * 환경 주소가 가리키는 release의 pod를 멈추거나(`replicas: 0`) 다시 켭니다(앱 차트 기본값). 운영 관리의 중지·재시작이 부릅니다.
     * 이미지·주소·release는 그대로 두므로 다시 켜면 같은 산출물로 뜹니다. 정적 앱은 pod가 없고, 주소가 없으면 할 일이 없어 아무것도 하지 않습니다.
     * 승격 직후처럼 개발·공개 주소가 같은 release를 가리키면 두 환경이 함께 멈추고 켜집니다. 이미 그 상태면 커밋하지 않습니다.
     *
     * 확인용 주소를 다시 켤 때는 마지막으로 정상 기동한 release([restartReleases])로 띄웁니다(S15P31A406-398). 지금 가리키는 release가 그것이
     * 아니면 그 release를 되살려 확인용 주소가 가리키게 하고(환경 변수는 지금 것), 지금 release는 같은 커밋에서 지웁니다. 그 release를 돌려줍니다.
     * 띄울 정상 release가 없으면 ERR-DEP-13(409)입니다.
     */
    fun setRunning(
        app: App,
        env: RouteEnv,
        running: Boolean,
    ): ReleaseManifest? {
        if (!store.isEnabled || app.type.isStatic) return null
        val directory = AppDirectory(app)
        val routingText = store.read(directory.routingFile)
        val routing = Routing.parse(routingText)
        val target = (if (env == RouteEnv.PROD) routing.prod else routing.dev) ?: return null
        if (running && env == RouteEnv.DEV) {
            val healthy = healthyDevRelease(app, directory, target.release) ?: throw BusinessException(ErrorCode.RESTART_RELEASE_NOT_FOUND)
            if (healthy.release != target.release) {
                return switchDevRelease(app, directory, routingText, healthy, replicas = null, action = "재시작")
            }
        }
        val path = directory.releaseFile(target.release)
        val text = store.read(path) ?: return null
        val current = ReleaseManifest.parse(text) ?: return null
        val updated = current.copy(replicas = if (running) null else 0)
        val action = if (running) "실행 재개" else "실행 정지"
        commitIfChanged(
            directory,
            "deploy: ${directory.name} ${env.name.lowercase()} $action ${target.release}",
            listOf(FileChange(path, updated.render(), text)),
        )
        return null
    }

    /**
     * 운영 관리 재시작(S15P31A406-398)이 환경마다 띄울 release입니다. 정적 앱이거나 저장소 설정이 없으면 비어 있고, 주소가 없는 환경은 빠집니다.
     * - 공개 주소는 승인 때 반영을 확인한 release만 가리키므로 지금 release를 띄웁니다.
     * - 확인용 주소는 마지막으로 정상 기동한 release([App.developHealthyDeploymentId])를 띄웁니다. 지운 release면 그 release를 만든 커밋에서 읽습니다.
     *   기록이 없는 앱(DB 변경 0014 전에 배포한 앱)은 지금 release가 실패로 끝난 최근 배포가 아니면 그 release를 띄웁니다.
     */
    fun restartReleases(app: App): Map<RouteEnv, RestartRelease> {
        if (!store.isEnabled || app.type.isStatic) return emptyMap()
        val directory = AppDirectory(app)
        val routing = Routing.parse(store.read(directory.routingFile))
        return buildMap {
            routing.dev?.let { put(RouteEnv.DEV, RestartRelease(it.release, healthyDevRelease(app, directory, it.release))) }
            routing.prod?.let {
                put(RouteEnv.PROD, RestartRelease(it.release, ReleaseManifest.parse(store.read(directory.releaseFile(it.release)))))
            }
        }
    }

    /**
     * 운영 관리 재시작·복구가 기동을 기다리는 동안 환경 주소의 release에서 기다려도 풀리지 않는 실패를 찾습니다(S15P31A406-398).
     * [since](작업 시작) 뒤에 실패한 앱 DB 마이그레이션 Job, [since] 뒤에 시작해 실패한 Argo CD 동기화 작업, 이미지를 받지 못하거나 계속 다시 시작하는
     * 앱 pod 순서로 보고 처음 찾은 원인을 돌려줍니다. 없거나 저장소·Argo CD 설정이 없으면 null입니다.
     */
    fun startupFailure(
        app: App,
        env: RouteEnv,
        since: OffsetDateTime,
    ): String? {
        if (!store.isEnabled || !argoCd.isEnabled || app.type.isStatic) return null
        val directory = AppDirectory(app)
        val routing = Routing.parse(store.read(directory.routingFile))
        val target = (if (env == RouteEnv.PROD) routing.prod else routing.dev) ?: return null
        return releaseStartupFailure(app, target.release, since)
    }

    /** [startupFailure]와 같은 기준으로 [release]에서 기다려도 풀리지 않는 실패를 찾습니다. 롤백(DEP-13)이 주소를 바꾸기 전 새 release를 볼 때도 씁니다. */
    fun releaseStartupFailure(
        app: App,
        release: String,
        since: OffsetDateTime,
    ): String? {
        if (!store.isEnabled || !argoCd.isEnabled || app.type.isStatic) return null
        val name = AppDirectory(app).releaseApplication(release)
        val job = argoCd.findJobContainer(name, migrationJobName(name), MIGRATE_CONTAINER)
        if (job != null && job.isFinished && !job.isSucceeded && job.startedAt?.isBefore(since) == false) {
            return "앱 DB 마이그레이션 Job이 실패했습니다(종료 코드 ${job.exitCode})."
        }
        val application = argoCd.findApplication(name)
        if (application != null && application.isOperationFailed && application.operationStartedAt?.isBefore(since) == false) {
            return "Argo CD 동기화가 실패했습니다." + (application.operationMessage?.let { " ${it.take(MESSAGE_LIMIT)}" } ?: "")
        }
        val pod = argoCd.findPodProblems(name).firstOrNull() ?: return null
        val what = if (pod.reason == "CrashLoopBackOff") "계속 다시 시작합니다" else "이미지를 받지 못합니다"
        return "앱 pod가 $what(${pod.reason}, ${pod.podName})."
    }

    /** 확인용 주소에서 띄울 정상 release입니다([restartReleases]). 없으면 null입니다. */
    private fun healthyDevRelease(
        app: App,
        directory: AppDirectory,
        current: String,
    ): ReleaseManifest? {
        val healthy =
            app.developHealthyDeploymentId
                ?: current.takeUnless { it == app.developDeploymentId && app.developDeployStatus != DevelopDeployStatus.SUCCEEDED }
                ?: return null
        val path = directory.releaseFile(healthy)
        store.read(path)?.let { return ReleaseManifest.parse(it) }
        // 주소가 가리키지 않아 지운 release는 그 release를 만든 커밋에서 읽습니다.
        val created = store.findCreatingCommit(path) ?: return null
        return ReleaseManifest.parse(store.readAt(path, created.sha))
    }

    /**
     * 확인용 주소가 [healthy]를 가리키게 하고 그 release의 pod 수를 [replicas](null이면 앱 차트 기본값, 0이면 멈춤)로 둡니다.
     * 지금 release는 공개 주소가 가리키지 않으면 지웁니다. [action]은 커밋 메시지에 남길 까닭입니다.
     */
    private fun switchDevRelease(
        app: App,
        directory: AppDirectory,
        routingText: String?,
        healthy: ReleaseManifest,
        replicas: Int?,
        action: String,
    ): ReleaseManifest {
        val path = directory.releaseFile(healthy.release)
        val text = store.read(path)
        val content = healthy.withEnv(currentEnv(app)).copy(replicas = replicas)
        val next = Routing.parse(routingText).copy(dev = RouteTarget(healthy.release))
        val changes =
            listOf(FileChange(directory.routingFile, next.render(), routingText), FileChange(path, content.render(), text)) +
                unreferencedReleases(directory, next)
        commitIfChanged(directory, "deploy: ${directory.name} dev $action 마지막 정상 release ${healthy.release}", changes)
        log.info("확인용 주소를 마지막으로 정상 기동한 release로 바꿉니다. app={} release={} action={}", directory.name, healthy.release, action)
        return content
    }

    /**
     * 운영 관리 「실패한 release 정리」(S15P31A406-399): 확인용 주소가 마지막으로 정상 기동한 release([restartReleases]와 같은 기준)가 아닌
     * release(실패한 확인용 배포)를 가리키면, 그 정상 release를 되살려(환경 변수는 지금 것) 확인용 주소가 가리키게 합니다.
     * 지금 release는 공개 주소가 가리키지 않으면 같은 커밋에서 지웁니다. 지금 release가 멈춰 있으면(`replicas: 0`, 중지된 앱) 되돌린 release도 멈춘 채로 둡니다.
     * [databaseUsable]은 되돌린 release를 띄울 때 그 release의 앱 DB를 쓸 수 있는지 묻습니다. 쓸 수 없으면 ERR-DEP-16(409)입니다.
     *
     * 정적 앱이거나 저장소 설정이 없거나 확인용 주소가 없으면 할 일이 없어 null입니다. 이미 정상 release를 가리키면 ERR-DEP-15(409),
     * 정상 release가 없으면 ERR-DEP-13(409)입니다.
     */
    fun revertDevRelease(
        app: App,
        databaseUsable: (ReleaseDatabase) -> Boolean,
    ): DevReleaseRevert? {
        if (!store.isEnabled || app.type.isStatic) return null
        val directory = AppDirectory(app)
        val routingText = store.read(directory.routingFile)
        val target = Routing.parse(routingText).dev ?: return null
        val healthy = healthyDevRelease(app, directory, target.release) ?: throw BusinessException(ErrorCode.RESTART_RELEASE_NOT_FOUND)
        if (healthy.release == target.release) throw BusinessException(ErrorCode.DEV_RELEASE_ALREADY_HEALTHY)
        val stopped = ReleaseManifest.parse(store.read(directory.releaseFile(target.release)))?.replicas == 0
        if (!stopped && healthy.database?.let(databaseUsable) == false) throw BusinessException(ErrorCode.DEV_RELEASE_DATABASE_MISSING)
        val content = switchDevRelease(app, directory, routingText, healthy, replicas = if (stopped) 0 else null, action = "실패한 release 정리")
        return DevReleaseRevert(target.release, content)
    }

    /**
     * 확인용 주소의 release가 떠 있는지(멈춤 `replicas: 0`이 아닌지)입니다. 중지된 앱의 공개 요청(DEP-02)이 중지 뒤 다시 배포했는지 보는 데 씁니다(S15P31A406-399).
     * 정적 앱이거나 저장소 설정이 없으면 pod가 없어 true, 확인용 주소가 없으면 false입니다.
     */
    fun isDevRunning(app: App): Boolean {
        if (!store.isEnabled || app.type.isStatic) return true
        val directory = AppDirectory(app)
        val target = Routing.parse(store.read(directory.routingFile)).dev ?: return false
        return ReleaseManifest.parse(store.read(directory.releaseFile(target.release)))?.replicas != 0
    }

    /**
     * 앱 환경 변수(ENV-02~04)를 바꾼 뒤, 개발·공개 주소가 가리키는 release의 `values.yaml`에 이름과 버전([env])을 적습니다.
     * 버전이 바뀌면 앱 차트가 새 이름의 Secret을 만들고 pod를 새 값으로 다시 띄웁니다. 변수를 모두 지웠으면 [env]가 null이고 항목을 지웁니다.
     * 다시 띄운 환경(주소가 있는 환경)을 돌려줍니다. 정적 앱이나 저장소 설정이 없으면 할 일이 없어 빈 집합입니다. 이미 같으면 커밋하지 않습니다.
     */
    fun applyEnv(
        app: App,
        env: AppEnvRelease?,
    ): Set<RouteEnv> {
        if (!store.isEnabled || app.type.isStatic) return emptySet()
        val directory = AppDirectory(app)
        val targets = runningTargets(directory)
        val changes =
            targets.values.distinct().mapNotNull { release ->
                val path = directory.releaseFile(release)
                val text = store.read(path) ?: return@mapNotNull null
                val current = ReleaseManifest.parse(text) ?: return@mapNotNull null
                FileChange(path, current.withEnv(env).render(), text)
            }
        commitIfChanged(directory, "deploy: ${directory.name} 환경 변수 반영 ${env?.version ?: "없음"}", changes)
        return targets.filterValues { release -> ReleaseManifest.parse(store.read(directory.releaseFile(release)))?.replicas != 0 }.keys
    }

    /** 지금 release가 떠 있는 환경(개발·공개 주소가 있는 환경)입니다. 환경 변수를 바꾸면 이 환경의 pod가 다시 뜹니다. */
    fun runningEnvs(app: App): Set<RouteEnv> =
        if (!store.isEnabled ||
            app.type.isStatic
        ) {
            emptySet()
        } else {
            runningTargets(AppDirectory(app))
                .filterValues { release ->
                    ReleaseManifest.parse(store.read(AppDirectory(app).releaseFile(release)))?.replicas != 0
                }.keys
        }

    private fun runningTargets(directory: AppDirectory): Map<RouteEnv, String> {
        val routing = Routing.parse(store.read(directory.routingFile))
        return listOfNotNull(routing.dev?.let { RouteEnv.DEV to it.release }, routing.prod?.let { RouteEnv.PROD to it.release }).toMap()
    }

    /**
     * 중단 복구에 필요한 DB 이름이다. 재시작이 실제로 띄울 release([restartReleases], 확인용 주소는 마지막 정상 release)의 DB이고,
     * dev/prod가 같은 DB를 쓰면 하나만 돌려준다.
     */
    fun databaseNames(app: App): List<String> =
        restartReleases(app)
            .values
            .mapNotNull { it.manifest?.database?.name }
            .distinct()

    /** 실행 정지 설정이 Argo CD에 반영됐는지 확인한다. DB를 지우기 전에 호출한다. */
    fun isStopped(app: App): Boolean {
        if (app.type.isStatic) return true
        check(store.isEnabled && argoCd.isEnabled) { "GitOps 실행 상태 확인 설정이 필요합니다" }
        val directory = AppDirectory(app)
        return runningTargets(directory).values.distinct().all { release ->
            val text = store.read(directory.releaseFile(release))
            val manifest = ReleaseManifest.parse(text) ?: return@all false
            if (manifest.replicas != 0) return@all false
            val application = argoCd.findApplication(directory.releaseApplication(release)) ?: return@all false
            val latest = store.findLatestCommit(directory.releaseFile(release)) ?: return@all false
            val revision = application.syncRevision ?: return@all false
            application.isSynced &&
                application.isHealthy &&
                !application.isOperationFailed &&
                application.operationPhase != "Running" &&
                store.isAncestor(latest.sha, revision)
        }
    }

    /** 새 release에 적을 지금의 환경 변수입니다. 저장소가 꺼져 있거나 변수가 없으면 null입니다. */
    private fun currentEnv(app: App): AppEnvRelease? =
        if (appEnvStore.isEnabled) AppEnvRelease.of(appEnvStore.list(checkNotNull(app.id))) else null

    /**
     * 앱 디렉터리(`apps/<도메인>-<프로젝트 ID>/`)를 통째로 지웁니다. Argo CD가 release·routing Application을 지우면서(prune) 개발·운영 pod와
     * 주소(HTTPRoute)도 사라지고, 두 주소 모두 404가 됩니다. 이미 지웠으면 커밋하지 않으므로 다시 불러도 안전합니다.
     * Argo CD는 자기가 만든 Namespace(`app-<프로젝트 ID>`)를 지우지 않으므로 Namespace는 남습니다(ADR 0014).
     */
    fun removeApp(app: App) {
        if (!store.isEnabled) return
        val directory = AppDirectory(app)
        val changes = store.listFiles(directory.path).map { path -> FileChange(path, null, store.read(path)) }
        commitIfChanged(directory, "deploy: ${directory.name} 앱 삭제", changes)
    }

    /** 개발·공개 주소가 가리키지 않는 release의 파일을 지웁니다. */
    private fun unreferencedReleases(
        directory: AppDirectory,
        routing: Routing,
    ): List<FileChange> =
        store
            .listFiles(directory.releasesPath)
            .filter { path -> path.removePrefix("${directory.releasesPath}/").substringBefore('/') !in routing.releases }
            .map { path -> FileChange(path, null, store.read(path)) }

    private fun commitIfChanged(
        directory: AppDirectory,
        message: String,
        changes: List<FileChange>,
    ): ManifestCommit? {
        if (changes.all { it.isNoop }) {
            log.info("배포 정의가 이미 같아 커밋하지 않습니다. app={}", directory.name)
            return null
        }
        val commit = store.commit(message, changes)
        log.info("배포 정의를 커밋했습니다. app={} commit={} message={}", directory.name, commit.sha, message)
        // 기다리지 않고 바로 다시 읽게 합니다. 새 release Application은 ApplicationSet이 저장소를 다시 읽을 때 생깁니다.
        argoCd.refresh(directory.routingApplication)
        // 이미 있는 release의 값을 바꿨으면 그 release Application도 다시 읽게 합니다. 요청하지 않으면 Argo CD의 주기(운영 기본 3분)를
        // 기다려, 공개 승인에서 데이터 설정을 받은 pod가 그만큼 늦게 뜹니다(S15P31A406-564).
        changes
            .filter { it.previous != null && it.content != null && !it.isNoop }
            .mapNotNull { directory.releaseOf(it.path) }
            .distinct()
            .forEach { argoCd.refresh(directory.releaseApplication(it)) }
        return commit
    }

    companion object {
        /** 앱 차트의 마이그레이션 Job에서 Flyway를 돌리는 컨테이너 이름입니다(크기 확인 단계가 있으면 initContainer). */
        const val MIGRATE_CONTAINER = "migrate"

        /** 앱 차트의 마이그레이션 Job 이름 `<Helm release 이름>-migrate`(63자에서 자름)입니다. Helm release 이름은 release Application 이름과 같습니다. */
        fun migrationJobName(releaseApplication: String): String = "$releaseApplication-migrate".take(63).trimEnd('-')

        /** 기동 실패 원인에 넣는 Argo CD 메시지의 최대 길이입니다. */
        const val MESSAGE_LIMIT = 500

        /** 커밋 뒤 이 시간 안에 반영되지 않으면 개발 배포를 실패로 봅니다. */
        val SYNC_TIMEOUT: Duration = Duration.ofMinutes(10)

        /**
         * 커밋 뒤 이 시간 안의 release Degraded는 준비 중으로 봅니다. 앱 차트의 startupProbe가 기다리는 최대 시간(5초 × 60번)과 같게 둡니다.
         * 지나도 Degraded면 실패입니다.
         */
        val DEGRADED_GRACE: Duration = Duration.ofMinutes(5)

        /**
         * 앱 DB를 쓰는 release가 더 기다리는 시간입니다. 앱 차트 마이그레이션 Job의 제한 시간(`activeDeadlineSeconds: 600`)에
         * Argo CD가 release Application을 만들고 Job을 띄우는 시간 2분을 더했습니다.
         */
        val MIGRATION_ALLOWANCE: Duration = Duration.ofMinutes(12)

        fun degradedGrace(usesDatabase: Boolean): Duration = if (usesDatabase) DEGRADED_GRACE.plus(MIGRATION_ALLOWANCE) else DEGRADED_GRACE

        fun syncTimeout(usesDatabase: Boolean): Duration = if (usesDatabase) SYNC_TIMEOUT.plus(MIGRATION_ALLOWANCE) else SYNC_TIMEOUT
    }
}

/**
 * 실패한 확인용 배포를 되돌린 결과입니다. [release]·[reference]는 다시 개발 주소가 가리키는 release와 그 산출물이고,
 * 이전 release가 없어 개발 주소를 비웠으면 null입니다. [commit]은 되돌린 커밋이고, 이미 같아 커밋하지 않았으면 null입니다.
 */
data class DevReleaseRollback(
    val release: String?,
    val reference: String?,
    val commit: ManifestCommit?,
)

/**
 * 「실패한 release 정리」 결과입니다([DeployManifestService.revertDevRelease]). [revertedFrom]은 정리한(실패한) release이고,
 * [manifest]는 확인용 주소가 다시 가리키는 마지막 정상 release입니다.
 */
data class DevReleaseRevert(
    val revertedFrom: String,
    val manifest: ReleaseManifest,
)

/**
 * 공개 승인 전환에서 release 반영 상태입니다. [migrated]는 PreSync 마이그레이션 Job이 끝났는지, [healthy]는 새 pod까지 떴는지,
 * [failed]는 동기화 작업이 실패했는지(마이그레이션 실패)입니다. [job]은 그 커밋 뒤에 시작한 마이그레이션 Job입니다.
 */
data class PromotionRollout(
    val migrated: Boolean,
    val healthy: Boolean,
    val failed: Boolean = false,
    val job: JobContainerState? = null,
)

/**
 * 재시작할 때 환경 하나에 띄울 release입니다([DeployManifestService.restartReleases]). [current]는 지금 주소가 가리키는 release이고,
 * [manifest]는 띄울 release입니다. 띄울 정상 release가 없으면 [manifest]가 null입니다.
 */
data class RestartRelease(
    val current: String,
    val manifest: ReleaseManifest?,
)

/** 개발 배포 단계(Argo CD 반영)의 결과입니다. */
enum class DevDeployStage {
    /** 배포 정의를 커밋하지 않았습니다. */
    NOT_DEPLOYED,
    IN_PROGRESS,
    SUCCEEDED,
    FAILED,
}
