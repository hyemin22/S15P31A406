# 썸네일 촬영 컨테이너입니다(S15P31A406-261, ADR 0027). ci/thumbnail.sh가 Jenkins 호스트에서 처음 한 번 만들고, 촬영할 때마다 새로 띄웁니다.
# 브라우저와 그 의존 패키지는 공식 Playwright 이미지에 있고, 같은 버전의 playwright-core만 더합니다. 버전을 올릴 때는 두 곳을 함께 바꿉니다.
FROM mcr.microsoft.com/playwright:v1.64.1-noble

WORKDIR /opt/capture
RUN npm install --no-audit --no-fund --omit=dev playwright-core@1.64.1 \
    && npm cache clean --force
COPY capture.mjs ./

# 공식 이미지의 비루트 사용자로 실행합니다.
USER pwuser
ENTRYPOINT ["node", "/opt/capture/capture.mjs"]
