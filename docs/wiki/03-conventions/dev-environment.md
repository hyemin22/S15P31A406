# 개발 환경

팀원 모두가 같은 버전으로 개발하기 위한 기준입니다. 버전을 바꾸면 이 문서와 [기술 스택](../02-architecture/tech-stack.md#버전-확정-시-기입)을 함께 갱신합니다.

## Frontend (운영 관리 `ops/frontend`)

### 꼭 맞춰야 하는 것

| 항목 | 기준 | 비고 |
| --- | --- | --- |
| Node.js | **24 LTS** (24.12 이상) | `ops/frontend/.nvmrc` = `24`. 세팅 시 확인한 버전은 24.22.0 |
| npm | 11.x | Node 24에 포함되어 함께 설치됩니다. 세팅 시 확인한 버전은 11.19.1 |
| 의존성 설치 | **`npm ci`** | `npm install`을 쓰지 않습니다 (아래 설명) |

- 라이브러리 버전은 `package-lock.json`에 잠겨 있습니다. `npm ci`는 이 파일에 적힌 버전을 그대로 설치하므로 팀원 모두 같은 버전을 쓰게 됩니다.
- `npm install`은 `package.json`의 `^` 범위 안에서 더 새 버전을 받아 `package-lock.json`을 바꿀 수 있어, 팀원마다 버전이 달라지는 원인이 됩니다.
- 라이브러리를 추가하거나 올릴 때만 `npm install <패키지>`를 쓰고, 바뀐 `package-lock.json`을 같은 커밋에 넣습니다.
- `package.json`의 `engines`는 Node 22.18 이상도 허용하지만, 팀 기준은 Node 24입니다.

### 잠겨 있는 주요 라이브러리 버전

`package-lock.json` 기준입니다(2026-10-16). 실제 기준은 항상 `package-lock.json`입니다.

| 구분 | 라이브러리 | 버전 |
| --- | --- | --- |
| 프레임워크 | Vue | 3.5.44 |
| | Vue Router | 5.4.0 |
| | Pinia | 4.1.0 |
| 빌드 | Vite | 8.3.4 |
| | TypeScript | 6.0.3 |
| | vue-tsc | 3.3.13 |
| 테스트 | Vitest | 4.1.11 |
| | @vue/test-utils | 2.5.1 |
| 린트·포맷 | ESLint | 10.12.0 |
| | Oxlint | 1.82.0 |
| | Prettier | 3.9.6 |

### 처음 세팅하기

```sh
cd ops/frontend
node -v          # v24.x.x 인지 확인 (nvm 사용 시: nvm use)
npm ci           # package-lock.json 기준으로 설치
npm run dev      # http://localhost:5173
```

- 개발 서버는 `/api` 요청을 운영 관리 백엔드(`http://localhost:8080`)로 프록시합니다.
- VS Code를 쓰면 `ops/frontend/.vscode/extensions.json`의 추천 확장(Vue Official, ESLint, Prettier, Oxc 등)을 설치합니다.

### 커밋 전에 확인

```sh
npm run lint        # Oxlint → ESLint (자동 수정 포함)
npm run format      # Prettier
npx vitest run      # 단위 테스트
npm run build       # 타입 체크 + 빌드
```

## Backend (운영 관리 `ops/backend`)

JDK 21, Docker, IntelliJ 실행 설정, 회사 네트워크(TLS 프록시) 대응은 [`ops/backend/README.md`](../../../ops/backend/README.md)를 참고합니다.
