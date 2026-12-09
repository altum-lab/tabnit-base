package com.altumlab.tabnit.common.testing;

import java.nio.file.Files;
import java.nio.file.Path;
import org.testcontainers.images.builder.ImageFromDockerfile;
import org.testcontainers.utility.DockerImageName;

/**
 * 시험과 실행기가 띄우는 데이터베이스의 이미지 (카드 M-13, D2 AD-609).
 *
 * <p>제품의 데이터베이스는 공식 postgres 위에 pgvector 확장을 빌드해 넣은 이미지다 ({@code deploy/db/Dockerfile}). 서버 시험,
 * 검증 질문 실행, 합격 기준의 시험이 모두 같은 파일로 만든 이미지를 쓴다 (D2 AD-363): 이미지의 이름을 모듈마다 따로 적지 않고
 * 여기 한 곳에서 준다. 처음 부를 때 그 파일로 이미지를 만든다 (이미 만들어져 있으면 Docker 가 만든 것을 다시 쓴다).
 * 시험의 것이다: 제품의 코드는 이 클래스를 쓰지 않는다.
 */
public final class TestDatabaseImage {

    /** 만든 이미지에 주는 이름. 개발 환경 (deploy/compose.yaml, server/api/compose.yaml)과 같은 이름이다. */
    public static final String NAME = "tabnit-base-db:dev";

    private static DockerImageName built;

    private TestDatabaseImage() {
    }

    /**
     * 데이터베이스의 이미지. PostgreSQL 의 컨테이너로 띄울 수 있다.
     *
     * @throws IllegalStateException 저장소에서 이미지를 만드는 파일을 찾지 못했을 때
     */
    public static synchronized DockerImageName get() {
        if (built == null) {
            Path dockerfile = locate();
            // 지우지 않는다 (둘째 인자): 다음 실행과 다른 모듈의 시험이 같은 이미지를 다시 쓴다.
            String name = new ImageFromDockerfile(NAME, false).withDockerfile(dockerfile).get();
            built = DockerImageName.parse(name).asCompatibleSubstituteFor("postgres");
        }
        return built;
    }

    /** 지금의 폴더에서 위로 올라가며 저장소의 deploy/db/Dockerfile 을 찾는다 (시험은 모듈의 폴더에서 돈다). */
    private static Path locate() {
        Path folder = Path.of("").toAbsolutePath();
        for (Path at = folder; at != null; at = at.getParent()) {
            Path candidate = at.resolve("deploy").resolve("db").resolve("Dockerfile");
            if (Files.isRegularFile(candidate)) {
                return candidate;
            }
        }
        throw new IllegalStateException("데이터베이스의 이미지를 만드는 파일 (deploy/db/Dockerfile)을 찾지 못했습니다. 저장소 안에서 실행하세요: " + folder);
    }
}
