# syntax=docker/dockerfile:1
# 배포 포털(현업자 화면). 빌드 컨텍스트는 이 폴더입니다.
#   docker buildx build --platform linux/arm64 -t gscode-deployment-frontend:local deployment/frontend
# 빌드 단계는 빌드하는 머신 아키텍처($BUILDPLATFORM)로 돌리고, 실행 단계(Nginx)는 정적 파일만 복사해 arm64 이미지를 만듭니다.
FROM --platform=$BUILDPLATFORM node:24-alpine AS build
WORKDIR /app
COPY package.json package-lock.json ./
RUN --mount=type=cache,target=/root/.npm npm ci --no-audit --no-fund
COPY . .
# 브라우저가 인증 서버를 직접 부르므로(로그인·세션) 주소를 빌드할 때 넣습니다. https 주소여야 합니다.
ARG VITE_AUTH_BASE_URL=https://auth.gscode.co.kr
# 운영 관리 주소입니다. 관리자가 내 정보 화면에서 고르는 선택지와 운영 관리로 옮긴 예전 주소(/admin/users, /admin/apps, /admin/data-sources)와 관리자 로그인 후 첫 화면(운영 관리 앱 관리)의 이동 대상으로 씁니다.
ARG VITE_OPS_URL=https://admin.gscode.co.kr
ENV VITE_AUTH_BASE_URL=$VITE_AUTH_BASE_URL VITE_OPS_URL=$VITE_OPS_URL
# 사용자 앱 주소의 기본 도메인입니다(배포 백엔드 SERVICE_BASE_DOMAIN과 같은 값). 앱 보기 iframe을 허용하는 CSP frame-src에 씁니다.
ARG SERVICE_BASE_DOMAIN=gscode.co.kr
# build:error-pages는 인증 서버 소스(auth/)에 오류 화면을 쓰는 단계라 이미지 빌드에서는 앱만 빌드합니다.
RUN npm run build:app
# nginx.conf의 자리표시자를 바꿉니다. 운영 관리가 iframe으로 여는 포털 embed 화면의 frame-ancestors(__OPS_ORIGIN__)와
# 보안 헤더 CSP의 인증 서버 출처(__AUTH_ORIGIN__)·사용자 앱 기본 도메인(__SERVICE_BASE_DOMAIN__)입니다(S15P31A406-575).
# 주소가 비었거나 올바르지 않으면 빌드를 멈춥니다.
RUN OPS_ORIGIN="$(node -p 'new URL(process.env.VITE_OPS_URL).origin')" \
    && AUTH_ORIGIN="$(node -p 'new URL(process.env.VITE_AUTH_BASE_URL).origin')" \
    && echo "$SERVICE_BASE_DOMAIN" | grep -Eq '^[a-z0-9]([a-z0-9.-]*[a-z0-9])?$' \
    && sed -e "s|__OPS_ORIGIN__|${OPS_ORIGIN}|g" -e "s|__AUTH_ORIGIN__|${AUTH_ORIGIN}|g" \
        -e "s|__SERVICE_BASE_DOMAIN__|${SERVICE_BASE_DOMAIN}|g" nginx.conf > /app/nginx.rendered.conf

# 비루트 Nginx(UID 101, 8080 포트)입니다. API(/api)는 Gateway가 백엔드로 보내므로 Nginx는 정적 파일만 줍니다.
FROM public.ecr.aws/nginx/nginx-unprivileged:1.30.7-alpine AS runtime
COPY --from=build /app/nginx.rendered.conf /etc/nginx/conf.d/default.conf
COPY --from=build /app/dist /usr/share/nginx/html
EXPOSE 8080
