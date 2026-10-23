# syntax=docker/dockerfile:1
# 운영 관리(관리자 화면). 빌드 컨텍스트는 이 폴더입니다.
#   docker buildx build --platform linux/arm64 -t gscode-ops-frontend:local ops/frontend
# 빌드 단계는 빌드하는 머신 아키텍처($BUILDPLATFORM)로 돌리고, 실행 단계(Nginx)는 정적 파일만 복사해 arm64 이미지를 만듭니다.
FROM --platform=$BUILDPLATFORM node:24-alpine AS build
WORKDIR /app
COPY package.json package-lock.json ./
RUN --mount=type=cache,target=/root/.npm npm ci --no-audit --no-fund
COPY . .
RUN npm run build

# 비루트 Nginx(UID 101, 8080 포트)입니다. API(/api)는 Gateway가 백엔드로 보내므로 Nginx는 정적 파일만 줍니다.
FROM nginxinc/nginx-unprivileged:1.30-alpine AS runtime
COPY nginx.conf /etc/nginx/conf.d/default.conf
COPY --from=build /app/dist /usr/share/nginx/html
EXPOSE 8080
