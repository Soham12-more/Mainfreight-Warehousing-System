# syntax=docker/dockerfile:1

# ---- build ------------------------------------------------------------------
FROM maven:3.9-eclipse-temurin-21 AS build
WORKDIR /build

# Dependencies first: this layer is cached until pom.xml changes, so an ordinary
# source edit rebuilds in seconds rather than re-downloading the world.
COPY pom.xml ./
RUN mvn -B -ntp dependency:go-offline

COPY src ./src
RUN mvn -B -ntp package

# ---- run --------------------------------------------------------------------
FROM eclipse-temurin:21-jre-alpine
WORKDIR /app

# Not root. A batch client that reads a feed directory has no business having
# more privilege than the files it reads.
RUN addgroup -S mfclient && adduser -S mfclient -G mfclient \
    && mkdir -p /app/data/in /app/data/out /app/data/state \
    && chown -R mfclient:mfclient /app
USER mfclient

COPY --from=build --chown=mfclient:mfclient /build/target/warehousing-client.jar /app/app.jar

ENV MF_BASE_URL=http://wiremock:8080 \
    MF_INPUT_DIR=/app/data/in \
    MF_OUTPUT_DIR=/app/data/out \
    MF_STATE_FILE=/app/data/state/processed.log

ENTRYPOINT ["java", "-jar", "/app/app.jar"]
