# syntax=docker/dockerfile:1
# 운영 관리(관리자 화면). 빌드 컨텍스트는 이 폴더입니다.
#   docker buildx build --platform linux/arm64 -t gscode-ops-frontend:local ops/frontend
# 빌드 단계는 빌드하는 머신 아키텍처($BUILDPLATFORM)로 돌리고, 실행 단계(Nginx)는 정적 파일만 복사해 arm64 이미지를 만듭니다.
FROM --platform=$BUILDPLATFORM node:24-alpine AS build
WORKDIR /app
COPY package.json package-lock.json ./
RUN --mount=type=cache,target=/root/.npm npm ci --no-audit --no-fund
COPY . .
# 브라우저가 인증 서버에서 로그인을 확인하고, 로그인하지 않았으면 배포 포털 로그인으로 보냅니다(S15P31A406-253). https 주소여야 합니다.
ARG VITE_AUTH_BASE_URL=https://auth.gscode.co.kr
ARG VITE_PORTAL_URL=https://gscode.co.kr
ENV VITE_AUTH_BASE_URL=$VITE_AUTH_BASE_URL VITE_PORTAL_URL=$VITE_PORTAL_URL
RUN npm run build
# 보안 헤더 CSP의 인증 서버 출처(__AUTH_ORIGIN__)와 포털 출처(__PORTAL_ORIGIN__)를 nginx.conf에 넣습니다(S15P31A406-575).
# 주소가 비었거나 올바르지 않으면 빌드를 멈춥니다.
RUN AUTH_ORIGIN="$(node -p 'new URL(process.env.VITE_AUTH_BASE_URL).origin')" \
    && PORTAL_ORIGIN="$(node -p 'new URL(process.env.VITE_PORTAL_URL).origin')" \
    && sed -e "s|__AUTH_ORIGIN__|${AUTH_ORIGIN}|g" -e "s|__PORTAL_ORIGIN__|${PORTAL_ORIGIN}|g" \
        nginx.conf > /app/nginx.rendered.conf

# 비루트 Nginx(UID 101, 8080 포트)입니다. API(/api)는 Gateway가 백엔드로 보내므로 Nginx는 정적 파일만 줍니다.
FROM public.ecr.aws/nginx/nginx-unprivileged:1.30.7-alpine AS runtime
COPY --from=build /app/nginx.rendered.conf /etc/nginx/conf.d/default.conf
COPY --from=build /app/dist /usr/share/nginx/html
EXPOSE 8080
