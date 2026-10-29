---
name: local-e2e-down
description: 이 저장소에서 사용자가 "E2E 환경 내려줘", "로컬 서버 다 꺼줘", "E2E DB 초기화해줘"처럼 말할 때 쓴다. local-e2e-up으로 띄운 인증·배포·운영 백엔드와 임시 로그인 페이지를 끄고, 루트 compose를 멈추거나 지운다.
---

# 로컬 E2E 환경 내리기

## 반드시 지킬 것

- **데이터를 지우기 전에 확인한다.** `docker compose down -v`는 DB(회원, 프로젝트, 공개 요청)와 Jenkins 기록·API 토큰을 지운다. 사용자가 "초기화"나 "지워"라고 하지 않았으면 `-v` 없이 내린다.
- 다른 작업의 컨테이너(모듈별 개발용 compose, 다른 worktree)는 건드리지 않는다. 이 저장소 루트의 compose 프로젝트(`gscode-local`)만 다룬다.
- GitLab에 생긴 Fork는 지우지 않는다. 지울 Fork가 있다고 사용자에게 알린다.

## 진행 순서

1. **서버를 끈다.** 포트를 쓰는 프로세스를 프로세스 트리째 끝낸다(`bootRun`의 Java와 Vite).

   ```sh
   for p in 8082 8080 8081 5173 5174 5175; do
     pid=$(netstat -ano | grep LISTENING | grep ":$p " | awk '{print $5}' | head -1)
     [ -n "$pid" ] && taskkill //PID $pid //F //T > /dev/null && echo "stopped $p"
   done
   ```

   끄기 전에 각 포트의 프로세스가 이 저장소에서 띄운 것인지 명령줄로 확인한다(`powershell -NoProfile -Command "(Get-CimInstance Win32_Process -Filter 'ProcessId=<PID>').CommandLine"`). 다른 worktree의 프로세스면 끄지 않는다. 끝낸 뒤 포트가 비었는지 다시 확인한다.

2. **인프라를 내린다.** 사용자의 뜻에 맞는 명령 하나만 쓴다.

   | 요청 | 명령 | 결과 |
   | --- | --- | --- |
   | 잠깐 멈춤 | `docker compose stop` | 데이터 유지, `up -d`로 이어서 씀 |
   | 끄기(기본) | `docker compose down` | 컨테이너만 지움, DB·Jenkins 볼륨 유지 |
   | 초기화 | `docker compose down -v` | DB와 Jenkins 볼륨까지 지움. 다음 기동 때 스키마·시드를 다시 실행하고 Jenkins 토큰을 다시 발급해야 함 |

   Redis는 영속화하지 않으므로 어느 경우든 로그인 세션은 사라진다. 다음에 쓸 때 다시 로그인해야 한다.
   `down -v`는 SeaweedFS 볼륨(정적 앱 파일)도 지운다.
   앱 전용 DB를 켰다면(`.env`의 `APP_DB_ENABLED=true`) `down -v`가 앱 DB·앱 역할·DB 제공 계정과 백업 버킷도 지운다. 다음 `local-e2e-up` 뒤 `bash infra/k8s/local/app-db-setup.sh`를 다시 실행해야 한다고 알린다. 앱 Namespace의 Secret `app-db-<env>`는 남는다.

   로컬 Kubernetes(Harbor·Argo CD·Envoy Gateway)는 compose와 따로 남는다. 사용자가 쿠버네티스까지 지우라고 할 때만 [가이드 8절](../../../docs/wiki/03-conventions/local-e2e.md#8-종료와-초기화)의 명령으로 지운다. 지웠다면 `.env`의 `HARBOR_ROBOT_NAME`, `HARBOR_ROBOT_SECRET` 줄도 지워 다음 준비 때 로봇 계정을 다시 만들게 한다.

3. **보고한다.** 끈 서버와 남긴 데이터를 알린다. 초기화했다면 다음 `local-e2e-up` 때 Jenkins 토큰을 다시 발급한다고 알린다. `.env`, 설정 파일, `.local-certs/`는 지우지 않는다.
