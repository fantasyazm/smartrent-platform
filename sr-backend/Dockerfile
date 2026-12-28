FROM maven:3.9.9-eclipse-temurin-21-alpine AS builder
WORKDIR /build

COPY sr-backend/pom.xml ./pom.xml
COPY sr-backend/sr-admin/pom.xml ./sr-admin/pom.xml
COPY sr-backend/sr-ai/pom.xml ./sr-ai/pom.xml
COPY sr-backend/sr-common/pom.xml ./sr-common/pom.xml
COPY sr-backend/sr-framework/pom.xml ./sr-framework/pom.xml
COPY sr-backend/sr-generator/pom.xml ./sr-generator/pom.xml
COPY sr-backend/sr-quartz/pom.xml ./sr-quartz/pom.xml
COPY sr-backend/sr-rental/pom.xml ./sr-rental/pom.xml
COPY sr-backend/sr-system/pom.xml ./sr-system/pom.xml

RUN mvn -B -q dependency:go-offline -DexcludeGroupIds=com.smartrent

COPY sr-backend/ ./
RUN mvn -B clean package -DskipTests

FROM eclipse-temurin:21-jre-alpine
WORKDIR /app

COPY --from=builder /build/sr-admin/target/sr-admin.jar /app/sr-admin.jar
COPY docs/knowledge /app/docs/knowledge

EXPOSE 8088
ENTRYPOINT ["java", "-Dfile.encoding=UTF-8", "-jar", "/app/sr-admin.jar"]
