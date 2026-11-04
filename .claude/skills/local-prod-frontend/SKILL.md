---
name: local-prod-frontend
description: 이 저장소에서 사용자가 "로컬 프론트를 운영 서버에 붙여 줘", "운영 데이터로 로컬 화면 띄워 줘", "백엔드는 운영으로 연결해서 프론트 띄워 줘", "local.gscode.co.kr 띄워 줘", "운영 연결 프론트 꺼 줘"처럼 말할 때 쓴다. hosts 파일에 local.gscode.co.kr(127.0.0.1)을 넣고, 그 주소용 인증서를 만들고, 배포 포털 · 운영 관리 프론트를 운영 연결 모드(npm run dev:prod)로 띄워 운영 백엔드와 운영 로그인으로 보게 한다. 로컬 백엔드 · 로컬 인증으로 띄우는 일은 local-e2e-up이 맡는다.
---

# 로컬 프론트를 운영 백엔드에 붙이기

로컬에서 고친 배포 포털 · 운영 관리 화면을 운영 데이터와 운영 로그인으로 본다(S15P31A406-502). 명령은 저장소 루트의 Git Bash 기준이고, hosts 스크립트만 PowerShell로 실행한다.

| 화면 | 로컬 주소 | 운영 연결 |
| --- | --- | --- |
| 배포 포털 | `https://local.gscode.co.kr:5173` | `/api` → `https://gscode.co.kr` |
| 운영 관리 | `https://local.gscode.co.kr:5174` | `/api` → `https://admin.gscode.co.kr` |
| 로그인 | 운영 그대로 | 인증 서버 `https://auth.gscode.co.kr`을 브라우저가 바로 부름 |

동작 원리: `local.gscode.co.kr`은 `auth.gscode.co.kr`과 같은 사이트라 운영 로그인 쿠키(SameSite=Lax)가 로컬 화면의 요청에도 간다. 운영 인증 서버는 이 주소의 5173 · 5174만 받는다(`infra/helm/platform-apps`의 `global.localDevOrigins`, S15P31A406-499). 그래서 **포트를 바꾸면 로그인이 안 된다.** 자세한 내용은 [로컬 URL 컨벤션](../../../docs/wiki/03-conventions/local-domains.md#운영-백엔드에-로컬-프론트-붙이기)에 있다.

## 반드시 지킬 것

- **운영 데이터가 바뀐다는 것을 먼저 알린다.** 로컬 화면에서 저장 · 삭제 · 중지 · 역할 변경을 누르면 운영에 그대로 반영된다. 띄운 뒤 보고할 때마다 다시 적는다. 에이전트가 화면을 확인할 때도 조회만 하고 바꾸는 버튼은 누르지 않는다.
- **hosts 파일 변경과 `mkcert -install`은 동의를 받고 실행한다.** 둘 다 PC 설정을 바꾸고 Windows 관리자 · 보안 확인 창이 뜬다.
- **운영 쿠키 · 토큰을 다루지 않는다.** 쿠키를 복사하게 하거나 토큰을 대화로 받지 않는다. 로그인은 사용자가 브라우저에서 운영 포털로 한다.
- **운영 클러스터 · 인증 설정을 바꾸지 않는다.** 허용 출처를 더 열어야 하면 차트 변경(MR · 릴리스)으로 하고, 이 스킬에서는 kubectl · helm을 쓰지 않는다.
- **다른 작업의 프로세스를 끄지 않는다.** 5173 · 5174를 다른 worktree나 프로그램이 쓰고 있으면 무엇인지 알리고 어떻게 할지 묻는다.

## 띄우기

### 1. 준비물

```sh
node -v; command -v mkcert || ls "$LOCALAPPDATA/Microsoft/WinGet/Links/mkcert.exe"
test -d deployment/frontend/node_modules || (cd deployment/frontend && npm ci --no-audit --no-fund)
test -d ops/frontend/node_modules || (cd ops/frontend && npm ci --no-audit --no-fund)
```

mkcert가 없으면 PowerShell에서 `winget install --id FiloSottile.mkcert -e`로 설치한다.

### 2. hosts 파일

먼저 확인만 한다.

```sh
powershell.exe -NoProfile -ExecutionPolicy Bypass -File .claude/skills/local-prod-frontend/scripts/ensure-hosts.ps1 -CheckOnly
```

`MISSING`이면 사용자에게 "hosts 파일에 `127.0.0.1 local.gscode.co.kr` 한 줄을 더합니다. 관리자 권한 확인 창이 뜹니다"라고 알리고 동의를 받은 뒤 `-CheckOnly` 없이 실행한다. 사용자가 창에서 「예」를 눌러야 끝나므로 기다리라고 알린다. 결과가 `ADDED` 또는 `OK`가 아니면 멈추고, 직접 넣는 방법(메모장을 관리자 권한으로 열어 `C:\Windows\System32\drivers\etc\hosts`에 같은 줄 추가)을 안내한다.

### 3. 인증서

`.local-certs/`는 커밋하지 않는 폴더다. 인증서가 없을 때만 만든다.

```sh
test -f .local-certs/local-gscode.pem || mkcert -cert-file .local-certs/local-gscode.pem -key-file .local-certs/local-gscode-key.pem local.gscode.co.kr
```

`mkcert -CAROOT` 폴더에 `rootCA.pem`이 없으면 이 PC가 mkcert 인증서를 아직 믿지 않는다. 동의를 받아 PowerShell에서 `mkcert -install`을 실행한다(Windows 보안 확인 창). 믿지 않는 인증서로 띄우면 두 주소를 한 번씩 열어 경고를 넘겨야 하고, 넘기기 전에는 운영 관리 「앱 상세」 탭 안의 포털 iframe이 뜨지 않는다.

### 4. 포트 확인

```sh
netstat -ano | grep -E ':(5173|5174) ' | grep LISTENING
```

비어 있지 않으면 PID의 프로그램과 작업 폴더를 확인해 사용자에게 알리고 묻는다. 같은 worktree에서 이 스킬로 띄운 서버면 「끄기」를 먼저 한다.

### 5. 실행

두 서버를 Bash 도구의 `run_in_background: true`로 각각 띄운다. 로그는 `/tmp`에 남긴다.

```sh
cd deployment/frontend && npm run dev:prod > /tmp/gscode-prod-portal.log 2>&1
```

```sh
cd ops/frontend && npm run dev:prod > /tmp/gscode-prod-ops.log 2>&1
```

### 6. 확인

로그의 `ready`만으로 판단하지 않는다. 화면 응답, 운영 프록시, 인증 서버 허용을 모두 본다.

```sh
# Windows curl(schannel)은 mkcert 인증서의 폐기 목록을 찾지 못해 실패하므로 --ssl-no-revoke를 붙인다(인증서 검증은 그대로 한다).
C='curl -s --ssl-no-revoke -o /dev/null'
until $C https://local.gscode.co.kr:5173/ && $C https://local.gscode.co.kr:5174/; do sleep 2; done
$C -w 'portal %{http_code}
' https://local.gscode.co.kr:5173/apps
$C -w 'ops %{http_code}
' https://local.gscode.co.kr:5174/services
# 운영 백엔드까지 가는지. 로그인 토큰이 없으므로 401이 정상이다.
$C -w 'portal api %{http_code}
' https://local.gscode.co.kr:5173/api/v1/projects
$C -w 'ops api %{http_code}
' https://local.gscode.co.kr:5174/api/v1/admin/services
# 운영 인증 서버가 두 출처를 받는지. 응답의 access-control-allow-origin이 보낸 Origin과 같아야 한다.
for port in 5173 5174; do
  curl -s -o /dev/null -D - -X OPTIONS https://auth.gscode.co.kr/api/v1/auth/browser-token     -H "Origin: https://local.gscode.co.kr:$port" -H 'Access-Control-Request-Method: POST'     -H 'Access-Control-Request-Headers: x-csrf-protection' | grep -i '^access-control-allow-origin'
done
```

- 화면이 200이 아니면 서버 로그를 본다. 인증서 파일이 없으면 Vite가 바로 끝난다.
- curl이 인증서 오류(`SEC_E_UNTRUSTED_ROOT` 등)를 내면 3단계의 `mkcert -install`을 하지 않은 것이다. `CRYPT_E_NO_REVOCATION_CHECK`면 `--ssl-no-revoke`가 빠진 것이다.
- hosts 항목을 넣기 전에 서버만 확인하려면 curl에 `--resolve local.gscode.co.kr:5173:127.0.0.1`(5174도)을 붙인다.
- API가 401이 아니라 연결 오류나 502면 운영 주소 연결을 확인한다.
- 인증 서버가 허용 출처를 돌려주지 않으면 운영에 S15P31A406-499가 반영되지 않은 것이다. 차트의 `global.localDevOrigins`와 master 릴리스 여부를 확인하고 사용자에게 알린다. 이 스킬에서 운영 설정을 바꾸지 않는다.

### 7. 사용자에게 알리기

- 주소 두 개와, **로컬 화면의 저장 · 삭제가 운영 데이터를 바꾼다**는 것
- 로그인: 브라우저에서 운영 포털 `https://gscode.co.kr`에 로그인한 뒤 로컬 주소를 연다. 로그인 완료 주소는 운영 그대로라 로컬 화면에서 로그인 버튼을 누르면 운영 포털로 돌아간다. 그 뒤 로컬 주소를 다시 열면 된다.
- 로컬 화면의 로그아웃은 운영 로그인도 끝낸다.
- 지금 worktree의 브랜치(어떤 코드를 띄웠는지)

## 끄기

이 worktree에서 띄운 서버만 끈다. PID의 작업 폴더가 이 worktree인지 확인한 뒤 끈다.

```sh
for port in 5173 5174; do
  for pid in $(netstat -ano | grep ":$port " | grep LISTENING | awk '{print $5}' | sort -u); do
    powershell.exe -NoProfile -Command "Get-CimInstance Win32_Process -Filter \"ProcessId=$pid\" | Select-Object ProcessId, CommandLine | Format-List"
  done
done
# 확인한 PID만
taskkill //PID <PID> //F
```

hosts 항목과 인증서는 다음에도 쓰므로 지우지 않는다. 사용자가 지워 달라고 하면 hosts 파일의 `local.gscode.co.kr` 줄(관리자 권한)과 `.local-certs/local-gscode*.pem`을 지운다.
