# Two stages: the first has Maven and the full JDK to compile; the second has only the Java runtime,
# so the image that runs on the server is a few hundred MB smaller and holds no build tools.

FROM maven:3.9-eclipse-temurin-25 AS build
WORKDIR /build

# Download dependencies before copying the source, so Docker reuses this layer when only code changes.
COPY pom.xml .
RUN mvn -q dependency:go-offline

COPY src ./src
# Tests run in CI against a real Postgres; here they would only be skipped.
RUN mvn -q -DskipTests compile dependency:copy-dependencies -DincludeScope=runtime


FROM eclipse-temurin:25-jre
WORKDIR /app

# Run as a plain user, not root, so a bug in the app can't change the rest of the container.
RUN useradd --system --create-home subway
COPY --from=build /build/target/classes ./classes
COPY --from=build /build/target/dependency ./lib
# Main saves downloaded schedule zips under data/ before loading them into Postgres.
RUN mkdir data && chown subway data
USER subway

EXPOSE 8080
CMD ["java", "-cp", "classes:lib/*", "io.github.ajetli.subway.Main"]
