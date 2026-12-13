FROM eclipse-temurin:17-jdk AS build
WORKDIR /app
# Build files first: this layer (Gradle + all dependencies) stays cached until they change,
# so a code-only change rebuilds in seconds instead of re-downloading everything
COPY gradlew settings.gradle build.gradle ./
COPY gradle/ gradle/
RUN chmod +x gradlew && ./gradlew dependencies --no-daemon -q > /dev/null
COPY src/ src/
RUN ./gradlew shadowJar --no-daemon

FROM eclipse-temurin:17-jre
WORKDIR /app
RUN groupadd -r appuser && useradd -r -g appuser appuser
COPY --from=build /app/build/libs/*-all.jar app.jar
COPY static/ static/
RUN chown -R appuser:appuser /app
USER appuser
EXPOSE 8080
CMD ["java", "-jar", "app.jar"]
