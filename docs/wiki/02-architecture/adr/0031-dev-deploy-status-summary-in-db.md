# 0031. 앱마다 최근 확인용 배포 상태만 DB에 두고, 웹훅으로 바꾼다

- 상태: 제안
- 날짜: 2026-10-27
- 결정자: 팀 OS
- 관련: CI/CD 진행 상황 조회, 빌드 로그 조회(DEP-10), 개발 배포 취소(DEP-16), S15P31A406-290. [ADR 0010](0010-jenkins-build-record-dispatch-job.md)을 보완합니다.

## 배경

배포 포털의 앱 상세와 대시보드가 확인용(개발) 배포의 진행 상태를 보여 줘야 합니다. 요청하면 빌드 중 스피너, Jenkins 빌드가 끝나면 확인용 주소에 반영 중, 반영되면 체크, 실패하면 X와 빌드 로그를 여는 [오류] 버튼입니다.

[ADR 0010](0010-jenkins-build-record-dispatch-job.md)은 배포 기록을 DB에 두지 않고 Jenkins 빌드 기록에서 그때그때 읽기로 했습니다(DEP-06). 그대로 화면을 만들면 다음 문제가 있습니다.

- 대시보드(PROJ-08)는 앱 목록입니다. 앱마다 최근 배포가 무엇인지 알려면 Jenkins에 앱마다 빌드 목록(대기열, 앱 Job, 입구 Job)을 물어야 하고, 빌드 중에는 화면이 몇 초마다 다시 읽으므로 호출이 앱 수 × 읽는 횟수로 늘어납니다.
- 배포 ID를 DB에 두지 않으니 화면은 어떤 배포를 보여 줄지 알 수 없습니다. 지금은 요청한 화면만 배포 ID를 압니다.
- 반영 완료(Argo CD)까지 보려면 화면이 읽을 때마다 GitLab(배포 정의 저장소)과 Argo CD도 불러야 합니다.

## 검토한 선택지

1. **화면이 읽을 때마다 Jenkins·Argo CD를 부름(ADR 0010 그대로)**: DB가 바뀌지 않습니다. 대신 목록 화면이 외부 시스템 호출에 묶이고, Jenkins 장애가 대시보드 장애가 됩니다.
2. **배포 이력 테이블을 둠**: 이력까지 DB에서 보여 줄 수 있습니다. 대신 Jenkins 빌드 기록과 같은 내용을 두 곳에 두고 맞춰야 합니다. 화면에 필요한 것은 최근 한 건뿐입니다.
3. **`app`에 최근 확인용 배포의 상태와 배포 ID만 둠, 화면이 읽을 때 진행 중인 앱만 Jenkins·Argo CD로 바로잡음**: 컬럼 두 개로 끝납니다. 대신 빌드 중인 앱이 있으면 읽을 때마다 외부 호출이 생깁니다.
4. **`app`에 최근 확인용 배포의 상태와 배포 ID만 둠, 결과를 알리는 쪽이 바꿈**: 화면은 DB만 읽습니다. Jenkins는 이미 빌드가 끝나면 웹훅(HOOK-01)을 보내고, Argo CD는 Notifications로 Application 상태 변화를 웹훅(HOOK-04)으로 보낼 수 있습니다. 대신 Argo CD 설정과 웹훅 토큰이 하나 늘고, 웹훅이 오지 않으면 진행 중으로 남습니다.

## 결정

선택지 4를 채택합니다. 배포 이력의 원본은 ADR 0010대로 Jenkins 빌드 기록이고, DB에는 목록 화면을 위한 앱별 최근 한 건의 요약만 둡니다.

- **컬럼**: `app.develop_deploy_status`(열거형 `develop_deploy_status`: `BUILDING`, `DEPLOYING`, `SUCCEEDED`, `FAILED`, `CANCELED`)와 `app.develop_deployment_id`. 갱신 시각은 두지 않습니다([DB 변경 0004](../db-changes/0004-2026-10-27-app-develop-deploy-status.md)).
- **누가 바꾸나**: 화면이 읽을 때는 아무것도 부르지 않습니다.

  | 바뀜 | 바꾸는 쪽 |
  | --- | --- |
  | 없음 → `BUILDING` | 확인용 배포 요청(DEP-01). 새 배포 ID로 바꾸므로 앞선 배포의 결과는 더 이상 상태를 바꾸지 않습니다. |
  | `BUILDING` → `FAILED`·`CANCELED`·`DEPLOYING`·`SUCCEEDED` | Jenkins 웹훅(HOOK-01). 성공하면 배포 정의를 커밋하고 반영 중으로 둡니다. Argo CD 반영 알림을 받지 않는 환경(로컬 일부, 설정 전)은 바로 성공입니다. |
  | `DEPLOYING` → `SUCCEEDED`·`FAILED` | Argo CD 웹훅(HOOK-04). 알림 본문의 상태는 믿지 않고 Application 이름으로 앱을 찾은 뒤, DEP-06과 같은 판정(커밋 이후 리비전으로 release·주소 Application이 Synced·Healthy, release가 Degraded거나 10분 초과면 실패)을 한 번 실행합니다. |
  | `BUILDING` → `CANCELED`, 또는 웹훅을 놓친 배포 바로잡기 | 배포 취소(DEP-16). 그 배포의 Jenkins 상태를 한 번 확인해, 돌고 있으면 멈추고 끝났으면 실제 결과로 바꿉니다. |

- **중복·순서**: 앱 행을 잠그고, 최근 배포 ID가 같고 아직 진행 중일 때만 바꾸며, 반영 중에서 빌드 중으로 되돌리지 않습니다. 그래서 같은 웹훅이 다시 오거나, 앞선 배포의 웹훅이 늦게 오거나, Argo CD가 커밋마다 모든 앱의 알림을 보내도 결과가 같습니다.
- **Argo CD 알림**: Argo CD Notifications의 기본 구독(`argocd-values.yaml`)으로 `gscode-apps` 프로젝트 Application이 Synced·Healthy가 되거나 Degraded가 될 때 리비전마다 한 번씩 이름을 보냅니다. 배포 정의 저장소(Application 주석)를 바꾸지 않고 플랫폼 설치 값만 고칩니다. 토큰은 Jenkins 웹훅 토큰과 따로 둡니다.

## 영향

- 대시보드·앱 상세는 DB만 읽으므로 빌드 중 몇 초마다 다시 읽어도 외부 호출이 없고, Jenkins·Argo CD 장애가 목록 화면을 막지 않습니다.
- 스키마가 바뀝니다(열거형 1개, 컬럼 2개). 운영 RDS에는 배포 플랫폼 백엔드를 릴리스하기 전에 [0004](../db-changes/0004-2026-10-27-app-develop-deploy-status.md)의 up을 적용합니다.
- Argo CD에 Notifications를 켜고 웹훅 토큰(`/gscode/prod/deployment/argocd-webhook-token`)을 등록해야 반영 중 → 성공이 자동으로 바뀝니다. 켜기 전에는 배포 플랫폼에 토큰이 없으므로 빌드가 성공하면 바로 성공으로 기록합니다(반영 중 단계 없음).
- 웹훅이 오지 않으면(Jenkins가 웹훅을 끝내 보내지 못함, Argo CD Notifications 장애) 상태가 진행 중으로 남습니다. 화면은 주기적 확인을 하지 않으므로, 빌드 중이면 [취소]로 실제 결과를 확인하고, 반영 중이면 MCP `cancel_dev_deploy`가 반영 결과를 한 번 확인합니다. 다시 배포하면 새 배포로 바뀝니다.
- 이력·단계별 결과·로그는 여전히 Jenkins에서 읽습니다(DEP-06, DEP-09, DEP-10). 배포 이력 화면(DEP-11)이 필요해지면 그때 따로 정합니다.
