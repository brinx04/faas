# The first version with one container per job, before Redis: a single process that keeps
# jobs in memory. The build context is `git archive` of that commit. See bench/lib.mjs.
FROM maven:3.9-eclipse-temurin-21 AS build
WORKDIR /src
COPY faas-platform .
RUN mvn -q -B -DskipTests package

FROM eclipse-temurin:21-jre
COPY --from=docker:29-cli /usr/local/bin/docker /usr/local/bin/docker
COPY --from=build /src/target/faas-0.0.1-SNAPSHOT.jar /app.jar
ENV SERVER_ADDRESS=0.0.0.0 FAAS_SANDBOX_IMAGE=faas-sandbox-isolated
ENTRYPOINT ["java", "-jar", "/app.jar"]
