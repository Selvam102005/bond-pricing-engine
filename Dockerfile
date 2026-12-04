FROM maven:3.10.2-eclipse-temurin-17 AS build

WORKDIR /build

COPY pom.xml .
COPY src ./src

# Compile and package the executable Spring Boot JAR without running benchmarks.
RUN mvn -B -DskipTests package

FROM eclipse-temurin:17.0.21.1_2-jre-ubi9-minimal AS runtime

WORKDIR /app

COPY --from=build /build/target/bond-pricing-engine-0.0.1-SNAPSHOT.jar ./app.jar

EXPOSE 8080

# The numeric UID runs the application without requiring a root user.
USER 1001

ENTRYPOINT ["java", "-jar", "/app/app.jar"]
