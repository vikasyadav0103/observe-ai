# Stage 1: build the Spring Boot fat jar
FROM maven:3.9-eclipse-temurin-17 AS build
WORKDIR /app
COPY pom.xml .
COPY src ./src
RUN mvn -B -DskipTests package

# Stage 2: run the jar
FROM eclipse-temurin:17-jre
WORKDIR /app
COPY --from=build /app/target/gemini-token-cost-tracker-1.0.0.jar app.jar
EXPOSE 8088
ENTRYPOINT ["java", "-jar", "/app/app.jar"]
