import java.security.SecureRandom
import java.util.Base64

plugins {
	kotlin("jvm") version "2.3.21"
	kotlin("plugin.spring") version "2.3.21"
	id("org.springframework.boot") version "4.1.2"
	id("io.spring.dependency-management") version "1.1.7"
	kotlin("plugin.jpa") version "2.3.21"
	id("com.google.devtools.ksp") version "2.3.9"
}

group = "proov"
version = "0.0.1-SNAPSHOT"

java {
	toolchain {
		languageVersion = JavaLanguageVersion.of(21)
	}
}

repositories {
	mavenCentral()
}

dependencies {
	implementation("org.springframework.boot:spring-boot-starter-webmvc")
	implementation("org.springframework.boot:spring-boot-starter-validation")
	implementation("org.springframework.boot:spring-boot-starter-data-jpa")
	implementation("org.springframework.boot:spring-boot-starter-actuator")
	implementation("org.springframework.boot:spring-boot-starter-security")
	implementation("org.springframework.boot:spring-boot-starter-oauth2-resource-server")
	implementation("org.springframework.boot:spring-boot-starter-opentelemetry")
	implementation("org.springdoc:springdoc-openapi-starter-webmvc-ui:3.2.0")
	implementation("io.hypersistence:hypersistence-utils-hibernate-73:3.16.0")
	implementation("tools.jackson.module:jackson-module-kotlin")
	implementation("org.jetbrains.kotlin:kotlin-reflect")
	implementation("io.github.openfeign.querydsl:querydsl-jpa:7.7")
	ksp("io.github.openfeign.querydsl:querydsl-ksp-codegen:7.7")
	implementation(platform("software.amazon.awssdk:bom:2.60.1"))
	implementation("software.amazon.awssdk:s3") {
		exclude(group = "software.amazon.awssdk", module = "apache5-client")
		exclude(group = "software.amazon.awssdk", module = "netty-nio-client")
	}
	runtimeOnly("software.amazon.awssdk:url-connection-client")
	runtimeOnly("org.postgresql:postgresql")
	testImplementation("org.springframework.boot:spring-boot-starter-webmvc-test")
	testImplementation("org.springframework.boot:spring-boot-starter-security-test")
	testImplementation("org.springframework.boot:spring-boot-starter-data-jpa-test")
	testImplementation("org.springframework.boot:spring-boot-testcontainers")
	testImplementation("org.testcontainers:testcontainers-postgresql")
	testImplementation("io.kotest:kotest-runner-junit5:6.2.7")
	testImplementation("io.kotest:kotest-assertions-core:6.2.7")
	testImplementation("io.kotest:kotest-extensions-spring:6.2.7")
	testImplementation("io.mockk:mockk:1.14.12")
	testImplementation("com.ninja-squad:springmockk:5.0.1")
	testImplementation("com.navercorp.fixturemonkey:fixture-monkey-starter-kotlin:1.2.3")
	testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

kotlin {
	compilerOptions {
		freeCompilerArgs.addAll("-Xjsr305=strict", "-Xannotation-default-target=param-property")
	}
}

allOpen {
	annotation("jakarta.persistence.Entity")
	annotation("jakarta.persistence.MappedSuperclass")
	annotation("jakarta.persistence.Embeddable")
}

tasks.jar {
	enabled = false
}

tasks.bootJar {
	archiveFileName = "app.jar"
}

tasks.withType<Test> {
	useJUnitPlatform()
	doFirst {
		environment("SPRING_PROFILES_ACTIVE", "test")
		environment("PROOV_CONFIG_IMPORT", "optional:file:.env.test[.properties]")
		val randomBytes = ByteArray(48)
		SecureRandom().nextBytes(randomBytes)
		environment("TEST_JWT_SECRET_FALLBACK", Base64.getEncoder().encodeToString(randomBytes))
	}
}
