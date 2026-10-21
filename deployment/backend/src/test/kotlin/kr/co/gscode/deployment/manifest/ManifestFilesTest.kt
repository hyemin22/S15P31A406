package kr.co.gscode.deployment.manifest

import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** 배포 정의 파일 형식 테스트입니다. 로컬 샘플 스크립트(publish-sample.sh)가 쓴 파일도 같은 결과로 읽어야 합니다. */
class ManifestFilesTest {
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
}
