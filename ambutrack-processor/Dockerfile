FROM maven:3.9.9-eclipse-temurin-21 AS build
WORKDIR /workspace
COPY pom.xml .
COPY common/pom.xml common/pom.xml
COPY ambutrack-api/pom.xml ambutrack-api/pom.xml
COPY ambutrack-processor/pom.xml ambutrack-processor/pom.xml
COPY fleet-simulator/pom.xml fleet-simulator/pom.xml
COPY common/src common/src
COPY ambutrack-processor/src ambutrack-processor/src
RUN mvn -B -pl ambutrack-processor -am package -DskipTests

FROM eclipse-temurin:21-jre-alpine
RUN addgroup -S app && adduser -S app -G app
WORKDIR /app
COPY --from=build /workspace/ambutrack-processor/target/ambutrack-processor-0.1.0-SNAPSHOT.jar app.jar
USER app
EXPOSE 8080
HEALTHCHECK --interval=10s --timeout=5s --retries=10 --start-period=30s \
  CMD wget -q -O /dev/null http://localhost:8080/actuator/health || exit 1
ENTRYPOINT ["java", "-jar", "/app/app.jar"]
