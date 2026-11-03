# 설치기 빌드·S3 발행·포털 다운로드

관련: S15P31A406-412, [ADR 0042](../../../docs/wiki/02-architecture/adr/0042-unified-nsis-start-installer.md).

GitLab CI가 원본 ZIP 생성 → NSIS EXE 빌드·검증 → 비공개 S3 발행을 수행한다. Jenkins 인계나 별도 IAM 사용자는 필요 없다. Runner가 이미 사용하는 AWS 인증을 사용한다.

## 트리거

master push에서 설치기 내용(도우미 `windows/`·`Install-GSCode*.cmd`·`launcher.json`, NSIS `installer/`, `build-installer.ps1`, 플러그인, 아이콘)이 바뀌면 `launcher-build`가 자동 실행된다. 그 외 master 파이프라인에서는 수동 버튼을 제공한다. Gradle·CI 설정과 이 폴더의 발행 스크립트만 바뀐 반영은 자동 실행하지 않는다. 같은 원본을 다시 빌드하면 EXE 바이트만 달라 발행이 충돌하고, 이 잡이 상위 CI의 verify 단계라 플랫폼 이미지 배포까지 막히기 때문이다(S15P31A406-474). NSIS 원본·아이콘·빌드 스크립트는 원본 체크섬에 들어가지 않으므로 도우미 버전을 올리지 않고 바꾸면 자동 실행된 발행이 충돌로 실패한다. 이때 버전을 올린다. develop·MR은 관련 Python 테스트만 수행한다. 자동 실행 실패는 상위 CI를 실패시킨다. 수동 실행은 선택 사항이므로 운영 반영 전 자식 `launcher-publish` 성공을 직접 확인한다.

자식 파이프라인은 `launcher-bundle` → `launcher-package` → `launcher-publish` 순서다. 업로드는 보호된 master에서만 허용한다. EXE·메타데이터·원본 ZIP·빌드 출처는 GitLab artifact로 90일 보관한다.

## 변수·권한

| 위치 | 설정 | 내용 |
| --- | --- | --- |
| GitLab CI·배포 서버 | `LAUNCHER_S3_BUCKET` | 전용 버킷 `gscode-launcher`. 서버는 Helm `global.aws.launcherBucket`에서 전달 |
| GitLab CI | `LAUNCHER_PORTAL_URL` | 서버 `MCP_PORTAL_URL`과 같은 운영 HTTPS 주소 |
| GitLab CI | `LAUNCHER_MCP_URL` | 서버 `MCP_RESOURCE_URL`과 같은 운영 HTTPS 주소 |
| GitLab CI | `LAUNCHER_GITLAB_URL` | 서버 `GITLAB_BASE_URL`과 같은 HTTPS 주소 |
| GitLab CI | `AWS_DEFAULT_REGION` | 버킷 리전. 기본값 `us-east-2` |
| 공통 | `LAUNCHER_S3_PREFIX` | 기본값 `launchers/production`. 바꾸면 CI·서버 모두 맞출 것 |

GitLab 변수는 보호된 master에서 접근할 수 있게 설정한다. URL에는 토큰·계정·쿼리·fragment·localhost를 넣지 않는다. AWS 인증은 release job과 같은 CI/CD 변수 `AWS_ACCESS_KEY_ID`·`AWS_SECRET_ACCESS_KEY`(IAM 사용자 `gscode-platform-ci`)를 사용한다. 이 사용자에는 Terraform `platform-ci.tf`의 `launcher-publish` 정책으로 설치기 버킷 `launchers/production/*`의 `s3:PutObject`·`s3:GetObject`만 있다(삭제·목록 조회 없음).

## 저장 위치

설치기 전용 버킷 `gscode-launcher`를 사용한다. CI 변수와 Helm `global.aws.launcherBucket`을 같은 이름으로 맞춘다. 기존 규칙·썸네일의 `RULES_BUCKET`은 변경하지 않는다. 배포 서버의 Pod Identity에는 전용 버킷 `launchers/production/*`의 `s3:GetObject` 권한이 필요하고, CI에는 같은 경로의 `s3:PutObject`·`s3:GetObject` 권한이 필요하다. 버킷은 Terraform `s3.tf`의 `aws_s3_bucket.launcher`(버전 관리·암호화·퍼블릭 차단)이고, 배포 서버 권한은 가이드 버킷 Pod Identity 역할에 더한 `launcher-read` 정책이다. 2026-11-03 운영에 적용했다(S15P31A406-450).

```text
s3://gscode-launcher/launchers/production/1.0.0/<원본 ZIP SHA-256>/
  GSCode-Setup-1.0.0.exe
  GSCode-Setup-1.0.0.json
  release.json
```

버전은 `tools/start-launcher/launcher.json`에서 읽는다. 버전 아래에 원본 ZIP 체크섬을 두므로 플러그인·도우미 내용이 달라진 빌드가 섞이지 않는다. `release.json`은 EXE와 메타데이터가 모두 올라간 뒤 마지막에 쓴다. 빌드 커밋은 이 파일과 GitLab `build-origin.json`에 기록한다. 업로드 중 실패한 파일은 완료 표시가 없어 서버가 제공하지 않는다.

기존 객체는 덮어쓰지 않는다. 같은 artifact의 업로드 재시도는 내용·크기·체크섬이 모두 같을 때 허용한다. 같은 원본을 다시 빌드했는데 EXE 바이트 또는 발행 커밋이 달라지면 충돌로 실패한다. 이때 기존 성공 artifact를 재사용하거나 도우미 버전을 올려 새 릴리스를 만든다. NSIS 원본·아이콘 변경 때도 배포할 도우미 버전을 올린다. latest 포인터를 자동 변경하지 않는다.

발행 완료 기록 `release.json`과 GitLab artifact의 `release-result.json`에 최초 발행 시각 `publishedAt`을 UTC ISO 8601 형식(예: `2026-11-03T01:02:03Z`)으로 기록한다. EXE·메타데이터 업로드가 끝난 뒤 완료 마커를 작성할 때의 CI 시각이다. 같은 artifact를 재시도하면 기존 완료 기록의 내용·체크섬을 검증하고 최초 시각을 유지한다. 저장 경로에는 시각을 넣지 않아 서버의 버전·원본 체크섬 기반 다운로드와 일치한다.

## 사용자가 다운로드할 때

로그인한 사용자가 기존 `/api/v1/plugins/gscode/download?format=exe`를 호출한다. 서버는 자기 JAR의 도우미 버전과 원본 ZIP SHA-256으로 S3 키를 계산한다. 완료 마커와 메타데이터·환경 주소·두 버전·파일 체크섬을 검증한 후 EXE를 API 응답으로 전달한다. 버킷은 비공개이며 브라우저에 S3 URL·AWS 키를 주지 않는다. 이전 서버 인스턴스도 자기 묶음의 파일을 읽으므로 배포 전환 중 버전이 섞이지 않는다.

운영은 `LAUNCHER_S3_BUCKET`과 기존 AWS 리전·인증 설정을 사용한다. 전용 버킷이 미설정된 기존 환경만 `RULES_BUCKET`으로 호환한다. 전용 버킷을 지정한 뒤에는 누락·권한 오류가 나도 다른 버킷으로 대체하지 않는다. 로컬 `LAUNCHER_INSTALLER_PATH`는 기존 EXE·JSON을 우선 읽는다. 파일 누락·미완료 발행·권한 문제·체크섬 불일치는 503이며 서버가 설치기를 빌드하지 않는다.

## 검증 범위

Python 발행·출처 검사는 `python3 -m unittest discover -s tools/start-launcher/ci/tests`, 서버 검사는 `gradlew :deployment:test --tests '*LauncherInstaller*' --tests '*Plugin*'`로 수행한다. S3의 미완료 발행·손상·크기 제한과 인증된 EXE API를 검사한다. 실제 운영 AWS 조회·업로드는 이 PC에 자격 증명이 없어 확인하지 못했다. CI 변수와 Runner 권한은 담당자 확인이 필요하다. EXE 코드 서명은 아직 구성하지 않았다.
