
FROM maven:3.10.2-eclipse-temurin-21-noble@sha256:0cf232de876e2139e51ba71fefec7067f69313777135dd19f30ec093f76fcb90 AS build

WORKDIR /build

COPY pom.xml .
COPY src ./src

# Compile and package the executable Spring Boot JAR without running benchmarks.
RUN mvn -B -DskipTests package

FROM eclipse-temurin:17.0.21.1_2-jre-ubi9-minimal@sha256:90e4d018bd5630510ad9ccdc10173983509c47ddf3ea71bfe8602b95b2ee5bc6 AS runtime

WORKDIR /app

COPY --from=build /build/target/bond-pricing-engine-0.0.1-SNAPSHOT.jar ./app.jar

EXPOSE 8080

# The numeric UID runs the application without requiring a root user.
USER 1001

ENTRYPOINT ["java", "-jar", "/app/app.jar"]
