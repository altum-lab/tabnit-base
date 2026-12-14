plugins {
    `java-library`
    id("org.springframework.boot") apply false
    id("io.spring.dependency-management")
}

group = "com.altumlab.tabnit"
version = "0.1.0-SNAPSHOT"

java {
    toolchain {
        languageVersion = JavaLanguageVersion.of(21)
    }
}

repositories {
    mavenCentral()
}

dependencyManagement {
    imports {
        mavenBom(org.springframework.boot.gradle.plugin.SpringBootPlugin.BOM_COORDINATES)
    }
}

// AI 기능 (30 기능 밖의 일곱째 묶음. 카드 N-02, D2 AD-616 ~ AD-622). 엔진 (pack, core, link, rules)에 기대지 않고,
// 엔진도 이 모듈을 모른다. 기대도 되는 모듈은 common 뿐이다 (AD-619). 제품의 자료를 읽어 주는 일은 api 가 잇는다.
dependencies {
    // 모델에게 보내는 본문과 답 (JSON)을 쓰고 읽는다. 제품이 이미 쓰는 것이다 (api, link): 새 구성요소가 아니다.
    // 버전은 Spring Boot 가 관리한다. 모델은 JDK 의 HTTP 클라이언트로 부른다 (새 라이브러리 없음).
    implementation("tools.jackson.core:jackson-databind")
    // 관계의 제안을 제 테이블에 둔다 (카드 N-06). 제품이 이미 쓰는 것이다: 버전은 Spring Boot 가 관리한다.
    implementation("org.springframework:spring-jdbc")
    testImplementation("org.junit.jupiter:junit-jupiter")
    // 저장의 시험은 실제 PostgreSQL 에 api 모듈의 스키마 변경 파일을 적용해 돌린다 (D2 AD-10, AD-46).
    testImplementation("org.testcontainers:testcontainers-postgresql")
    testImplementation(testFixtures(project(":common")))
    testRuntimeOnly("org.postgresql:postgresql")
    testImplementation("org.flywaydb:flyway-core")
    testRuntimeOnly("org.flywaydb:flyway-database-postgresql")
    testImplementation("org.assertj:assertj-core")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

// 소스에 한글이 있다. 빌드하는 곳의 기본 글자 인코딩에 결과가 달라지지 않도록 UTF-8 로 고정한다 (D2 AD-172).
tasks.withType<JavaCompile> {
    options.encoding = "UTF-8"
}

tasks.withType<Test> {
    useJUnitPlatform()
}
