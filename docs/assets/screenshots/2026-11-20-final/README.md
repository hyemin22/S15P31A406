# 운영 화면 기록 (2026-11-20)

프로젝트를 마치며 운영 AWS 자원을 정리하기 전에 운영 중인 화면을 남긴 기록입니다.
서버를 내린 뒤에는 이 화면들을 다시 볼 수 없으므로 고치거나 덮어쓰지 않습니다.

## 촬영 조건

- 촬영일: 2026-11-20(KST 새벽), Orca 내장 브라우저, 화면 크기 1440×900
- 계정: `portal/`·`admin/`·`apps/`는 관리자 역할 계정으로 찍어서 「앱 만들기」의 내 앱이 0개로 보입니다. `user/`는 현업자 역할 계정(담당 앱 5개)으로 다시 로그인해 찍었습니다.
- 대상: 배포 포털 `gscode.co.kr`, 운영 관리 `admin.gscode.co.kr`, 운영 중인 사용자 앱, SSAFY EC2의 Grafana
- 긴 화면은 페이지 전체를 한 장으로 찍었습니다. Grafana는 대시보드 안쪽만 스크롤되어 위에서부터 구간별로 나눠 찍었습니다(파일 이름 끝의 `-1`, `-2`, …).
- 가린 정보: 찍기 직전에 화면 글자에서 학번·사번(7자리, `-2` 같은 꼬리 포함)은 `*******`, 이메일은 `***@***`, AWS 계정 ID(12자리)는 `************`, IPv4 주소는 `x.x.x.x`로 바꿨습니다. 배포 포털·운영 관리 화면은 바꾼 뒤 화면 글자를 다시 검사해 남은 값이 없음을 확인했습니다. 사용자 앱은 iframe 안이라 이 처리가 닿지 않아 사진을 직접 보고 개인정보가 없음을 확인했습니다. Grafana의 pod 이름 일부(7자리 숫자)도 같은 규칙으로 가려졌습니다.

## 배포 포털 (`portal/`)

| 파일 | 화면 |
| --- | --- |
| `01-dashboard.png` | 앱 만들기(내 앱 진행 현황) |
| `02-apps.png` | 앱 스토어 |
| `03-app-detail-live.png` | 앱 상세: 운영 중(지역별 유가와 월간 동향) |
| `04-app-detail-in-review.png` | 앱 상세: 공개 심사 중(회의실 예약) |
| `05-app-detail-developing.png` | 앱 상세: 개발 중(지역별 오늘 날씨) |
| `06-project-repository.png` | 저장소 연결 |
| `07-dev-deploy.png` | 확인용 배포 |
| `08-publish-request.png` | 공개 요청 작성 |
| `09-approvals-pending.png` | 배포 승인: 대기 |
| `10-approvals-decided.png` | 배포 승인: 처리 완료 |
| `11-approval-detail-approved.png` | 승인 상세: 승인 |
| `12-approval-detail-changes-requested.png` | 승인 상세: 보완 요청(보안 검사·거버넌스 보안 검사 결과) |
| `13-notifications.png` | 알림 |
| `14-inquiries.png` | 문의 목록 |
| `15-inquiry-answered.png` | 문의 #6: 질문과 관리자 답변(답변 완료) |
| `16-inquiry-publish-security-check.png` | 문의 #7: 공개 요청 보안 검사 미실행 |
| `17-inquiry-cause-check.png` | 문의 #5: 확인용 반영 실패 원인 확인 |
| `18-inquiry-policy-question.png` | 문의 #4: Codex 모델 범위 정책 질문 |
| `19-inquiry-new.png` | 문의 쓰기 |
| `20-ai-connections.png` | AI 도구 연결 |
| `21-account.png` | 내 정보 |
| `22-guide.png` | 가이드 목록 |
| `23-not-found.png` | 없는 주소(404) |

## 현업자 화면 (`user/`)

현업자 역할 계정으로 본 배포 포털입니다. 메뉴에 「배포 승인」이 없고, 「앱 만들기」에 내 앱이 채워져 있습니다.

| 파일 | 화면 |
| --- | --- |
| `01-login.png` | 로그인(회사 계정·개발용 계정) |
| `02-dashboard.png` | 앱 만들기: 내 앱 5개(확인용 배포 완료 1, 운영 중 2, 중지 2) |
| `03-apps.png` | 앱 스토어: 이 계정의 공개 범위에 든 앱 4개만 보임(관리자 계정은 7개) |
| `04-my-app-live.png` | 내 앱 상세: 운영 중(일별 지역 유가 분석) |
| `05-my-app-live-2.png` | 내 앱 상세: 운영 중(주유소 운영 인사이트) |
| `06-my-app-developing.png` | 내 앱 상세: 확인용 배포 완료(스트레스 테스트 정적 앱) |
| `07-my-app-stopped-static.png` | 내 앱 상세: 중지된 정적 앱 |
| `08-my-app-stopped-fullstack.png` | 내 앱 상세: 중지된 풀스택 앱 |
| `09-my-app-preview.png` | 내 앱 확인용 화면(포털 안 iframe) |
| `10-repository.png` | 저장소 연결 |
| `11-dev-deploy.png` | 확인용 배포 |
| `12-publish-request.png` | 공개 요청 작성 |
| `13-transfer.png` | 앱 이관 |
| `14-notifications.png` | 알림 |
| `15-inquiries.png` | 문의 목록 |
| `16-inquiry-new.png` | 문의 쓰기 |
| `17-ai-connections.png` | AI 도구 연결(Claude Code 연결 1개) |
| `18-account.png` | 내 정보 |
| `19-guide.png` | 가이드 목록 |

### 오류·권한 화면 (`user/errors/`)

| 파일 | 들어간 곳 | 보이는 화면 |
| --- | --- | --- |
| `01-approvals-forbidden.png` | 배포 승인(`/approvals`, 승인 상세도 같음) | 플랫폼 403 「접근 권한이 없어요」 |
| `02-admin-forbidden.png` | 운영 관리(`admin.gscode.co.kr`) | 운영 관리 「권한이 없습니다」 |
| `03-other-user-app-detail.png` | 공개 범위 밖인 남의 앱 상세 | 「앱을 찾을 수 없습니다」(있는지 여부를 드러내지 않음) |
| `04-other-user-dev-deploy.png` | 남의 앱 확인용 배포·공개 요청 | 「앱을 찾을 수 없습니다」 |
| `05-other-user-preview.png` | 남의 앱 확인용 화면 | 「이 앱에 접근할 권한이 없어요」 |
| `06-app-not-found.png` | 없는 앱 번호 | 「앱을 찾을 수 없습니다」 |
| `07-page-not-found.png` | 없는 주소(없는 앱 주소 `*.gscode.co.kr`도 같은 화면으로 넘어감) | 플랫폼 404 「페이지를 찾을 수 없어요」 |
| `08-inquiry-not-found.png` | 없는 문의 번호 | 「문의를 찾을 수 없습니다」 |
| `09-error-500.png` ~ `11-error-503.png` | `/errors/500`·`502`·`503` | 플랫폼 오류 안내 화면 |
| `12-app-host-other-user-dev.png` | 남의 앱 확인용 주소(`*.dev.gscode.co.kr`)를 직접 엶 | 앱 주소 로그인(인증 서버)의 403 |
| `13-app-host-stopped-app.png` | 중지된 앱의 공개 주소를 직접 엶 | 앱 주소 로그인(인증 서버)의 404 |

## 운영 관리 (`admin/`)

| 파일 | 화면 |
| --- | --- |
| `01-services.png` | 운영 현황(서비스 13개, 환경별 헬스·CPU·메모리) |
| `02-services-inactive.png` | 운영 현황: 중단된 서비스 |
| `03-service-detail-live.png` | 서비스 상세: 운영 중 |
| `04-service-detail-in-review.png` | 서비스 상세: 심사 중 |
| `05-service-detail-stopped.png` | 서비스 상세: 중단 |
| `06-data-sources.png` | 데이터 소스 |
| `07-templates.png` | 템플릿 관리 |
| `08-users.png` | 사용자·역할 |
| `09-rules.png` | 개발 규칙 |
| `10-notifications-send.png` | 알림 보내기 |

## 사용자 앱 (`apps/`)

배포 포털의 앱 보기 화면(포털 안 iframe)으로 찍었습니다. 08만 확인용 주소를 직접 열었습니다.

| 파일 | 앱 | 환경 |
| --- | --- | --- |
| `01-regional-oil-price-monthly.png` | 지역별 유가와 월간 동향 | 공개 |
| `02-refining-news.png` | 정유산업 뉴스 모아보기 | 공개 |
| `03-training-schedule.png` | 사내 교육 일정·신청 현황 | 공개 |
| `04-work-item-log.png` | 업무 항목 기록 | 공개 |
| `05-station-insight.png` | 주유소 운영 인사이트 | 공개 |
| `06-training-guide.png` | 사내 교육 안내 | 공개 |
| `07-daily-regional-oil-price.png` | 일별 지역 유가 분석 | 공개 |
| `08-meeting-room-dev.png` | 회의실 예약 | 확인용(dev) |

## Grafana (`grafana/`)

SSAFY EC2의 Grafana(플랫폼 개발자 전용), 최근 24시간 기준입니다.

| 파일 | 대시보드 |
| --- | --- |
| `00-dashboards.png` | 대시보드 목록 |
| `01-eks-infra-24h-1.png` ~ `-6.png` | EKS 인프라: 노드·pod 개요, 노드 그룹, 노드 CPU·메모리, 네임스페이스·pod 자원, Deployment replica, 지표 수집기 |
| `02-app-metrics-24h-1.png` ~ `-3.png` | 앱 지표: 수집 대상 상태, 요청·오류·응답 시간, JVM·pod 자원 |
| `03-logs-24h-1.png` ~ `-3.png` | 로그: 로그 양·레벨별 추이, 전체 로그, 오류만 |
