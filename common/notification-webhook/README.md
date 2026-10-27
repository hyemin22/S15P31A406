# notification-webhook (외부 알림 공통 모듈)

플랫폼 알림 밖의 채널(Teams·Outlook)로 알림을 보내는 코드를 한곳에 둔 라이브러리입니다. 운영 관리(`ops/backend`)와 배포 플랫폼(`deployment/backend`)이 함께 씁니다(S15P31A406-275). 처음에는 운영 관리에만 있던 코드를 옮겼습니다.

- 실행 앱이 아닌 라이브러리입니다. Spring Boot 플러그인은 쓰지 않고, 의존성 버전만 Spring Boot BOM에 맞춥니다.
- 패키지: `kr.co.gscode.common.notification`
- 받는 사람을 정하고 플랫폼 알림(`notification` 행)을 남기는 일, 알림 문구는 쓰는 앱이 맡습니다. 이 모듈은 받은 메시지를 커밋 뒤 켜져 있는 채널로 보내기만 합니다.

## 들어 있는 것

| 이름 | 하는 일 |
| --- | --- |
| `ExternalMessage` | 보낼 알림 한 건: 제목, 내용, 링크(화면 안의 경로), 받는 사람 이름(Teams 본문)·메일 주소(Outlook 받는 사람) |
| `NotificationSentEvent` | 앱이 플랫폼 알림을 남긴 트랜잭션 안에서 발행하는 이벤트 |
| `ExternalNotificationDispatcher` | 이벤트를 받아 **커밋된 뒤** `applicationTaskExecutor`에서 켜진 채널마다 보냅니다. 실패하면 재시도하고, 끝내 실패하면 로그만 남깁니다. 롤백되면 보내지 않고, 트랜잭션 밖에서 발행하면 바로 보냅니다. `sendOnce`는 재시도 없이 한 번 보내고 채널별 결과(`ChannelResult`)를 돌려줍니다(운영 관리 NOTI-04 테스트 알림). |
| `TeamsWorkflowChannel` | Teams 워크플로 「웹훅 요청을 받으면 채널에 게시」 URL로 Adaptive Card를 게시합니다. |
| `OutlookWorkflowChannel` | Power Automate 메일 흐름(「Teams 웹후크 요청이 수신된 경우」 → 「메일 보내기(V2)」) URL로 `{to, subject, body}`를 보냅니다. 받는 사람은 세미콜론으로 잇고 본문은 HTML 이스케이프합니다. |
| `WorkflowWebhook` | JSON을 한 번 POST합니다(연결 5초, 응답 10초). URL의 서명(`sig`)을 다시 인코딩하지 않고, 로그·응답에 URL을 남기지 않습니다. |
| `NotificationWebhookProperties` | 설정 `gscode.notification.*` |
| `NotificationWebhookConfiguration` | 위 채널과 발송기를 빈으로 등록합니다. 앱이 `@Import`로 가져옵니다. |

## 쓰는 방법

1. `build.gradle.kts`에 `implementation(project(":notification-webhook"))`을 더합니다.
2. 설정 클래스에 `@Import(NotificationWebhookConfiguration::class)`를 붙입니다(운영 관리 `NotificationChannelConfig`, 배포 플랫폼 `NotificationWebhookConfig`).
3. 플랫폼 알림을 남기는 트랜잭션 안에서 `ApplicationEventPublisher.publishEvent(NotificationSentEvent(ExternalMessage(...)))`를 부릅니다. 받는 사람이 없으면 발행하지 않습니다.
4. 설정을 넣습니다.

| 키 | 환경 변수(예) | 뜻 |
| --- | --- | --- |
| `gscode.notification.teams.webhook-url` | `TEAMS_WEBHOOK_URL` | Teams 워크플로 URL(비밀값). 비우면 Teams를 건너뜁니다. |
| `gscode.notification.outlook.webhook-url` | `OUTLOOK_WEBHOOK_URL` | Outlook 메일 흐름 URL(비밀값). 비우면 Outlook을 건너뜁니다. |
| `gscode.notification.web-base-url` | 운영 관리 `OPS_WEB_BASE_URL`, 배포 플랫폼 `MCP_PORTAL_URL` | 링크(`/services/12`, `/apps/3`) 앞에 붙는 화면 주소. 비우면 링크를 달지 않습니다. |
| `gscode.notification.link-label` | | 카드 버튼·메일 링크 글자. 운영 관리 「운영 관리에서 열기」, 배포 플랫폼 「포털에서 열기」. 기본 「열기」 |
| `gscode.notification.retry.max-retries`, `.delay` | | 재시도 횟수·간격. 기본 3회, 1분(기능 명세서 9.4.1) |

웹훅 URL을 만드는 방법은 [운영 관리 README 「알림 확인 (로컬)」](../../ops/backend/README.md#알림-확인-로컬)에, 운영 SSM 경로와 차트 값은 [운영 인프라 매뉴얼 10-5](../../docs/wiki/03-conventions/aws-infra-setup.md#10-5-모니터링알림-비밀값-켜기)에 있습니다.

## 쓰는 곳

- 운영 관리: 기능 명세서 9.4.1의 알림(`NotificationSender`). 받는 사람 결정(퇴사자 → 관리자), 제목 형식, 테스트 알림(NOTI-04)은 운영 관리에 있습니다.
- 배포 플랫폼: 공개 심사 결과(APR-03~05, `ReviewResultNotifier`). 플랫폼 알림과 같은 제목·내용·포털 앱 상세 링크를 보냅니다.
- 빌드 실패 알림(S15P31A406-244)을 만들 때도 이 모듈을 쓰면 됩니다. 플랫폼 알림을 남긴 뒤 `NotificationSentEvent`를 발행합니다.

## 테스트

```sh
./gradlew :notification-webhook:test   # 로컬 HTTP 서버로 요청 본문·실패를 확인합니다. Docker는 필요 없습니다.
```

커밋 뒤에만 보내는지는 쓰는 앱의 통합 테스트(운영 관리 `NotificationTests`, 배포 플랫폼 `ReviewResultWebhookTest`)가 확인합니다.
