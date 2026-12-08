# Build stage: dependencies are resolved in their own layer so code changes
# don't re-download them.
FROM maven:3.9.9-eclipse-temurin-21 AS build
WORKDIR /build
COPY pom.xml .
RUN mvn -B -q dependency:go-offline
COPY src ./src
RUN mvn -B -q package -DskipTests

FROM eclipse-temurin:21-jre
WORKDIR /app
COPY --from=build /build/target/app.jar app.jar
EXPOSE 8080
# Fixed 1 GB heap and G1, as in the latency plan in docs/DESIGN.md.
ENTRYPOINT ["java", "-XX:+UseG1GC", "-Xms1g", "-Xmx1g", "-jar", "app.jar"]
