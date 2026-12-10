# Multi-stage build: compile with Maven, then run on a slim JRE.
# Built and run by Coolify (Dockerfile build pack, base directory /backend) - see README step 6.

FROM maven:3.9-eclipse-temurin-21 AS build
WORKDIR /app
COPY pom.xml .
RUN mvn -q -B dependency:go-offline
COPY src ./src
RUN mvn -q -B -DskipTests package

FROM eclipse-temurin:21-jre-alpine
WORKDIR /app
COPY --from=build /app/target/backend-0.1.0.jar app.jar

# application.yml reads $PORT via ${PORT:8080}; Coolify routes to 8080.
EXPOSE 8080
ENTRYPOINT ["java", "-jar", "app.jar"]
