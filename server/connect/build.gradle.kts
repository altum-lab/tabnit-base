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

// 밖의 시스템에 붙는 코드 (카드 C-23, D2 AD-485, AD-489). 엔진 (pack, core, link, rules)에 기대지 않고, 엔진도 이 모듈을 모른다.
// 기대도 되는 모듈은 common 뿐이다. 읽어 온 것을 엔진에 넘기는 일은 api 가 잇는다.
dependencies {
    implementation("org.springframework:spring-jdbc")
    // 밖의 PostgreSQL 에 붙는 드라이버. 제품이 이미 쓰는 것이다 (새 라이브러리가 아니다). 버전은 Spring Boot 가 관리한다.
    runtimeOnly("org.postgresql:postgresql")
    // 밖의 Oracle 에 붙는 드라이버 (카드 C-38, D2 AD-563: 새 라이브러리다. 대표가 제품에 넣어 배포하기로 정했다).
    // 버전은 Spring Boot 가 관리한다. 라이선스의 판단은 deploy/license-decisions.json 에 있다.
    runtimeOnly("com.oracle.database.jdbc:ojdbc11")
    testImplementation("org.junit.jupiter:junit-jupiter")
    // 시험은 실제 PostgreSQL 에 api 모듈의 스키마 변경 파일을 적용해 돌린다 (D2 AD-10, AD-46).
    testImplementation("org.testcontainers:testcontainers-postgresql")
    // 시험이 띄우는 데이터베이스의 이미지 (TestDatabaseImage. 카드 M-13).
    testImplementation(testFixtures(project(":common")))
    // 실제 Oracle (Oracle Database Free)에 붙여 보는 시험 (카드 C-38, D2 AD-563). 평소의 빌드에서는 돌지 않는다:
    // TABNIT_ORACLE_TESTS=yes 를 준 야간 실행에서만 돈다. 버전은 Spring Boot 가 관리한다.
    testImplementation("org.testcontainers:testcontainers-oracle-free")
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
