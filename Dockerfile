# 모듈이 서로를 참조하므로 한 번에 빌드한다. 나오는 꾸러미는 둘이고, 쓰는 쪽에서 골라 띄운다.
FROM maven:3.9-eclipse-temurin-21 AS build
WORKDIR /build
COPY pom.xml .
COPY equipment-link-protocol equipment-link-protocol
COPY equipment-link-gem equipment-link-gem
COPY equipment-link-simulator equipment-link-simulator
COPY equipment-link-host equipment-link-host
RUN mvn -B -DskipTests package

FROM eclipse-temurin:21-jre
WORKDIR /app
COPY --from=build /build/equipment-link-host/target/equipment-host.jar host.jar
COPY --from=build /build/equipment-link-simulator/target/equipment-simulator.jar simulator.jar
