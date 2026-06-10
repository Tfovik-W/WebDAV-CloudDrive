# Stage 1: Build stage
FROM maven:3.9.6-eclipse-temurin-21 AS build
WORKDIR /app

# Copy pom.xml and source code
COPY pom.xml .
COPY src ./src

# Compile and package the application, skipping tests
RUN mvn clean package -DskipTests

# Stage 2: Run stage
FROM eclipse-temurin:21-jre-alpine
WORKDIR /app

# Copy the built jar from the build stage
COPY --from=build /app/target/webdav-clouddrive-1.0.0.jar app.jar

# Create the local mount directory (so it maps correctly by default)
RUN mkdir -p /app/mounted_root

# Expose WebDAV port (8080) and Admin Dashboard port (8081)
EXPOSE 8080
EXPOSE 8081

# Start the application
ENTRYPOINT ["java", "-jar", "app.jar"]
