pluginManagement {
    plugins {
        id("org.springframework.boot") version "4.1.2"
        id("io.spring.dependency-management") version "1.1.7"
    }
}

rootProject.name = "tabnit-server"

include("common", "core", "pack", "link", "rules", "api")

// 검증 질문을 읽고 견주는 부분. 제품의 모듈에 기대지 않는다. api 와 명령줄 실행기(verify)가 함께 쓴다 (D2 AD-422).
include("verify-core")

// 밖의 시스템에 붙는 코드: 소스의 등록과 연결 테스트, 뒤에는 커넥터 (카드 C-23, D2 AD-485, AD-489).
// 엔진 (pack, core, link, rules)에 기대지 않고 엔진도 이 모듈을 모른다. api 가 잇는다.
include("connect")
// 문서 통합: 문서, 개정, 원문 보관 (카드 M-03, D2 AD-591 ~ AD-600). 설정으로 켜는 여섯째 묶음이고 기본은 꺼짐이다.
// 엔진에 기대지 않고 엔진도 이 모듈을 모른다. api 가 잇는다 (AD-593).
include("document")
// AI 기능: 모델 자리, 뒤에는 챗봇 (카드 N-02, D2 AD-616 ~ AD-622). 설정으로 켜는 일곱째 묶음이고 기본은 꺼짐이다.
// 엔진에 기대지 않고 엔진도 이 모듈을 모른다. api 가 잇는다 (AD-619).
include("assist")

// 검증 질문 실행기는 저장소 맨 위의 verify/ 폴더에 있다 (D2 AD-16, AD-280). 빌드는 서버의 것을 함께 쓴다.
// 서버만 떼어 빌드하는 곳(컨테이너 이미지, deploy/Dockerfile)에는 그 폴더가 없다. 있을 때만 잇는다.
if (file("../verify/build.gradle.kts").isFile) {
    include("verify")
    project(":verify").projectDir = file("../verify")
}
