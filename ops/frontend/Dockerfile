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

# 비루트 Nginx(UID 101, 8080 포트)입니다. API(/api)는 Gateway가 백엔드로 보내므로 Nginx는 정적 파일만 줍니다.
FROM nginxinc/nginx-unprivileged:1.30-alpine AS runtime
COPY nginx.conf /etc/nginx/conf.d/default.conf
COPY --from=build /app/dist /usr/share/nginx/html
EXPOSE 8080
