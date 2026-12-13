# syntax=docker/dockerfile:1
#
# The Clean Water Crowdsourcing server as a container image. Build from the repository root:
#
#   docker build -f deploy/Dockerfile -t cwc-server .
#
# Nothing is pushed anywhere; deploy/compose.yaml runs it with PostgreSQL and Caddy.
#
# Base images are pinned by tag. For reproducible production builds also pin them by digest,
# e.g. "FROM eclipse-temurin:21.0.8_9-jre-noble@sha256:<digest>" (look the digest up with
# "docker buildx imagetools inspect <image>"), and let a bot such as Dependabot (ecosystem
# "docker") propose updates, which keep coming with JDK security releases.

# Build stage: the project's Java release (17) with the Maven wrapper, which pins Maven.
FROM eclipse-temurin:17.0.16_8-jdk-noble AS build
WORKDIR /src
# The build files first, then the sources (.dockerignore at the repository root decides what
# the build context holds).
COPY mvnw pom.xml ./
COPY .mvn/ .mvn/
COPY cwc-core/ cwc-core/
COPY cwc-desktop/ cwc-desktop/
COPY cwc-server/ cwc-server/
# cwc-server depends on cwc-core, and on cwc-desktop for its tests only, so -am builds both.
# Tests are skipped here: CI runs them. The Maven repository is a BuildKit cache, not a layer.
RUN --mount=type=cache,target=/root/.m2 \
    ./mvnw -B -ntp -pl cwc-server -am package -DskipTests \
    && cp cwc-server/target/cwc-server-*.jar /cwc-server.jar

# Run stage: a JRE only. The server is built for Java 17 and runs on 21.
FROM eclipse-temurin:21.0.8_9-jre-noble
# A system user without a login shell or home directory owns nothing in the image; the jar is
# read-only for it.
RUN groupadd --system --gid 10001 cwc \
    && useradd --system --uid 10001 --gid cwc --no-create-home --shell /usr/sbin/nologin cwc
WORKDIR /app
COPY --from=build --chown=root:root --chmod=0444 /cwc-server.jar /app/cwc-server.jar
USER cwc:cwc
ENV CWC_PORT=8080
EXPOSE 8080
# Liveness without curl or wget (not every JRE image has them): bash's /dev/tcp sends a plain
# HTTP request to the server's own port and looks for "UP" in the answer.
HEALTHCHECK --interval=30s --timeout=5s --start-period=60s --retries=3 \
    CMD ["bash", "-c", "exec 3<>/dev/tcp/127.0.0.1/${CWC_PORT:-8080} && printf 'GET /actuator/health/liveness HTTP/1.0\\r\\nHost: localhost\\r\\n\\r\\n' >&3 && grep -q '\"UP\"' <&3"]
# Container-aware heap; commands such as create-admin and import-sqlite are passed as
# arguments, e.g. "docker compose run --rm server create-admin --id admin --email a@example.org".
ENTRYPOINT ["java", "-XX:MaxRAMPercentage=75", "-XX:+ExitOnOutOfMemoryError", "-jar", "/app/cwc-server.jar"]
