import org.gradle.api.tasks.testing.logging.TestExceptionFormat
import java.security.SecureRandom
import java.util.Base64

plugins {
	kotlin("jvm") version "2.3.21"
	kotlin("plugin.spring") version "2.3.21"
	id("org.springframework.boot") version "4.1.2"
	id("io.spring.dependency-management") version "1.1.7"
	kotlin("plugin.jpa") version "2.3.21"
	id("com.google.devtools.ksp") version "2.3.15"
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

val lambda = sourceSets.create("lambda") {
	compileClasspath += sourceSets.main.get().output
	runtimeClasspath += sourceSets.main.get().output
}

val lambdaTest = sourceSets.create("lambdaTest") {
	compileClasspath += lambda.output + sourceSets.main.get().output
	runtimeClasspath += lambda.output + sourceSets.main.get().output
	resources.srcDir("src/test/resources")
}

configurations[lambda.implementationConfigurationName].extendsFrom(configurations.implementation.get())
configurations[lambda.runtimeOnlyConfigurationName].extendsFrom(configurations.runtimeOnly.get())
configurations[lambdaTest.implementationConfigurationName].extendsFrom(
	configurations.testImplementation.get(), configurations[lambda.implementationConfigurationName],
)
configurations[lambdaTest.runtimeOnlyConfigurationName].extendsFrom(
	configurations.testRuntimeOnly.get(), configurations[lambda.runtimeOnlyConfigurationName],
)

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
	// springdoc은 Jackson 2로 API 문서를 만든다. 이 모듈이 없으면 isXxx Boolean이 문서에 xxx로 나오고 설명이 빠진다.
	runtimeOnly("com.fasterxml.jackson.module:jackson-module-kotlin")
	implementation("org.jetbrains.kotlin:kotlin-reflect")
	// S3 모듈이 기본으로 끌어오는 HTTP 클라이언트 두 개 대신 가벼운 URLConnection 구현 하나만 배포물에 넣는다.
	implementation(platform("software.amazon.awssdk:bom:2.60.1"))
	implementation("software.amazon.awssdk:s3") {
		exclude(group = "software.amazon.awssdk", module = "apache5-client")
		exclude(group = "software.amazon.awssdk", module = "netty-nio-client")
	}
	runtimeOnly("software.amazon.awssdk:url-connection-client")
	implementation("io.github.openfeign.querydsl:querydsl-jpa:7.7")
	// Kotlin 엔티티의 Q 타입은 KSP로만 생성한다. kapt나 Java APT를 중복 등록하지 않는다.
	ksp("io.github.openfeign.querydsl:querydsl-ksp-codegen:7.7")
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
	// Lambda 어댑터는 별도 배포물에만 넣어 기존 서버 이미지의 의존성을 바꾸지 않는다.
	add(lambda.implementationConfigurationName, "com.amazonaws.serverless:aws-serverless-java-container-springboot4:3.0.4")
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

tasks.processResources {
	// 실제 Lambda 설정은 GitHub Secret에서 배포 직전에 넣는다. 로컬 파일이 JAR에 섞이지 않게 한다.
	// application-prod.yml은 비밀값 없이 문서 비활성화와 로그 형식만 담으므로 서버 이미지에 그대로 포함한다.
	exclude("**/application-lambda.yml")
}

tasks.withType<Test> {
	useJUnitPlatform()
	testLogging {
		exceptionFormat = TestExceptionFormat.FULL
	}
	doFirst {
		environment("SPRING_PROFILES_ACTIVE", if (name == "lambdaTest") "test,lambda" else "test")
		environment("PROOV_CONFIG_IMPORT", "optional:file:.env.test[.properties]")
		val randomBytes = ByteArray(48)
		SecureRandom().nextBytes(randomBytes)
		environment("TEST_JWT_SECRET_FALLBACK", Base64.getEncoder().encodeToString(randomBytes))
	}
}

val lambdaTestTask = tasks.register<Test>("lambdaTest") {
	testClassesDirs = lambdaTest.output.classesDirs
	classpath = lambdaTest.runtimeClasspath
	shouldRunAfter(tasks.test)
}

tasks.check {
	dependsOn(lambdaTestTask)
}

tasks.register<Sync>("prepareLambda") {
	dependsOn(tasks.named(lambda.classesTaskName))
	into(layout.buildDirectory.dir("lambda/staging"))
	from(files(sourceSets.main.get().output, lambda.output)) {
		into("application")
	}
	from(configurations[lambda.runtimeClasspathConfigurationName]) {
		into("lib")
	}
}
