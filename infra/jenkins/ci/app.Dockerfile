# 컨테이너 앱(FE_BE, FE_BE_DB)의 실행 이미지입니다. 사용자 저장소의 Dockerfile은 쓰지 않습니다.
# ci/push.sh가 빌드한 실행 jar(app.jar)와 이 파일만 담은 컨텍스트로 ARM64 이미지를 만듭니다. RUN이 없어 다른 아키텍처에서도 에뮬레이션 없이 만들 수 있습니다.
FROM eclipse-temurin:21.0.12.1_1-jre-noble
WORKDIR /app
COPY app.jar /app/app.jar
# 템플릿의 백엔드 포트입니다(application.yaml의 server.port).
EXPOSE 8080
USER 1000:1000
ENTRYPOINT ["java", "-XX:MaxRAMPercentage=75", "-jar", "/app/app.jar"]
