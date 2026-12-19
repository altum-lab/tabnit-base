plugins {
    java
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

dependencies {
    // 실행기는 제품을 띄워 HTTP 로만 묻는다 (D2 AD-111, AD-279). api 는 띄우려고 기댄다. 그 내부 클래스는 쓰지 않는다.
    implementation(project(":api"))
    // 질문을 읽고 정답과 견주는 부분 (D2 AD-422). 같은 패키지다: 이 모듈에는 제품을 띄워 HTTP 로 묻는 쪽이 남는다.
    implementation(project(":verify-core"))
    // 띄운 제품에 첫 관리자를 만들 때 common 의 공개 API 를 쓴다.
    implementation(project(":common"))
    // 영향 범위 계산만 따로 잴 때 core 의 공개 API 를 부른다 (A-07)
    implementation(project(":core"))
    // 회귀 질문을 만들 때 모델 자리 (assist 의 공개 API)로 AI 모델에게 묻는다 (카드 N-08). 모델의 답 (JSON)은 제품이 이미 쓰는
    // Jackson 으로 읽는다.
    implementation(project(":assist"))
    implementation("tools.jackson.core:jackson-databind")
    implementation("org.springframework.boot:spring-boot")
    // 질문과 정답은 YAML 이다 (D2 AD-107). Spring Boot 에 들어 있는 것을 쓴다.
    implementation("org.yaml:snakeyaml")
    // 질문을 돌릴 때마다 빈 PostgreSQL 을 띄운다 (D2 AD-110).
    implementation("org.testcontainers:testcontainers-postgresql")
    // 실행기가 띄우는 데이터베이스의 이미지 (TestDatabaseImage. 카드 M-13). 실행기는 시험의 도구다.
    implementation(testFixtures(project(":common")))
    testImplementation("org.junit.jupiter:junit-jupiter")
    testImplementation("org.assertj:assertj-core")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

tasks.withType<JavaCompile> {
    options.encoding = "UTF-8"
}

tasks.withType<Test> {
    useJUnitPlatform()
}

// 검증 질문을 돌린다. bash verify/run.sh 가 부른다. Docker 가 켜져 있어야 한다.
tasks.register<JavaExec>("verifyQuestions") {
    group = "verification"
    description = "모든 Pack 의 검증 질문을 돌려 질문별 통과와 실패를 낸다"
    classpath = sourceSets["main"].runtimeClasspath
    mainClass.set("com.altumlab.tabnit.verify.VerifyMain")
    // 저장소 맨 위의 packs/ 와, 보고를 둘 곳.
    args(rootProject.file("../packs").absolutePath, layout.buildDirectory.file("verify-report.txt").get().asFile.absolutePath)
}

// 합격 기준의 시험을 돌린다 (카드 T-11, D2 AD-461). bash verify/acceptance.sh 가 부른다. Docker 가 켜져 있어야 한다.
tasks.register<JavaExec>("acceptance") {
    group = "verification"
    description = "Pack 의 합격 기준의 정답으로 기능별 통과와 '아직 통과하지 않음'을 낸다"
    classpath = sourceSets["main"].runtimeClasspath
    mainClass.set("com.altumlab.tabnit.verify.AcceptanceMain")
    args(rootProject.file("../packs").absolutePath, rootProject.file("../docs/api/openapi.yaml").absolutePath,
            layout.buildDirectory.file("acceptance-report.txt").get().asFile.absolutePath)
}

// 문서 통합 (30 기능 밖의 여섯째 묶음)의 합격 기준의 시험을 돌린다 (카드 M-10, D2 AD-599). bash verify/documents.sh 가 부른다.
// 30 기능의 합격 기준 (acceptance)과 따로다: 읽는 폴더 (questions/documents/)도, 세는 수도 따로다. Docker 가 켜져 있어야 한다.
tasks.register<JavaExec>("documentsAcceptance") {
    group = "verification"
    description = "Pack 의 문서 통합의 합격 기준의 정답으로, 문서 통합을 켠 제품에 물어 기능별 통과를 낸다"
    classpath = sourceSets["main"].runtimeClasspath
    mainClass.set("com.altumlab.tabnit.verify.DocumentAcceptanceMain")
    args(rootProject.file("../packs").absolutePath, layout.buildDirectory.file("documents-acceptance-report.txt").get().asFile.absolutePath)
}

// AI 기능 (30 기능 밖의 일곱째 묶음)의 합격 기준의 시험을 돌린다 (카드 N-05, D2 AD-621). bash verify/assist.sh 가 부른다.
// 30 기능의 것 (acceptance)과도 문서 통합의 것 (documentsAcceptance)과도 따로다: 읽는 폴더 (questions/assist/)도, 세는 수도
// 따로다. Docker 가 켜져 있어야 한다. 모델은 실행기가 띄우는 흉내 낸 모델이다: 실제 모델을 부르지 않는다.
tasks.register<JavaExec>("assistAcceptance") {
    group = "verification"
    description = "Pack 의 AI 기능의 합격 기준의 정답으로, 모델 자리와 AI 도우미를 켠 제품에 물어 기능별 통과를 낸다"
    classpath = sourceSets["main"].runtimeClasspath
    mainClass.set("com.altumlab.tabnit.verify.AssistAcceptanceMain")
    args(rootProject.file("../packs").absolutePath, layout.buildDirectory.file("assist-acceptance-report.txt").get().asFile.absolutePath,
        rootProject.file("../docs/api/openapi.yaml").absolutePath)
}

// AI 도우미를 실제 모델로 돌려 본다 (카드 N-14). 합격 기준이 아니다: 통과와 실패가 없고 CI 에서 돌지 않는다.
// Docker 가 켜져 있어야 한다. 모델의 주소와 이름은 환경 변수 (TABNIT_MODEL_BASE_URL, TABNIT_MODEL_CHAT_MODEL)로 준다.
tasks.register<JavaExec>("assistTrial") {
    group = "verification"
    description = "Pack 의 물음 (questions/assist/trial.yaml)을 실제 모델 서버에 물어 물음마다의 결과를 보고로 낸다 (-Ppack=이름)"
    classpath = sourceSets["main"].runtimeClasspath
    mainClass.set("com.altumlab.tabnit.verify.AssistTrialMain")
    args(rootProject.file("../packs").absolutePath, (findProperty("pack") ?: "").toString(),
            layout.buildDirectory.get().asFile.absolutePath)
}

// 회귀 질문 (기능 7-7, 카드 N-08). 검증 질문과 따로다: 읽는 폴더 (questions/regression/)도, 세는 수도 따로다.
// Docker 가 켜져 있어야 한다. 후보는 빌드 폴더 아래에 둔다: 고정하기 전에는 Pack 을 건드리지 않는다.
tasks.register<JavaExec>("regression") {
    group = "verification"
    description = "고정한 회귀 질문을 돌려, 엔진의 답이 고정할 때와 달라졌는지 본다"
    classpath = sourceSets["main"].runtimeClasspath
    mainClass.set("com.altumlab.tabnit.verify.RegressionMain")
    args("run", rootProject.file("../packs").absolutePath, layout.buildDirectory.file("regression-report.txt").get().asFile.absolutePath)
}

tasks.register<JavaExec>("regressionMake") {
    group = "verification"
    description = "AI 모델이 고른 물음에 엔진의 답을 붙여 회귀 질문의 후보를 만든다 (-Ppack=이름 -Pcount=수)"
    classpath = sourceSets["main"].runtimeClasspath
    mainClass.set("com.altumlab.tabnit.verify.RegressionMain")
    args("make", rootProject.file("../packs").absolutePath, (findProperty("pack") ?: "").toString(),
            (findProperty("count") ?: "30").toString(), layout.buildDirectory.dir("regression-candidates").get().asFile.absolutePath)
}

tasks.register<JavaExec>("regressionFix") {
    group = "verification"
    description = "회귀 질문의 후보를 기준으로 고정하거나 (-Ppack=이름), 고정해 둔 기준을 다시 적는다 (-Pagain=true)"
    classpath = sourceSets["main"].runtimeClasspath
    mainClass.set("com.altumlab.tabnit.verify.RegressionMain")
    args("fix", rootProject.file("../packs").absolutePath, (findProperty("pack") ?: "").toString(),
            layout.buildDirectory.dir("regression-candidates").get().asFile.absolutePath, (findProperty("again") ?: "false").toString())
}

// 큰 시험 자료를 만들고 제품에 넣어 수를 견준다 (보드 T-07). bash verify/large.sh 가 부른다.
// 만든 것은 빌드 폴더 아래에 둔다: 저장소에 올리지 않는다.
tasks.register<JavaExec>("largePack") {
    group = "verification"
    description = "개체 수와 관계 수를 정해 지어낸 Pack 을 만들고, 제품에 넣은 뒤의 수가 셈한 수와 같은지 본다"
    classpath = sourceSets["main"].runtimeClasspath
    mainClass.set("com.altumlab.tabnit.verify.LargePackMain")
    args(layout.buildDirectory.dir("large").get().asFile.absolutePath,
            (findProperty("entities") ?: "1000").toString(), (findProperty("relations") ?: "3000").toString(),
            (findProperty("layers") ?: "3").toString(), (findProperty("changes") ?: "10").toString(),
            (findProperty("mode") ?: "run").toString())
}
