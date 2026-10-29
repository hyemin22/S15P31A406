# 임시 로그인 페이지 (로컬 통합 테스트 전용)

실제 Azure OIDC로 로그인해 플랫폼 액세스 토큰을 받고, Swagger UI에서 배포·운영 API를 호출할 때 씁니다. 배포하지 않습니다.
배포 프론트에 로그인이 들어온 뒤(S15P31A406-30)로는 선택 도구입니다. 프론트를 띄우지 않고 API만 확인할 때 쓰고, 이때는 인증 서버의 `AUTH_SUCCESS_URL`을 이 페이지의 콜백으로 바꿉니다. 실행 순서는 [로컬 통합 테스트 가이드](../../docs/wiki/03-conventions/local-e2e.md)를 따릅니다.

```powershell
npm ci
npm run dev   # https://localhost:5175
```

- 저장소 루트 `.local-certs/`의 mkcert 인증서로 HTTPS 5175 포트를 고정해 띄웁니다.
- 인증 서버에는 `AUTH_ALLOWED_ORIGINS`에 `https://localhost:5175`를, `AUTH_SUCCESS_URL`에 `https://localhost:5175/callback`을 넣습니다.
- 로그인 → `/callback`에서 첫 토큰을 받습니다. 토큰은 메모리에만 두므로 새로고침 뒤에는 "토큰 재발급"을 누릅니다.
- DB에서 역할을 바꾼 뒤 "토큰 재발급"을 누르면 새 역할이 담긴 토큰을 받습니다.
- 리프레시 쿠키는 포트와 관계없이 localhost 전체에서 하나입니다. 다른 프론트의 로그인과 동시에 재발급하면 세션이 폐기될 수 있습니다.
- 주소가 기본값과 다르면 `.env.example`의 키를 `.env.local`에 적습니다.
