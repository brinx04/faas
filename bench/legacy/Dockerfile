# Builds the original, unimproved backend so the baseline can be re-measured.
# See bench/lib.mjs: the build context is `git archive` of the baseline commit.
FROM maven:3.9-eclipse-temurin-21 AS build
WORKDIR /src
COPY . .
RUN mvn -q -B -DskipTests package

FROM eclipse-temurin:21-jdk
COPY --from=build /src/target/faas-0.0.1-SNAPSHOT.jar /app.jar
ENTRYPOINT ["java", "-jar", "/app.jar"]
