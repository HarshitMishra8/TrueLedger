# syntax=docker/dockerfile:1
#
# TrueLedger container image. Two stages:
#   1. build:   JDK + Maven wrapper compile the jar, then split it into layers.
#   2. runtime: JRE only (no compiler, no Maven, no source), running as a non-root user.
#
# Tests are NOT run here: they need Docker themselves (Testcontainers). CI runs `./mvnw verify`
# before building this image, so an image is only built from tested code.

# ---------------------------------------------------------------- stage 1: build
FROM eclipse-temurin:25-jdk AS build
WORKDIR /src

# Dependencies first: this layer is rebuilt only when pom.xml changes, not on every code edit.
COPY .mvn/ .mvn/
COPY mvnw pom.xml ./
RUN --mount=type=cache,target=/root/.m2 ./mvnw -B -q dependency:go-offline

COPY src/ src/
RUN --mount=type=cache,target=/root/.m2 ./mvnw -B -q package -DskipTests \
 && cp target/trueledger-*.jar app.jar \
 # Spring Boot "tools" jar mode: split into dependencies / loader / snapshot deps / application.
 # Each becomes its own image layer, so a code change re-ships ~100 KB instead of ~60 MB.
 && java -Djarmode=tools -jar app.jar extract --layers --destination /extracted

# ---------------------------------------------------------------- stage 2: runtime
FROM eclipse-temurin:25-jre

# Never run as root: a compromised app process must not own the container.
RUN groupadd --system trueledger && useradd --system --gid trueledger --no-create-home trueledger

WORKDIR /app
# Least-changing layers first (best cache reuse).
COPY --from=build /extracted/dependencies/ ./
COPY --from=build /extracted/spring-boot-loader/ ./
COPY --from=build /extracted/snapshot-dependencies/ ./
COPY --from=build /extracted/application/ ./

USER trueledger
EXPOSE 8080

# Size the heap from the container's memory limit, not the host's RAM.
ENV JAVA_TOOL_OPTIONS="-XX:MaxRAMPercentage=75"
ENTRYPOINT ["java", "-jar", "app.jar"]
