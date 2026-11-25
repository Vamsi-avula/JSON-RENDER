FROM maven:3.9.11-eclipse-temurin-21 AS build
WORKDIR /workspace
COPY pom.xml .
RUN mvn --batch-mode dependency:go-offline
COPY src ./src
RUN mvn --batch-mode -DskipTests package

FROM eclipse-temurin:21-jre-alpine
RUN addgroup -S wms && adduser -S wms -G wms
WORKDIR /app
COPY --from=build /workspace/target/wms-platform-*.jar app.jar
USER wms:wms
EXPOSE 8080
ENTRYPOINT ["java", "-jar", "/app/app.jar"]
