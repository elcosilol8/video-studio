# syntax=docker/dockerfile:1
FROM eclipse-temurin:21-jdk AS build
RUN apt-get update && apt-get install -y --no-install-recommends libatomic1 \
    && rm -rf /var/lib/apt/lists/*
WORKDIR /src
COPY . .
RUN chmod +x gradlew && ./gradlew :cli:fatJar :webApp:wasmJsBrowserDistribution --no-daemon

FROM eclipse-temurin:21-jre
RUN apt-get update && apt-get install -y --no-install-recommends curl \
    && rm -rf /var/lib/apt/lists/* \
    && useradd --system --home /data video-studio \
    && mkdir -p /data && chown video-studio:video-studio /data
COPY --from=build /src/cli/build/libs/*-all.jar /opt/video-studio/video-studio.jar
COPY --from=build /src/webApp/build/dist/wasmJs/productionExecutable /opt/video-studio/web
ENV XDG_CONFIG_HOME=/data/.config \
    VIDEO_STUDIO_TOKEN=""
WORKDIR /data
VOLUME ["/data"]
EXPOSE 8080
USER video-studio
HEALTHCHECK --interval=15s --timeout=5s --start-period=30s \
  CMD curl -fs http://127.0.0.1:8080/api/health || exit 1
# One process, one port: API + web. --lan binds 0.0.0.0 inside the
# container; publish it on 127.0.0.1 only (see docker-compose.yml),
# which is what makes --inject-web-token safe here.
ENTRYPOINT ["java", "-jar", "/opt/video-studio/video-studio.jar"]
CMD ["serve", "--lan", "--port", "8080", "--web-assets", "/opt/video-studio/web", "--inject-web-token"]
