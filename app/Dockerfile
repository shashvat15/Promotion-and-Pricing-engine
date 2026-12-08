# Build stage: dependencies are resolved in their own layer so code changes
# don't re-download them.
FROM maven:3.9.9-eclipse-temurin-21 AS build
WORKDIR /build
COPY pom.xml .
RUN mvn -B -q dependency:go-offline
COPY src ./src
RUN mvn -B -q package -DskipTests

FROM eclipse-temurin:21-jre AS runtime
WORKDIR /app
COPY --from=build /build/target/app.jar app.jar
EXPOSE 8080
# Fixed 1 GB heap and G1, as in the latency plan in docs/DETAILED_DESIGN.md.
ENTRYPOINT ["java", "-XX:+UseG1GC", "-Xms1g", "-Xmx1g", "-jar", "app.jar"]

# Test-only image for the distributed run (harness/docker-compose.distributed.yml): the same app plus
# libfaketime, so each replica can run with its wall clock shifted. Not used by `docker compose up`.
FROM runtime AS skewable
RUN apt-get update && apt-get install -y --no-install-recommends libfaketime \
    && rm -rf /var/lib/apt/lists/* \
    && ln -s "$(find /usr/lib -name libfaketime.so.1 | head -n 1)" /usr/local/lib/libfaketime.so.1

# Default target: the plain runtime image.
FROM runtime
