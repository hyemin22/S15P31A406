package kr.co.gscode.deployment.manifest

import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** 배포 정의 파일 형식 테스트입니다. 로컬 샘플 스크립트(publish-sample.sh)가 쓴 파일도 같은 결과로 읽어야 합니다. */
class ManifestFilesTest {
    @Test
    fun `release·주소 Application 이름에서 프로젝트 ID를 꺼내고, 다른 이름은 null이다`() {
        assertEquals(3L, AppDirectory.projectIdOf("oil-stock-3-routing"))
        assertEquals(12L, AppDirectory.projectIdOf("oil-stock-12-r0123456789"))
        // 도메인에 숫자 묶음이 있어도 접미사 바로 앞의 숫자가 프로젝트 ID입니다.
        assertEquals(7L, AppDirectory.projectIdOf("sales-2026-7-routing"))
        listOf("gscode-platform", "gscode-bootstrap", "oil-stock-routing", "oil-stock-3-r012", "oil-stock-0-routing", "Oil-3-routing")
            .forEach { assertNull(AppDirectory.projectIdOf(it), it) }
    }

    @Test
    fun `routing을 쓰고 다시 읽으면 같다`() {
        val routing = Routing(RouteTarget("3-a", "/oil-stock-3/sha256-abc"), RouteTarget("3-b"))

        assertEquals(routing, Routing.parse(routing.render()))
        assertEquals("prod:\n  release: 3-b\n", Routing(prod = RouteTarget("3-b")).render())
    }

    @Test
    fun `없는 파일은 빈 routing이고, 주석·따옴표·빈 줄을 받아들인다`() {
        assertEquals(Routing(), Routing.parse(null))
        assertEquals(
            Routing(dev = RouteTarget("3-a")),
            Routing.parse("# 개발 주소\ndev:\n  release: \"3-a\"   # 배포 ID\n\nprod:\n"),
        )
    }

    @Test
    fun `release 값의 산출물 참조는 콜론이 있어도 그대로 읽는다`() {
        val image = "host.docker.internal:18084/apps/oil-stock-3@sha256:${"a".repeat(64)}"
        val text = "release: 3-a\nnamespace: app-3\nimage: $image\n"

        assertEquals(ReleaseManifest("3-a", "app-3", image = image), ReleaseManifest.parse(text))
        assertEquals(image, ReleaseManifest.parse(text)?.reference)
        assertNull(ReleaseManifest.parse("namespace: app-3\n"))
    }

    @Test
    fun `샘플 스크립트의 app yaml처럼 빈 문자열 값이 있어도 읽는다`() {
        val values = SimpleYaml.parse("name: sample-api-902\nport: 80\nhealthPath: \"\"\ntype: FE_BE\n")

        assertEquals("", values["healthPath"])
        assertEquals("FE_BE", values["type"])
    }

    @Test
    fun `digest로 고정한 참조만 산출물로 받는다`() {
        val digest = "c".repeat(64)

        assertEquals(digest, Artifact.parse("registry.example.com/apps/a@sha256:$digest")?.digestHex)
        assertNull(Artifact.parse("dummy/oil-stock-3:12"))
        assertNull(Artifact.parse("registry.example.com/apps/a@sha256:short"))
    }

    @Test
    fun `앱 DB를 쓰는 release는 database 이름과 환경을 적고, 쓰지 않는 release는 줄이 없다`() {
        val image = "registry.example.com/apps/a@sha256:${"a".repeat(64)}"
        val manifest = ReleaseManifest("3-a", "app-3", image = image, database = ReleaseDatabase("app_3_58", "dev"))

        assertEquals(
            "release: 3-a\nnamespace: app-3\nimage: $image\ndatabase:\n  name: app_3_58\n  env: dev\n",
            manifest.render(),
        )
        assertEquals(manifest, ReleaseManifest.parse(manifest.render()))
        assertEquals("release: 3-a\nnamespace: app-3\nimage: $image\n", manifest.copy(database = null).render())
        assertNull(ReleaseManifest.parse("release: 3-a\ndatabase:\n  name: app_3_58\n")?.database, "환경이 없으면 읽지 않습니다.")
    }

    @Test
    fun `app yaml은 앱 DB를 켰을 때만 appDatabase 줄이 있고, 한 번 켜면 다시 써도 남는다`() {
        val off = AppManifest("oil-stock-3", "oil-stock", kr.co.gscode.deployment.project.domain.AppType.FE_BE, "app-3")
        val on = off.copy(appDatabase = true)

        assertEquals("name: oil-stock-3\ndomain: oil-stock\ntype: FE_BE\nnamespace: app-3\n", off.render())
        assertEquals("name: oil-stock-3\ndomain: oil-stock\ntype: FE_BE\nnamespace: app-3\nappDatabase: true\n", on.render())
        assertEquals(true, AppManifest.isAppDatabaseOn(on.render()))
        assertEquals(false, AppManifest.isAppDatabaseOn(off.render()))
        assertEquals(false, AppManifest.isAppDatabaseOn(null))
    }

    @Test
    fun `공용 데이터를 쓰는 release는 sharedData를 적고, app yaml의 sharedData는 한 번 켜면 남는다`() {
        val image = "registry.example.com/apps/a@sha256:${"a".repeat(64)}"
        val manifest =
            ReleaseManifest(
                "3-a",
                "app-3",
                image = image,
                database = ReleaseDatabase("app_3_58", "prod"),
                sharedData = ReleaseSharedData("gscode_data"),
            )

        assertEquals(
            "release: 3-a\nnamespace: app-3\nimage: $image\ndatabase:\n  name: app_3_58\n  env: prod\nsharedData:\n  database: gscode_data\n",
            manifest.render(),
        )
        assertEquals(manifest, ReleaseManifest.parse(manifest.render()))
        assertNull(ReleaseManifest.parse(manifest.copy(sharedData = null).render())?.sharedData)

        val app = AppManifest("oil-stock-3", "oil-stock", kr.co.gscode.deployment.project.domain.AppType.FE_BE, "app-3", sharedData = true)
        assertEquals("name: oil-stock-3\ndomain: oil-stock\ntype: FE_BE\nnamespace: app-3\nsharedData: true\n", app.render())
        assertEquals(true, AppManifest.isSharedDataOn(app.render()))
        assertEquals(false, AppManifest.isSharedDataOn(app.copy(sharedData = false).render()))
    }

    @Test
    fun `Athena·오브젝트 스토리지를 쓰는 release는 dataLake를 적고, app yaml에 dataLake를 켠다`() {
        val dataLake = ReleaseDataLake("us-east-2", "gscode-app-3", "gscode_data", "s3://gscode-athena-results-1/app-3/")
        val manifest = ReleaseManifest("3-a", "app-3", image = "registry.example.com/apps/a@sha256:${"a".repeat(64)}", dataLake = dataLake)

        assertTrue(
            manifest.render().endsWith(
                "dataLake:\n  region: us-east-2\n  workgroup: gscode-app-3\n  database: gscode_data\n" +
                    "  outputLocation: s3://gscode-athena-results-1/app-3/\n",
            ),
        )
        assertEquals(manifest, ReleaseManifest.parse(manifest.render()))
        assertNull(ReleaseManifest.parse(manifest.copy(dataLake = null).render())?.dataLake)

        val app = AppManifest("oil-stock-3", "oil-stock", kr.co.gscode.deployment.project.domain.AppType.FE_BE, "app-3", dataLake = true)
        assertTrue(app.render().endsWith("dataLake: true\n"))
    }

    @Test
    fun `확인용 release는 샘플 값을 env dev로 적고, 승격할 때 샘플 값만 지운다`() {
        val image = "registry.example.com/apps/a@sha256:${"a".repeat(64)}"
        val sampleLake =
            ReleaseDataLake(
                "us-east-2",
                "gscode-app-3",
                "gscode_data_sample",
                "s3://gscode-athena-results-1/app-3/",
                env = "dev",
                sampleBucket = "gscode-sample-data-1",
            )
        val manifest =
            ReleaseManifest(
                "3-a",
                "app-3",
                image = image,
                database = ReleaseDatabase("app_3_7", "dev"),
                sharedData = ReleaseSharedData("gscode_data_sample", "dev"),
                dataLake = sampleLake,
            )

        assertEquals(
            "release: 3-a\nnamespace: app-3\nimage: $image\ndatabase:\n  name: app_3_7\n  env: dev\n" +
                "sharedData:\n  database: gscode_data_sample\n  env: dev\n" +
                "dataLake:\n  region: us-east-2\n  workgroup: gscode-app-3\n  database: gscode_data_sample\n" +
                "  outputLocation: s3://gscode-athena-results-1/app-3/\n  env: dev\n  sampleBucket: gscode-sample-data-1\n",
            manifest.render(),
        )
        val parsed = checkNotNull(ReleaseManifest.parse(manifest.render()))
        assertEquals(manifest, parsed)
        assertTrue(parsed.sharedData!!.isSample)
        assertTrue(parsed.dataLake!!.isSample)

        // 승격: 샘플 값만 지우고 앱 DB·이미지는 그대로 둡니다. 공개 값(env 없음)은 지우지 않습니다.
        val promoted = manifest.withoutSample()
        assertNull(promoted.sharedData)
        assertNull(promoted.dataLake)
        assertEquals(manifest.database, promoted.database)
        val prod = manifest.copy(sharedData = ReleaseSharedData("gscode_data"), dataLake = sampleLake.copy(env = null, sampleBucket = null))
        assertEquals(prod, prod.withoutSample())
        assertFalse(prod.render().contains("sampleBucket"))
        assertNull(ReleaseManifest.parse(prod.render())?.sharedData?.env)
    }
}
