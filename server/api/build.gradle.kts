plugins {
	java
	id("org.springframework.boot") version "4.1.2"
	id("io.spring.dependency-management") version "1.1.7"
	id("org.cyclonedx.bom") version "3.4.0"
}

group = "com.altumlab.tabnit"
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
	implementation(project(":common"))
	implementation(project(":core"))
	implementation(project(":pack"))
	implementation(project(":link"))
	implementation(project(":rules"))
	// 검증 질문을 읽고 견주는 부분. 화면에서 돌릴 때 쓴다 (카드 E-23, D2 AD-422). 제품의 모듈에 기대지 않는 모듈이다.
	implementation(project(":verify-core"))
	// 밖의 시스템에 붙는 코드: 소스의 등록과 연결 테스트 (카드 C-23, D2 AD-485, AD-489). 엔진에 기대지 않는 모듈이다.
	implementation(project(":connect"))
	// 문서 통합 (카드 M-03, D2 AD-593): 엔진 밖의 모듈이다. 엔진과 잇는 일을 여기서 한다.
	implementation(project(":document"))
	// AI 기능의 모델 자리 (카드 N-02, D2 AD-619).
	implementation(project(":assist"))
	implementation("org.springframework.boot:spring-boot-starter-actuator")
	implementation("org.springframework.boot:spring-boot-starter-flyway")
	implementation("org.springframework.boot:spring-boot-starter-jdbc")
	implementation("org.springframework.boot:spring-boot-starter-security")
	implementation("org.springframework.boot:spring-boot-starter-validation")
	implementation("org.springframework.boot:spring-boot-starter-webmvc")
	implementation("org.flywaydb:flyway-database-postgresql")
	developmentOnly("org.springframework.boot:spring-boot-docker-compose")
	// 화면의 복원이 표의 자료를 옮길 때 드라이버의 COPY 를 직접 부른다 (카드 E-36, D2 AD-564): 컴파일에도 쓴다.
	// 제품이 이미 쓰는 드라이버다 (새 라이브러리가 아니다).
	implementation("org.postgresql:postgresql")
	testImplementation("org.springframework.boot:spring-boot-starter-actuator-test")
	testImplementation("org.springframework.boot:spring-boot-starter-flyway-test")
	testImplementation("org.springframework.boot:spring-boot-starter-jdbc-test")
	testImplementation("org.springframework.boot:spring-boot-starter-security-test")
	testImplementation("org.springframework.boot:spring-boot-starter-validation-test")
	testImplementation("org.springframework.boot:spring-boot-starter-webmvc-test")
	testImplementation("org.springframework.boot:spring-boot-testcontainers")
	testImplementation("org.testcontainers:testcontainers-junit-jupiter")
	testImplementation("org.testcontainers:testcontainers-postgresql")
	// 시험이 띄우는 데이터베이스의 이미지 (TestDatabaseImage. 카드 M-13).
	testImplementation(testFixtures(project(":common")))
	testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

// 소스에 한글이 있다. 빌드하는 곳의 기본 글자 인코딩에 결과가 달라지지 않도록 UTF-8 로 고정한다 (D2 AD-172).
tasks.withType<JavaCompile> {
	options.encoding = "UTF-8"
}

tasks.withType<Test> {
	useJUnitPlatform()
}

// 서버에 든 구성요소의 명세 (E-11, D2 AD-364). 표준 형식(CycloneDX)으로 낸다. bash tools/components.sh 가 부른다.
// 실행할 때 쓰이는 것만 담는다 (시험과 빌드에만 쓰이는 것은 배포물에 들어가지 않는다).
// 돌릴 때마다 달라지는 일련번호는 넣지 않는다.
tasks.cyclonedxDirectBom {
	includeConfigs.set(listOf("runtimeClasspath"))
	includeBomSerialNumber.set(false)
	includeLicenseText.set(false)
	includeBuildSystem.set(false)
	jsonOutput.set(layout.buildDirectory.file("components/server-bom.json"))
}

// 제품의 API 규격과, 화면마다 부르는 주소의 표를 앱에 싣는다 (카드 I-12, D7 9절 "데이터 계약", D2 AD-578).
// 규격은 docs/api/openapi.yaml 하나다 (D2 AD-77): 베껴 두지 않고 빌드할 때 그 파일을 넣는다. 표는 web 의
// npm run gen:usage 가 화면의 코드에서 만든 것이다.
tasks.processResources {
	// 두 파일이 없으면 앱이 뜨다가 멈춘다: 빌드에서 먼저 알린다 (이미지를 만드는 곳에 docs/api 가 빠졌을 때).
	doFirst {
		listOf("openapi.yaml", "screen-usage.json").forEach { name ->
			if (!file("../../docs/api/$name").isFile) {
				throw GradleException("docs/api/$name 이 없습니다. 앱에 싣는 파일입니다: 빌드하는 곳에 docs/api 를 함께 두세요 (deploy/Dockerfile 의 COPY).")
			}
		}
	}
	from("../../docs/api") {
		include("openapi.yaml", "screen-usage.json")
		into("contract")
	}
	// 사용 설명서를 앱에 싣는다 (카드 N-04, D2 AD-628): AI 도우미가 화면의 쓰는 법과 제품의 용어를 이 글에서 찾아 답한다.
	// 설명서는 docs/manual/user-guide.md 하나다: 베껴 두지 않고 빌드할 때 그 파일을 넣는다.
	doFirst {
		if (!file("../../docs/manual/user-guide.md").isFile) {
			throw GradleException("docs/manual/user-guide.md 가 없습니다. 앱에 싣는 파일입니다: 빌드하는 곳에 docs/manual 을 함께 두세요 (deploy/Dockerfile 의 COPY).")
		}
	}
	from("../../docs/manual") {
		include("user-guide.md")
		into("manual")
	}
}
