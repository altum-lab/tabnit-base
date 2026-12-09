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

// 문서 통합 (30 기능 밖의 여섯째 묶음. 카드 M-03, D2 AD-591 ~ AD-600). 엔진 (pack, core, link, rules)에 기대지 않고,
// 엔진도 이 모듈을 모른다. 기대도 되는 모듈은 common 뿐이다 (AD-593). 확정된 연결을 엔진에 넘기는 일은 api 가 잇는다.
dependencies {
    implementation("org.springframework:spring-jdbc")
    // 기록 (로그). 버전은 Spring Boot 가 관리한다.
    implementation("org.slf4j:slf4j-api")
    // 모델 자리 (카드 M-14, D2 AD-608): 모델에게 보내는 본문과 답 (JSON)을 쓰고 읽는다. 제품이 이미 쓰는 것이다 (api, link):
    // 새 구성요소가 아니다. 버전은 Spring Boot 가 관리한다. 모델은 JDK 의 HTTP 클라이언트로 부른다 (새 라이브러리 없음).
    implementation("tools.jackson.core:jackson-databind")
    // 문서 파일에서 글자를 뽑는 라이브러리 (카드 M-04, D2 AD-601: 새 라이브러리다. 대표가 들이기로 정했다. 모두 Apache-2.0).
    // 이 모듈에서만 쓴다. Spring Boot 가 버전을 관리하지 않아 직접 적는다.
    // Pack 의 문서 통합의 선언 (documents.ttl)을 읽는다 (카드 M-05, D2 AD-602: Jena 를 pack 밖에서 이 모듈도 쓴다. AD-87 을
    // 넓혔다. 대표가 정했다). pack 과 같은 버전으로 맞춘다.
    implementation("org.apache.jena:jena-arq:6.2.0")
    // PDF.
    implementation("org.apache.pdfbox:pdfbox:3.0.8")
    // 워드 (docx). 제품이 엑셀을 읽으려고 이미 쓰는 것이다 (link, D2 AD-93): 같은 버전으로 맞춘다.
    implementation("org.apache.poi:poi-ooxml:6.0.0")
    // 한글 (hwp, hwpx).
    implementation("kr.dogfoot:hwplib:1.1.11")
    implementation("kr.dogfoot:hwpxlib:1.0.9")
    testImplementation("org.junit.jupiter:junit-jupiter")
    // 시험은 실제 PostgreSQL 에 api 모듈의 스키마 변경 파일을 적용해 돌린다 (D2 AD-10, AD-46).
    testImplementation("org.testcontainers:testcontainers-postgresql")
    // 시험이 띄우는 데이터베이스의 이미지 (TestDatabaseImage. 카드 M-13).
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
