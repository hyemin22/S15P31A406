# Git 컨벤션

> Notion 「Git 컨벤션」 페이지와 맞춰 두었습니다 (2026-10-16 동기화).

## 공통 규칙

- **Rebase를 하지 않습니다.**
- **`master` 브랜치에 Force Push를 하지 않습니다.**

## 브랜치 전략

![Git 브랜치 전략](../../assets/conventions/git-branch-strategy.jpg)

```mermaid
%%{init: {'gitGraph': {'mainBranchName': 'master'}}}%%
gitGraph
    commit id: "init"
    branch develop
    commit
    branch feat/S15P31A406-12-deploy-approval
    commit
    commit
    checkout develop
    merge feat/S15P31A406-12-deploy-approval
    checkout master
    merge develop tag: "v0.1.0"
```

| 브랜치 | 용도 | 보호 |
| --- | --- | --- |
| `master` | 배포(release) 기준. 배포 시점에만 `develop`에서 병합하고 버전 태그(`vX.X.X`)를 붙입니다. | 직접 push 금지, `develop`에서만 MR |
| `develop` | 다음 릴리스를 위한 통합 브랜치. `master`로 가기 전 최종 검증 단계 | 직접 push 금지, MR로만 병합 |
| `feat/<JIRA키>-<설명>` | 기능 개발. `develop`에서 분기하고, 개발이 끝나면 `develop`에 병합 | |
| `fix/<JIRA키>-<설명>` | 버그 수정 | |
| `refactor/`, `docs/`, `chore/`, `infra/` | 그 밖의 작업 | |
| `hotfix/<설명>` | `master` 긴급 수정 (`master`, `develop` 양쪽에 병합) | |

- 브랜치 이름의 설명 부분은 영어 소문자와 `-`로 씁니다.

```text
feat/JIRA-TICKET-new-feature-written-english
```

- 예: `feat/S15P31A406-12-deploy-approval`
- JIRA 이슈 키는 실제 프로젝트 키(`S15P31A406-N`)를 사용합니다.

## 커밋 메시지

```text
<type>: <한국어 제목>

<본문: 무엇을, 왜 바꿨는지 (선택)>

Refs: S15P31A406-12
```

| type | 의미 |
| --- | --- |
| `feat` | 새 기능 |
| `fix` | 버그 수정 |
| `refactor` | 동작 변경 없는 구조 개선 |
| `test` | 테스트 추가·수정 |
| `docs` | 문서 |
| `style` | 포맷, 세미콜론 등 (동작 변경 없음) |
| `chore` | 빌드, 의존성, 설정 |
| `infra` | 인프라, CI/CD, 배포 설정 |

- 제목은 한국어로 50자 이내, 명령문으로 쓰고 마침표를 붙이지 않습니다.
- 예: `feat: 배포 승인 API 추가`, `infra: 이미지 ARM64 빌드 설정`

## Merge Request

- 대상 브랜치: `develop` (릴리스는 `develop` → `master`)
- [MR 템플릿](../../../.gitlab/merge_request_templates/Default.md)을 채웁니다.
- 리뷰어 1명 이상의 승인이 필요합니다. 작성자가 직접 병합합니다.
- 병합 방식: **Squash merge** (기능 브랜치 커밋 정리)
- CI(빌드·테스트·Lint)가 통과해야 병합합니다.
- 병합 후 원격 기능 브랜치를 삭제합니다.

## 비밀값 검사

- MR 파이프라인의 `secret-scan` 잡이 MR에 새로 들어온 커밋을 [Gitleaks](https://github.com/gitleaks/gitleaks)로 검사합니다. 비밀값(토큰, 키, 비밀번호)을 찾으면 잡이 실패하고, 로그에는 값을 가려서 찍습니다(S15P31A406-559).
- 걸렸다면 그 값을 커밋에서 빼고 **값 자체를 바꿉니다**(이미 GitLab에 올라갔으므로). 히스토리를 고쳐 쓰는 rebase·force push는 하지 않습니다.
- 테스트용 가짜 값처럼 오탐이 확실하면 저장소 루트 `.gitleaks.toml`의 `[[allowlists]]`에 **파일 경로와 규칙 ID를 함께** 적어 예외로 둡니다. 규칙 전체를 끄지 않습니다.
- 커밋 전에 로컬에서 같은 검사를 돌릴 수 있습니다(Docker, 저장소 루트에서 실행).

  ```sh
  docker run --rm -v "$PWD:/repo" -w /repo zricethezav/gitleaks:v8.30.1 git . --staged --redact --no-banner
  ```

  Windows의 git worktree는 `.git` 파일이 Windows 경로를 가리켜 컨테이너에서 git 검사가 안 됩니다. 그때는 `dir .`로 바꿔 현재 파일만 검사합니다.

## 이슈

- 작업은 JIRA 이슈로 관리합니다. GitLab 이슈는 버그·제안 템플릿용으로 씁니다.
- 이슈 하나는 하루~이틀 안에 끝낼 크기로 나눕니다.
