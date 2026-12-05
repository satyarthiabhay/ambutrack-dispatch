FROM maven:3.9.9-eclipse-temurin-21 AS build
WORKDIR /workspace
COPY pom.xml .
COPY common/pom.xml common/pom.xml
COPY ambutrack-api/pom.xml ambutrack-api/pom.xml
COPY ambutrack-processor/pom.xml ambutrack-processor/pom.xml
COPY fleet-simulator/pom.xml fleet-simulator/pom.xml
COPY fleet-simulator/src fleet-simulator/src
RUN mvn -B -pl fleet-simulator package -DskipTests

FROM eclipse-temurin:21-jre-alpine
RUN addgroup -S app && adduser -S app -G app
WORKDIR /app
COPY --from=build /workspace/fleet-simulator/target/fleet-simulator-0.1.0-SNAPSHOT.jar app.jar
USER app
HEALTHCHECK --interval=15s --timeout=3s --retries=3 CMD kill -0 1 || exit 1
ENTRYPOINT ["java", "-jar", "/app/app.jar"]
