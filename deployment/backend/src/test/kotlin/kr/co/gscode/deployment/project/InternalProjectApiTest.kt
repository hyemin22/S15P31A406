package kr.co.gscode.deployment.project

import jakarta.persistence.EntityManager
import kr.co.gscode.common.auth.PlatformRole
import kr.co.gscode.common.auth.TestPlatformJwts
import kr.co.gscode.deployment.IntegrationTest
import kr.co.gscode.deployment.TestInternalTokens
import kr.co.gscode.deployment.argocd.FakeArgoCdClient
import kr.co.gscode.deployment.argocd.PodProblem
import kr.co.gscode.deployment.gitlab.FakeGitLabClient
import kr.co.gscode.deployment.gitlab.GitLabAccessLevel
import kr.co.gscode.deployment.jenkins.FakeJenkinsClient
import kr.co.gscode.deployment.jenkins.PipelineReport
import kr.co.gscode.deployment.jenkins.PipelineRun
import kr.co.gscode.deployment.jenkins.PipelineStatus
import kr.co.gscode.deployment.manifest.AppDirectory
import kr.co.gscode.deployment.manifest.FakeDeployManifestStore
import kr.co.gscode.deployment.manifest.FileChange
import kr.co.gscode.deployment.project.domain.App
import org.hamcrest.Matchers.contains
import org.hamcrest.Matchers.nullValue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.http.HttpHeaders
import org.springframework.http.MediaType
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.MockMvcResultMatchersDsl
import org.springframework.test.web.servlet.ResultActionsDsl
import org.springframework.test.web.servlet.delete
import org.springframework.test.web.servlet.get
import org.springframework.test.web.servlet.patch
import org.springframework.test.web.servlet.post
import org.springframework.test.web.servlet.put
import org.springframework.transaction.annotation.Transactional
import java.time.OffsetDateTime
import kotlin.test.assertEquals

/** 운영 관리가 부르는 프로젝트 내부 API(S15P31A406-237) 통합 테스트입니다. 서비스 토큰으로만 열리는지도 확인합니다. */
@IntegrationTest
@Transactional
class InternalProjectApiTest(
    @Autowired private val mockMvc: MockMvc,
    @Autowired private val jdbcTemplate: JdbcTemplate,
    @Autowired private val gitLab: FakeGitLabClient,
    @Autowired private val entityManager: EntityManager,
    @Autowired private val manifests: FakeDeployManifestStore,
    @Autowired private val jenkins: FakeJenkinsClient,
    @Autowired private val argoCd: FakeArgoCdClient,
) {
    private var adminId = 0L
    private var ownerId = 0L
    private var nextOwnerId = 0L
    private var templateId = 0L

    @BeforeEach
    fun setUp() {
        gitLab.reset()
        manifests.reset()
        jenkins.reset()
        argoCd.reset()
        adminId = insertMember("관리자", "ADMIN")
        ownerId = insertMember("김현업", "DEVELOPER")
        nextOwnerId = insertMember("박담당", "DEVELOPER")
        templateId = queryForId("INSERT INTO template (name, repo_url) VALUES ('fullstack', 'test/fullstack') RETURNING template_id")
    }

    @Test
    fun `배포 정보는 운영 배포를 마지막 승인 시각으로, 개발 배포는 시각 없이 주고 백엔드 앱만 상한을 준다`() {
        val fullstack = insertApp("app-full", "FE_BE", status = "OPERATING", developImage = "img:dev", deployImage = "img:prod")
        insertPublishRequest(fullstack, "APPROVED", "2026-10-20T10:00:00+09:00")
        insertPublishRequest(fullstack, "APPROVED", "2026-10-25T09:30:00+09:00")
        insertPublishRequest(fullstack, "CHANGE_REQUIRED", "2026-10-27T09:00:00+09:00")
        val static = insertApp("app-static", "STATIC_WEBSITE", developImage = "img:static")
        val notDeployed = insertApp("app-new", "FE_BE_DB")

        deployInfo("$notDeployed,$static,$fullstack,999").andExpect {
            status { isOk() }
            jsonPath("$.data[*].projectId") { value(contains(fullstack.toInt(), static.toInt(), notDeployed.toInt())) }
            jsonPath("$.data[0].environments[0].env") { value("PROD") }
            jsonPath("$.data[0].environments[0].lastDeployedAt") { value("2026-10-25T09:30:00+09:00") }
            jsonPath("$.data[0].environments[1].env") { value("DEV") }
            jsonPath("$.data[0].environments[1].lastDeployedAt") { value(nullValue()) }
            jsonPath("$.data[0].limits.cpuMillicores") { value(500) }
            jsonPath("$.data[0].limits.memoryMiB") { value(512) }
            jsonPath("$.data[1].environments[*].env") { value(contains("DEV")) }
            jsonPath("$.data[1].limits") { value(nullValue()) }
            jsonPath("$.data[2].environments") { isEmpty() }
            jsonPath("$.data[2].limits.cpuMillicores") { value(500) }
        }
    }

    @Test
    fun `배포 정보는 앱을 1개 이상 100개 이하로 묻는다`() {
        deployInfo((1..101).joinToString(",")).andExpect { error(400, "ERR-COMMON-01") }
        deployInfo("").andExpect { error(400, "ERR-COMMON-01") }
    }

    @Test
    fun `담당자를 바꾸면 새 담당자를 저장소에 개발자로 초대한다`() {
        val appId = insertApp("app-owner", "FE_BE", repoUrl = "gscode-apps/app-owner")
        gitLab.addProject("gscode-apps/app-owner")

        changeOwner(appId, nextOwnerId).andExpect { status { isNoContent() } }

        assertEquals(nextOwnerId, ownerOf(appId))
        assertEquals(
            listOf(FakeGitLabClient.Invitation("gscode-apps/app-owner", "박담당@example.com", GitLabAccessLevel.DEVELOPER)),
            gitLab.invitations.toList(),
        )
    }

    @Test
    fun `이미 그 담당자면 아무것도 하지 않는다`() {
        val appId = insertApp("app-same", "FE_BE", repoUrl = "gscode-apps/app-same")

        changeOwner(appId, ownerId).andExpect { status { isNoContent() } }

        assertEquals(ownerId, ownerOf(appId))
        assertEquals(emptyList(), gitLab.invitations.toList())
    }

    @Test
    fun `저장소 초대가 실패하면 담당자를 바꾸지 않고 502다`() {
        val appId = insertApp("app-fail", "FE_BE", repoUrl = "gscode-apps/app-fail")
        gitLab.failOnInvite = true

        changeOwner(appId, nextOwnerId).andExpect { error(502, "ERR-COMMON-07") }

        assertEquals(ownerId, ownerOf(appId))
    }

    @Test
    fun `없는 회원이나 퇴사자는 400, 없거나 폐기된 앱은 404다`() {
        val appId = insertApp("app-check", "FE_BE")
        val disposed = insertApp("app-gone", "FE_BE", status = "DISPOSED")
        jdbcTemplate.update("UPDATE member SET status = 'INACTIVE' WHERE member_id = ?", nextOwnerId)

        changeOwner(appId, 999).andExpect {
            error(400, "ERR-COMMON-01")
            jsonPath("$.error.fields[0].field") { value("ownerId") }
        }
        changeOwner(appId, nextOwnerId).andExpect { error(400, "ERR-COMMON-01") }
        changeOwner(999, ownerId).andExpect { error(404, "ERR-PROJ-01") }
        changeOwner(disposed, ownerId).andExpect { error(404, "ERR-PROJ-01") }
        assertEquals(ownerId, ownerOf(appId))
    }

    @Test
    fun `실행을 멈추면 운영 주소의 release에 replicas 0을 커밋하고, 없는 앱은 404다`() {
        val appId = insertApp("app-run", "FE_BE", status = "OPERATING", developImage = "img:dev", deployImage = "img:prod")
        manifests.enabled = true
        val directory = "apps/app-run-$appId"
        manifests.files["$directory/routing.yaml"] = "prod:\n  release: $appId-r1\n"
        manifests.files["$directory/releases/$appId-r1/values.yaml"] =
            "release: $appId-r1\nnamespace: app-$appId\nimage: img@sha256:${"a".repeat(64)}\n"

        execution(appId, "PROD", running = false).andExpect { status { isNoContent() } }

        assertEquals(
            "release: $appId-r1\nnamespace: app-$appId\nimage: img@sha256:${"a".repeat(64)}\nreplicas: 0\n",
            manifests.files["$directory/releases/$appId-r1/values.yaml"],
        )
        execution(999, "PROD", running = false).andExpect { error(404, "ERR-PROJ-01") }
        execution(appId, "STAGE", running = false).andExpect { error(400, "ERR-COMMON-01") }
    }

    @Test
    fun `확인용 주소를 다시 켜면 마지막으로 정상 기동한 release로 띄우고 개발 배포 이미지를 그 release로 맞춘다`() {
        val appId = insertApp("app-again", "FE_BE", status = "STOPPED", developImage = "img@sha256:${"b".repeat(64)}")
        manifests.enabled = true
        val directory = "apps/app-again-$appId"
        val good = "release: $appId-r1\nnamespace: app-$appId\nimage: img@sha256:${"a".repeat(64)}\n"
        val failed = "release: $appId-r2\nnamespace: app-$appId\nimage: img@sha256:${"b".repeat(64)}\nreplicas: 0\n"
        manifests.commit("deploy r1", listOf(FileChange("$directory/releases/$appId-r1/values.yaml", good, null)))
        // 다음 확인용 배포가 이전 release를 지웠습니다.
        manifests.commit(
            "deploy r2",
            listOf(
                FileChange("$directory/routing.yaml", "dev:\n  release: $appId-r2\n", null),
                FileChange("$directory/releases/$appId-r1/values.yaml", null, good),
                FileChange("$directory/releases/$appId-r2/values.yaml", failed, null),
            ),
        )
        jdbcTemplate.update(
            "UPDATE app SET develop_deployment_id = ?, develop_deploy_status = 'FAILED', develop_healthy_deployment_id = ? WHERE app_id = ?",
            "$appId-r2",
            "$appId-r1",
            appId,
        )

        restartCheck(appId).andExpect {
            status { isOk() }
            jsonPath("$.data.length()") { value(0) }
        }
        execution(appId, "DEV", running = true).andExpect { status { isNoContent() } }

        assertEquals("dev:\n  release: $appId-r1\n", manifests.files["$directory/routing.yaml"])
        assertEquals(good, manifests.files["$directory/releases/$appId-r1/values.yaml"])
        assertEquals(null, manifests.files["$directory/releases/$appId-r2/values.yaml"])
        entityManager.flush()
        assertEquals(
            "img@sha256:${"a".repeat(64)}",
            jdbcTemplate.queryForObject("SELECT develop_image_name FROM app WHERE app_id = $appId", String::class.java),
        )
    }

    @Test
    fun `재시작 전 점검은 정상 release가 없거나 앱 DB release의 DB·마이그레이션 전용 실행이 없으면 이유와 할 일을 준다`() {
        val failedApp = insertApp("app-failed", "FE_BE", status = "STOPPED")
        val dbApp = insertApp("app-db", "FE_BE", status = "STOPPED", repoUrl = "team/app-db")
        manifests.enabled = true
        manifests.files["apps/app-failed-$failedApp/routing.yaml"] = "dev:\n  release: $failedApp-r1\n"
        manifests.files["apps/app-failed-$failedApp/releases/$failedApp-r1/values.yaml"] =
            "release: $failedApp-r1\nnamespace: app-$failedApp\nimage: img@sha256:${"a".repeat(64)}\n"
        jdbcTemplate.update(
            "UPDATE app SET develop_deployment_id = ?, develop_deploy_status = 'FAILED' WHERE app_id = ?",
            "$failedApp-r1",
            failedApp,
        )

        restartCheck(failedApp).andExpect {
            status { isOk() }
            jsonPath("$.data[0].env") { value("DEV") }
            jsonPath("$.data[0].action") { value("확인용 배포를 다시 해야 합니다.") }
        }
        execution(failedApp, "DEV", running = true).andExpect { error(409, "ERR-DEP-13") }

        // 앱 DB release: 테스트 DB가 지워졌고(DROPPED), 빌드한 커밋을 아직 모릅니다.
        val image = "img@sha256:${"c".repeat(64)}"
        val dropped =
            jdbcTemplate.queryForObject(
                "INSERT INTO app_database (app_id, env, status, dropped_at) VALUES (?, 'DEV', 'DROPPED', now()) RETURNING name",
                String::class.java,
                dbApp,
            )
        putDatabaseRelease(dbApp, image, dropped)
        restartCheck(dbApp).andExpect {
            jsonPath("$.data.length()") { value(2) }
            jsonPath("$.data[0].action") { value("확인용 배포를 다시 해 테스트 DB를 새로 만들어야 합니다.") }
            jsonPath("$.data[1].reason") {
                value("release $dbApp-r1를 빌드한 커밋을 찾지 못해 앱 DB 마이그레이션 전용 실행을 지원하는지 확인할 수 없습니다.")
            }
        }

        // 빌드한 커밋의 gscode.yaml에 마이그레이션 전용 실행 표시가 없습니다.
        gitLab.addProject("team/app-db")
        gitLab.putFile("team/app-db", "gscode.yaml", "type: fullstack\n")
        jenkins.putRun(
            "app-db-$dbApp",
            "$dbApp-r1",
            PipelineRun(PipelineStatus.SUCCEEDED, report = PipelineReport(commitSha = "abc1234", imageName = image)),
        )
        restartCheck(dbApp).andExpect {
            jsonPath("$.data[1].action") { value("저장소를 표준 템플릿으로 갱신한 뒤 확인용 배포를 다시 해야 합니다.") }
        }

        val active =
            jdbcTemplate.queryForObject(
                "INSERT INTO app_database (app_id, env, status) VALUES (?, 'DEV', 'ACTIVE') RETURNING name",
                String::class.java,
                dbApp,
            )
        putDatabaseRelease(dbApp, image, active)
        gitLab.putFile("team/app-db", "gscode.yaml", FakeGitLabClient.MANIFEST_WITH_MIGRATE_ONLY)
        restartCheck(dbApp).andExpect { jsonPath("$.data.length()") { value(0) } }
        restartCheck(999).andExpect { error(404, "ERR-PROJ-01") }
    }

    @Test
    fun `공개 승인한 앱 DB를 전환하는 중이면 재시작 전 점검이 막는다`() {
        val appId = insertApp("app-promoting", "FE_BE", status = "STOPPED")
        restartCheck(appId).andExpect { jsonPath("$.data.length()") { value(0) } }

        jdbcTemplate.update(
            "INSERT INTO publish_request (app_id, requester_id, image_name, change_log, status, closed_at, " +
                "promotion_step, promotion_step_at) VALUES (?, ?, 'img:1', '변경', 'PROMOTING', now(), 'MIGRATE', now())",
            appId,
            ownerId,
        )
        restartCheck(appId).andExpect {
            jsonPath("$.data.length()") { value(1) }
            jsonPath("$.data[0].env") { value("PROD") }
            jsonPath("$.data[0].reason") { value("공개 승인한 앱 DB를 전환하는 중입니다.") }
            jsonPath("$.data[0].action") { value("전환이 끝난 뒤 앱 상태를 확인해야 합니다.") }
        }
    }

    @Test
    fun `관리자가 중단한 앱은 중단 뒤에 시작한 확인용 배포가 정상으로 떠야 재시작 전 점검을 통과한다`() {
        val appId = insertApp("app-fix", "FE_BE", status = "STOPPED")
        manifests.enabled = true
        val directory = "apps/app-fix-$appId"
        manifests.files["$directory/routing.yaml"] = "dev:\n  release: $appId-r1\n"
        manifests.files["$directory/releases/$appId-r1/values.yaml"] =
            "release: $appId-r1\nnamespace: app-$appId\nimage: img@sha256:${"a".repeat(64)}\nreplicas: 0\n"
        jdbcTemplate.update(
            "UPDATE app SET develop_deployment_id = ?, develop_deploy_status = 'SUCCEEDED', develop_healthy_deployment_id = ? WHERE app_id = ?",
            "$appId-r1",
            "$appId-r1",
            appId,
        )
        jenkins.putRun("app-fix-$appId", "$appId-r1", PipelineRun(PipelineStatus.SUCCEEDED, startedAt = OffsetDateTime.now().minusDays(3)))
        // 자동 중단(수행자 없음)은 다시 배포하지 않아도 재시작할 수 있습니다.
        jdbcTemplate.update("INSERT INTO lifecycle_event (app_id, event_type) VALUES (?, 'STOPPED')", appId)
        restartCheck(appId).andExpect { jsonPath("$.data.length()") { value(0) } }

        // 관리자가 중단하면 중단 전 release로는 재시작하지 않습니다.
        jdbcTemplate.update("INSERT INTO lifecycle_event (app_id, event_type, actor_id) VALUES (?, 'STOPPED', ?)", appId, adminId)
        restartCheck(appId).andExpect {
            jsonPath("$.data.length()") { value(1) }
            jsonPath("$.data[0].env") { value("DEV") }
            jsonPath("$.data[0].reason") { value("관리자가 중단한 뒤 확인용 주소에서 정상으로 뜬 확인용 배포가 없습니다.") }
            jsonPath("$.data[0].action") { value("담당자가 문제를 고쳐 확인용 배포를 성공시킨 뒤 재시작해야 합니다.") }
        }

        // 담당자가 중단 뒤에 고쳐 배포한 release가 정상으로 뜨면 통과합니다.
        manifests.files["$directory/routing.yaml"] = "dev:\n  release: $appId-r2\n"
        manifests.files["$directory/releases/$appId-r2/values.yaml"] =
            "release: $appId-r2\nnamespace: app-$appId\nimage: img@sha256:${"b".repeat(64)}\n"
        jdbcTemplate.update(
            "UPDATE app SET develop_deployment_id = ?, develop_healthy_deployment_id = ? WHERE app_id = ?",
            "$appId-r2",
            "$appId-r2",
            appId,
        )
        entityManager.clear()
        jenkins.putRun(
            "app-fix-$appId",
            "$appId-r2",
            PipelineRun(PipelineStatus.SUCCEEDED, startedAt = OffsetDateTime.now().plusMinutes(1)),
        )
        restartCheck(appId).andExpect { jsonPath("$.data.length()") { value(0) } }
    }

    @Test
    fun `실패한 release 정리는 확인용 주소를 마지막 정상 release로 되돌리고 개발 배포 이미지를 맞춘다`() {
        val appId = insertApp("app-rev", "FE_BE", developImage = "img@sha256:${"b".repeat(64)}")
        manifests.enabled = true
        val directory = "apps/app-rev-$appId"
        val good = "release: $appId-r1\nnamespace: app-$appId\nimage: img@sha256:${"a".repeat(64)}\n"
        val failed = "release: $appId-r2\nnamespace: app-$appId\nimage: img@sha256:${"b".repeat(64)}\n"
        manifests.commit("deploy r1", listOf(FileChange("$directory/releases/$appId-r1/values.yaml", good, null)))
        manifests.commit(
            "deploy r2",
            listOf(
                FileChange("$directory/routing.yaml", "dev:\n  release: $appId-r2\n", null),
                FileChange("$directory/releases/$appId-r1/values.yaml", null, good),
                FileChange("$directory/releases/$appId-r2/values.yaml", failed, null),
            ),
        )
        jdbcTemplate.update(
            "UPDATE app SET develop_deployment_id = ?, develop_deploy_status = 'FAILED', develop_healthy_deployment_id = ? WHERE app_id = ?",
            "$appId-r2",
            "$appId-r1",
            appId,
        )

        revert(appId).andExpect {
            status { isOk() }
            jsonPath("$.data.revertedFrom") { value("$appId-r2") }
            jsonPath("$.data.revertedTo") { value("$appId-r1") }
        }

        assertEquals("dev:\n  release: $appId-r1\n", manifests.files["$directory/routing.yaml"])
        assertEquals(good, manifests.files["$directory/releases/$appId-r1/values.yaml"])
        assertEquals(null, manifests.files["$directory/releases/$appId-r2/values.yaml"])
        entityManager.flush()
        assertEquals(
            "img@sha256:${"a".repeat(64)}",
            jdbcTemplate.queryForObject("SELECT develop_image_name FROM app WHERE app_id = $appId", String::class.java),
        )
        // 이미 정상 release를 가리키면 정리할 것이 없습니다.
        revert(appId).andExpect { error(409, "ERR-DEP-15") }
    }

    @Test
    fun `실패한 release 정리는 멈춘 release를 멈춘 채로 되돌리고 작업·심사 중이거나 정상 release가 없으면 거절한다`() {
        val appId = insertApp("app-halt", "FE_BE", status = "STOPPED")
        manifests.enabled = true
        val directory = "apps/app-halt-$appId"
        manifests.files["$directory/routing.yaml"] = "dev:\n  release: $appId-r2\n"
        manifests.files["$directory/releases/$appId-r1/values.yaml"] =
            "release: $appId-r1\nnamespace: app-$appId\nimage: img@sha256:${"a".repeat(64)}\n"
        manifests.files["$directory/releases/$appId-r2/values.yaml"] =
            "release: $appId-r2\nnamespace: app-$appId\nimage: img@sha256:${"b".repeat(64)}\nreplicas: 0\n"
        jdbcTemplate.update(
            "UPDATE app SET develop_deployment_id = ?, develop_deploy_status = 'FAILED' WHERE app_id = ?",
            "$appId-r2",
            appId,
        )
        // 정상 release 기록이 없고 지금 release가 실패한 최근 배포입니다.
        revert(appId).andExpect { error(409, "ERR-DEP-13") }

        jdbcTemplate.update("UPDATE app SET develop_healthy_deployment_id = ? WHERE app_id = ?", "$appId-r1", appId)
        jdbcTemplate.update("INSERT INTO lifecycle_event (app_id, event_type) VALUES (?, 'RESTART_STARTED')", appId)
        entityManager.clear()
        revert(appId).andExpect { error(409, "ERR-SVC-01") }

        jdbcTemplate.update(
            "INSERT INTO lifecycle_event (app_id, event_type, failed_step) VALUES (?, 'RESTART_FAILED', 'STARTUP_TIMEOUT')",
            appId,
        )
        insertPublishRequest(appId, "PENDING", null)
        revert(appId).andExpect { error(409, "ERR-DEP-08") }

        jdbcTemplate.update("DELETE FROM publish_request WHERE app_id = ?", appId)
        revert(appId).andExpect { status { isOk() } }
        assertEquals(
            "release: $appId-r1\nnamespace: app-$appId\nimage: img@sha256:${"a".repeat(64)}\nreplicas: 0\n",
            manifests.files["$directory/releases/$appId-r1/values.yaml"],
        )
        revert(999).andExpect { error(404, "ERR-PROJ-01") }
    }

    @Test
    fun `중단 백업이 있으면 중단 때 지운 앱 DB는 재시작이 복원하므로 재시작 전 점검이 막지 않는다`() {
        val appId = insertApp("app-db", "FE_BE", status = "STOPPED", repoUrl = "team/app-db")
        manifests.enabled = true
        val image = "img@sha256:${"d".repeat(64)}"
        val dropped =
            jdbcTemplate.queryForObject(
                "INSERT INTO app_database (app_id, env, status, dropped_at) VALUES (?, 'DEV', 'DROPPED', now()) RETURNING name",
                String::class.java,
                appId,
            )
        putDatabaseRelease(appId, image, dropped)
        gitLab.addProject("team/app-db")
        gitLab.putFile("team/app-db", "gscode.yaml", FakeGitLabClient.MANIFEST_WITH_MIGRATE_ONLY)
        jenkins.putRun(
            "app-db-$appId",
            "$appId-r1",
            PipelineRun(PipelineStatus.SUCCEEDED, report = PipelineReport(commitSha = "abc1234", imageName = image)),
        )
        // 이전 정책으로 중단해 중단 백업이 없으면 지운 DB를 되살릴 수 없다.
        restartCheck(appId).andExpect { jsonPath("$.data.length()") { value(1) } }

        jdbcTemplate.update(
            "INSERT INTO lifecycle_event (app_id, event_type, backup_key) VALUES (?, 'STOPPED', ?)",
            appId,
            "stopped/$appId/1.dump",
        )
        restartCheck(appId).andExpect { jsonPath("$.data.length()") { value(0) } }
    }

    @Test
    fun `기동 실패 감지는 작업 시작 뒤 주소의 release에서 생긴 실패 원인을 주고, 없으면 null이다`() {
        val appId = insertApp("app-boot", "FE_BE", status = "STOPPED")
        manifests.enabled = true
        argoCd.enabled = true
        manifests.files["apps/app-boot-$appId/routing.yaml"] = "dev:\n  release: $appId-r1\n"
        startupFailure(appId, "DEV").andExpect {
            status { isOk() }
            jsonPath("$.data.reason") { value(nullValue()) }
        }

        val application = AppDirectory(entityManager.find(App::class.java, appId)).releaseApplication("$appId-r1")
        argoCd.podProblems[application] = listOf(PodProblem("pod-1", "CrashLoopBackOff"))
        startupFailure(appId, "DEV").andExpect {
            jsonPath("$.data.reason") { value("앱 pod가 계속 다시 시작합니다(CrashLoopBackOff, pod-1).") }
        }
    }

    @Test
    fun `실행 자원을 지우면 앱 디렉터리를 지우고 다시 불러도 성공한다`() {
        val appId = insertApp("app-res", "FE_BE", status = "STOPPED")
        manifests.enabled = true
        manifests.files["apps/app-res-$appId/app.yaml"] = "x"

        deleteResources(appId).andExpect { status { isNoContent() } }
        deleteResources(appId).andExpect { status { isNoContent() } }

        assertEquals(emptyList(), manifests.files.keys.filter { it.startsWith("apps/app-res-$appId/") })
        assertEquals(1, manifests.commits.size)
    }

    @Test
    fun `비활성 앱의 실행 자원도 지운다(운영 관리 최종 정리)`() {
        val appId = insertApp("app-purge", "FE_BE", status = "DISPOSED")
        manifests.enabled = true
        manifests.files["apps/app-purge-$appId/app.yaml"] = "x"

        deleteResources(appId).andExpect { status { isNoContent() } }
        deleteResources(999).andExpect { error(404, "ERR-PROJ-01") }

        assertEquals(emptyList(), manifests.files.keys.filter { it.startsWith("apps/app-purge-$appId/") })
    }

    @Test
    fun `승인 대기 요청을 취소로 끝내고, 대기 요청이 없어도 성공한다`() {
        val appId = insertApp("app-review", "FE_BE")
        insertPublishRequest(appId, "PENDING", null)

        cancelReview(appId).andExpect { status { isNoContent() } }
        cancelReview(appId).andExpect { status { isNoContent() } }

        entityManager.flush()
        assertEquals(
            listOf("CANCELED" to true),
            jdbcTemplate.query("SELECT status::text, closed_at IS NOT NULL FROM publish_request WHERE app_id = ?", { rs, _ ->
                rs.getString(1) to rs.getBoolean(2)
            }, appId),
        )
    }

    @Test
    fun `서비스 토큰이 아니면 401이다`() {
        val appId = insertApp("app-auth", "FE_BE")

        mockMvc.get("/internal/v1/projects/deploy-info?projectIds=$appId").andExpect { error(401, "ERR-COMMON-02") }
        mockMvc
            .get("/internal/v1/projects/deploy-info?projectIds=$appId") {
                header(HttpHeaders.AUTHORIZATION, TestPlatformJwts.bearer(adminId, setOf(PlatformRole.ADMIN)))
            }.andExpect { error(401, "ERR-COMMON-02") }
        mockMvc
            .patch("/internal/v1/projects/$appId/owner") {
                header(HttpHeaders.AUTHORIZATION, TestPlatformJwts.bearer(adminId, setOf(PlatformRole.ADMIN)))
                contentType = MediaType.APPLICATION_JSON
                content = """{"ownerId": $nextOwnerId}"""
            }.andExpect { error(401, "ERR-COMMON-02") }
        assertEquals(ownerId, ownerOf(appId))
    }

    @Test
    fun `앱 Lifecycle 내부 변경 API는 관리자 JWT나 무인증 요청을 받지 않는다`() {
        for (suffix in listOf("quiesce", "database/delete", "database/restore")) {
            mockMvc
                .post("/internal/v1/projects/999/$suffix") {
                    contentType = MediaType.APPLICATION_JSON
                    content = "{}"
                }.andExpect { error(401, "ERR-COMMON-02") }
            mockMvc
                .post("/internal/v1/projects/999/$suffix") {
                    header(HttpHeaders.AUTHORIZATION, TestPlatformJwts.bearer(adminId, setOf(PlatformRole.ADMIN)))
                    contentType = MediaType.APPLICATION_JSON
                    content = "{}"
                }.andExpect { error(401, "ERR-COMMON-02") }
        }
        mockMvc.delete("/internal/v1/projects/999/purge").andExpect { error(401, "ERR-COMMON-02") }
    }

    @Test
    fun `앱 Lifecycle 내부 요청에는 시작 이벤트 ID와 복구 백업 키가 필요하다`() {
        mockMvc
            .post("/internal/v1/projects/999/quiesce") {
                header(HttpHeaders.AUTHORIZATION, "Bearer ${TestInternalTokens.ops}")
            }.andExpect { status { isBadRequest() } }
        mockMvc
            .post("/internal/v1/projects/999/database/restore") {
                header(HttpHeaders.AUTHORIZATION, "Bearer ${TestInternalTokens.ops}")
                header("X-Operation-Id", "1")
                contentType = MediaType.APPLICATION_JSON
                content = "{}"
            }.andExpect { error(400, "ERR-COMMON-01") }
    }

    @Test
    fun `이전 시작 이벤트로 실행을 변경하거나 심사를 취소하지 못한다`() {
        val appId = insertApp("stale-request", "FE_BE")
        val eventId =
            queryForId("INSERT INTO lifecycle_event(app_id,event_type) VALUES ($appId,'STOP_STARTED') RETURNING lifecycle_event_id")
        mockMvc
            .put("/internal/v1/projects/$appId/execution") {
                header(HttpHeaders.AUTHORIZATION, "Bearer ${TestInternalTokens.ops}")
                contentType = MediaType.APPLICATION_JSON
                content = """{"env":"PROD","running":false,"operationId":${eventId - 1}}"""
            }.andExpect { error(409, "ERR-SVC-01") }
        mockMvc
            .post("/internal/v1/projects/$appId/publish-requests/cancel") {
                header(HttpHeaders.AUTHORIZATION, "Bearer ${TestInternalTokens.ops}")
                contentType = MediaType.APPLICATION_JSON
                content = """{"reason":"중단","operationId":${eventId - 1}}"""
            }.andExpect { error(409, "ERR-SVC-01") }
    }

    private fun deployInfo(projectIds: String): ResultActionsDsl =
        mockMvc.get("/internal/v1/projects/deploy-info") {
            header(HttpHeaders.AUTHORIZATION, "Bearer ${TestInternalTokens.ops}")
            param("projectIds", projectIds)
        }

    private fun execution(
        projectId: Long,
        env: String,
        running: Boolean,
    ): ResultActionsDsl =
        mockMvc.put("/internal/v1/projects/$projectId/execution") {
            header(HttpHeaders.AUTHORIZATION, "Bearer ${TestInternalTokens.ops}")
            contentType = MediaType.APPLICATION_JSON
            content = """{"env": "$env", "running": $running}"""
        }

    private fun restartCheck(projectId: Long): ResultActionsDsl =
        mockMvc.get("/internal/v1/projects/$projectId/restart-check") {
            header(HttpHeaders.AUTHORIZATION, "Bearer ${TestInternalTokens.ops}")
        }

    private fun revert(projectId: Long): ResultActionsDsl =
        mockMvc.post("/internal/v1/projects/$projectId/dev-release/revert") {
            header(HttpHeaders.AUTHORIZATION, "Bearer ${TestInternalTokens.ops}")
        }

    private fun startupFailure(
        projectId: Long,
        env: String,
    ): ResultActionsDsl =
        mockMvc.get("/internal/v1/projects/$projectId/startup-failure") {
            header(HttpHeaders.AUTHORIZATION, "Bearer ${TestInternalTokens.ops}")
            param("env", env)
            param("since", "2026-11-02T10:00:00+09:00")
        }

    /** 개발 주소가 앱 DB를 쓰는 release 하나를 가리키게 둡니다. */
    private fun putDatabaseRelease(
        appId: Long,
        image: String,
        database: String?,
    ) {
        manifests.files["apps/app-db-$appId/routing.yaml"] = "dev:\n  release: $appId-r1\n"
        manifests.files["apps/app-db-$appId/releases/$appId-r1/values.yaml"] =
            "release: $appId-r1\nnamespace: app-$appId\nimage: $image\ndatabase:\n  name: $database\n  env: dev\n"
    }

    private fun deleteResources(projectId: Long): ResultActionsDsl =
        mockMvc.delete("/internal/v1/projects/$projectId/resources") {
            header(HttpHeaders.AUTHORIZATION, "Bearer ${TestInternalTokens.ops}")
        }

    private fun cancelReview(projectId: Long): ResultActionsDsl =
        mockMvc.post("/internal/v1/projects/$projectId/publish-requests/cancel") {
            header(HttpHeaders.AUTHORIZATION, "Bearer ${TestInternalTokens.ops}")
            contentType = MediaType.APPLICATION_JSON
            content = """{"reason": "앱 중지로 자동 취소: 무응답", "actorId": null}"""
        }

    private fun changeOwner(
        projectId: Long,
        newOwnerId: Long,
    ): ResultActionsDsl =
        mockMvc.patch("/internal/v1/projects/$projectId/owner") {
            header(HttpHeaders.AUTHORIZATION, "Bearer ${TestInternalTokens.ops}")
            contentType = MediaType.APPLICATION_JSON
            content = """{"ownerId": $newOwnerId}"""
        }

    private fun MockMvcResultMatchersDsl.error(
        httpStatus: Int,
        code: String,
    ) {
        status { isEqualTo(httpStatus) }
        jsonPath("$.error.code") { value(code) }
    }

    /** 테스트 트랜잭션 안에서 JPA로 바꾼 값을 JDBC로 읽으려고 먼저 반영합니다. */
    private fun ownerOf(appId: Long): Long {
        entityManager.flush()
        return queryForId("SELECT owner_id FROM app WHERE app_id = $appId")
    }

    private fun insertApp(
        domain: String,
        type: String,
        status: String = "DEVELOPING",
        developImage: String? = null,
        deployImage: String? = null,
        repoUrl: String? = null,
    ): Long =
        checkNotNull(
            jdbcTemplate.queryForObject(
                """
                INSERT INTO app (name, domain, type, category, status, owner_id, template_id, develop_image_name, deploy_image_name, repo_url)
                VALUES (?, ?, ?::app_type, 'DASHBOARD', ?::app_status, ?, ?, ?, ?, ?) RETURNING app_id
                """.trimIndent(),
                Long::class.java,
                domain,
                domain,
                type,
                status,
                ownerId,
                templateId,
                developImage,
                deployImage,
                repoUrl,
            ),
        )

    private fun insertPublishRequest(
        appId: Long,
        status: String,
        closedAt: String?,
    ) {
        jdbcTemplate.update(
            """
            INSERT INTO publish_request (app_id, requester_id, image_name, change_log, status, closed_at)
            VALUES (?, ?, 'img:1', '변경', ?::publish_request_status, ?::timestamptz)
            """.trimIndent(),
            appId,
            ownerId,
            status,
            closedAt,
        )
    }

    private fun insertMember(
        name: String,
        role: String,
    ): Long =
        queryForId(
            """
            INSERT INTO member (name, sso_subject, email, role)
            VALUES ('$name', 'sso-$name', '$name@example.com', '$role') RETURNING member_id
            """.trimIndent(),
        )

    private fun queryForId(sql: String): Long = checkNotNull(jdbcTemplate.queryForObject(sql, Long::class.java))
}
