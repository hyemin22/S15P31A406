---
name: local-e2e-deploy-sample
description: 이 저장소의 로컬 통합 테스트에서 사용자가 "샘플 앱 배포해줘", "정적 앱 올려봐", "컨테이너 앱 승격해봐", "개발 배포 다시 해봐", "샘플 앱 지워줘", "로컬 쿠버네티스에 배포되는지 확인해줘"처럼 말할 때 쓴다. 샘플 정적·컨테이너 앱을 Harbor·SeaweedFS에 올리고 배포 정의 저장소에 커밋해 로컬 Kubernetes에 개발 배포·승격·삭제한 뒤 주소로 확인한다.
---

# 로컬 Kubernetes에 샘플 앱 배포

[로컬 통합 테스트 3-1절](../../../docs/wiki/03-conventions/local-e2e.md#3-1-로컬-kubernetes-배포-실행-환경)의 "샘플로 배포 확인하기"를 대신 실행한다. 흐름의 근거는 [ADR 0014](../../../docs/wiki/02-architecture/adr/0014-gitops-deploy-repo-argocd.md)에 있다. 명령은 저장소 루트의 Git Bash 기준이다.

`publish-sample.sh`는 Jenkins(산출물 Push와 웹훅)를 흉내 낸다. 배포 정의 커밋은 두 가지로 한다. 플랫폼을 확인하려면 `--webhook`(배포 백엔드가 커밋하고, 승인 API가 승격을 커밋), 차트·라우팅만 보려면 `--commit`(스크립트가 플랫폼 대신 커밋)을 쓴다. 사용자가 따로 말하지 않으면 배포 백엔드가 떠 있을 때는 `--webhook`, 아니면 `--commit`을 쓴다.

## 반드시 지킬 것

- `.env`를 `cat`하지 않는다. 토큰·비밀번호를 출력하지 않는다.
- 커밋은 `.env`의 `DEPLOY_REPO_BRANCH`(`e2e/<사용자>`)에만 한다. 배포 정의 저장소의 `master`에 샘플을 커밋하지 않는다. 브랜치가 `master`로 되어 있으면 멈추고 사용자에게 알린다.
- 샘플 앱 이름은 기본값(`sample-static-901`, `sample-api-902`)이나 사용자가 정한 이름만 쓴다. 다른 사람이 만든 앱(`apps/` 아래 다른 디렉터리)을 지우거나 바꾸지 않는다.
- `docker-desktop` 컨텍스트에서만 확인한다.

## 진행 순서

1. **준비를 확인한다.** 하나라도 없으면 `local-e2e-up` 스킬의 3-1 단계를 먼저 한다.

   ```sh
   kubectl --context docker-desktop -n argocd get application gscode-bootstrap   # Synced, Healthy
   docker compose ps seaweedfs                                                     # running (healthy)
   grep -cE '^(HARBOR_ROBOT_SECRET|DEPLOY_REPO_BRANCH|GITLAB_TOKEN)=.+' .env        # 3
   grep -E '^DEPLOY_REPO_BRANCH=' .env                                              # e2e/<사용자>
   ```

2. **사용자의 요청에 맞는 명령을 실행한다.**

   | 요청 | 명령 |
   | --- | --- |
   | 정적 앱 개발 배포 | `bash infra/k8s/local/publish-sample.sh static --commit` |
   | 컨테이너 앱 개발 배포 | `bash infra/k8s/local/publish-sample.sh container --commit` |
   | 개발 배포와 동시에 공개(승격) | 위 명령에 `--promote` |
   | 지금 개발 release를 승격 | `bash infra/k8s/local/publish-sample.sh container --deployment-id <지금 dev의 배포 ID> --commit --promote` |
   | 플랫폼으로 개발 배포 | `bash infra/k8s/local/publish-sample.sh container --webhook` (`--commit` 없이. 배포 백엔드가 커밋) |
   | 플랫폼으로 승격 | 공개 배포 요청(DEP-02) 뒤 승인(APR-03)을 Swagger나 배포 프론트로. 사용자가 로그인해 진행하게 안내한다(토큰을 대신 만들지 않는다) |
   | 샘플 삭제 | `bash infra/k8s/local/publish-sample.sh remove --app <앱>` |

   `--webhook`을 쓸 때는 먼저 배포 백엔드가 `e2e` 프로필로 떠 있는지 확인한다(`curl -s -o /dev/null -w '%{http_code}' http://localhost:8080/actuator/health`가 200, 아니면 `local-e2e-up`으로 배포 백엔드만 띄운다). DB에 그 프로젝트 ID의 앱이 없으면 [가이드](../../../docs/wiki/03-conventions/local-e2e.md#샘플로-배포-확인하기)의 SQL로 샘플 앱 행을 넣고, 끝나면 지운다. 사용자의 실제 프로젝트 행은 바꾸지 않는다.

   | 웹훅 확인 | 기대 |
   | --- | --- |
   | 성공 빌드 | HTTP 204, `app.develop_image_name`이 산출물의 digest 참조 |
   | 실패 빌드(`result: FAILURE`), 배포 ID의 프로젝트와 `projectId`가 다름 | HTTP 204, 기록하지 않음 |
   | 공개 심사 중(`PENDING`) | HTTP 204, 기록하지 않음, 로그에 `공개 심사 중이라` |
   | 토큰이 틀림 / 필수 값 없음 | 401 / 400 (`ERR-COMMON-01`, `fields`에 빠진 값) |

   지금 dev의 배포 ID는 배포 정의 저장소의 `apps/<앱>/routing.yaml`에서 읽는다(`git ls-remote`로 브랜치를 확인한 뒤 `git show origin/<브랜치>:apps/<앱>/routing.yaml`).

3. **주소로 확인한다.** 커밋 뒤 반영까지 30초~1분 걸린다. 3초 간격으로 2분까지 기다린다. 오래 걸리면 Argo CD 화면(`http://localhost:18085`)의 Refresh나 아래 명령으로 다시 읽게 한다.

   ```sh
   kubectl --context docker-desktop -n argocd annotate applicationset gscode-releases gscode-routing argocd.argoproj.io/application-set-refresh=true --overwrite
   kubectl --context docker-desktop -n argocd annotate app -l gscode.co.kr/app=<앱> argocd.argoproj.io/refresh=normal --overwrite
   ```

   | 앱 | 확인 | 기대 |
   | --- | --- | --- |
   | 정적 | `http://<도메인>.dev.gscode.localhost/`, `/reports/2024` | 200, 샘플 제목(`GSCode 샘플 정적 앱`) |
   | 정적 | `/assets/app-3f9a1c.js`, `/nope.png` | 200, 404 |
   | 컨테이너 | `http://<도메인>.dev.gscode.localhost/` | 200, JSON의 `os.hostname`이 `<앱>-r<10자>-…` (http-https-echo) |
   | 승격 뒤 | `http://<도메인>.gscode.localhost/` | 개발 주소와 같은 `os.hostname` |
   | 공통 | `curl -H 'X-GSCode-Member-Id: 999' <주소>` | 응답 JSON의 `headers`에 이 헤더가 없음(라우팅이 지움) |
   | 삭제 뒤 | 개발·공개 주소 | 404 |

   - Argo CD 상태가 `Synced`여도 이전 커밋 기준일 수 있다. 주소의 응답(`os.hostname`, 내용)으로 판단한다.
   - 공개 주소가 바뀔 때 반영 전까지는 이전 pod가 응답할 수 있다.

4. **보고한다.** 배포 ID, 커밋, 주소별 결과를 표로 알린다. 삭제했다면 남은 것(`app-<프로젝트 ID>` Namespace, Harbor 이미지, SeaweedFS 파일)을 알리고, 사용자가 원할 때만 지운다.

## 잘 안 될 때

| 증상 | 확인 |
| --- | --- |
| 앱 pod가 `ImagePullBackOff` | `local-k8s-harbor-check` 스킬 |
| 커밋했는데 Application이 생기지 않음 | 루트 Application의 브랜치(`kubectl --context docker-desktop -n argocd get application gscode-bootstrap -o jsonpath='{.spec.source.targetRevision}'`)가 `.env`의 `DEPLOY_REPO_BRANCH`와 같은지 |
| Application이 `OutOfSync`·`Degraded` | `kubectl --context docker-desktop -n argocd get app <이름> -o jsonpath='{.status.conditions}'`, 앱 Namespace의 이벤트 |
| 정적 앱이 404 | SeaweedFS에 `gscode-static/<앱>/sha256-…/index.html`이 있는지, HTTPRoute의 `X-GSCode-Static-Root` 값이 그 경로와 같은지 |
| `Harbor에 올리지 못했습니다` | `.env`의 `HARBOR_ROBOT_*`. 지우고 `bootstrap.sh`를 다시 실행하면 새로 만듦 |
