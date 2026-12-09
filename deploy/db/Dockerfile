# Tabnit Base 의 데이터베이스의 이미지: 공식 postgres:18 위에 pgvector 확장을 빌드해 넣은 것 (카드 M-13, D2 AD-608, AD-609).
#
# 문서 통합 (30 기능 밖의 여섯째 묶음)의 임베딩 검색 (6-9)이 조각의 벡터를 pgvector 로 둔다. 대표가 정했다: 모든 설치의
# 데이터베이스의 이미지를 이것으로 바꾸고, 공식 postgres:18 위에 우리가 빌드한다. 설치 구성, 개발 환경, 서버 시험,
# 검증 질문 실행이 모두 이 파일로 만든 이미지를 쓴다 (D2 AD-363 의 "모두 같은 것을 쓴다" 그대로다).
#
# 바탕은 지금까지 쓰던 공식 이미지 그대로다. 더하는 것은 pgvector 의 확장 파일뿐이다: 빌드 도구는 같은 걸음에서 다시 지운다.
# 확장은 이미지에 들어 있을 뿐이다: 데이터베이스에서 켜는 것 (create extension)은 그 표를 만드는 스키마 변경 파일이 한다.
# 소스는 판의 꼬리표로 받고 커밋 번호로 확인한다: 꼬리표가 다른 커밋으로 옮겨졌으면 빌드가 멈춘다.
# 이미지를 만들 때만 밖 (운영체제의 꾸러미 저장소, GitHub)에 닿는다: 설치할 때와 돌 때는 닿지 않는다.
FROM postgres:18

ARG PGVECTOR_VERSION=1.0.0
ARG PGVECTOR_COMMIT=5ffa949c3f286ec8fe3b37ec4c17dd24d2522afc

# OPTFLAGS 를 비운다: 빌드한 PC 의 CPU 에만 맞춘 코드 (-march=native)를 넣지 않는다. 이미지는 다른 PC 에서 돈다.
RUN set -eux; \
    apt-get update; \
    apt-mark hold locales; \
    apt-get install -y --no-install-recommends build-essential git ca-certificates "postgresql-server-dev-${PG_MAJOR}"; \
    git clone --depth 1 --branch "v${PGVECTOR_VERSION}" https://github.com/pgvector/pgvector.git /tmp/pgvector; \
    test "$(git -C /tmp/pgvector rev-parse HEAD)" = "${PGVECTOR_COMMIT}"; \
    make -C /tmp/pgvector clean; \
    make -C /tmp/pgvector OPTFLAGS=""; \
    make -C /tmp/pgvector install; \
    mkdir -p /usr/share/doc/pgvector; \
    cp /tmp/pgvector/LICENSE /tmp/pgvector/README.md /usr/share/doc/pgvector/; \
    rm -rf /tmp/pgvector; \
    apt-get remove -y build-essential git "postgresql-server-dev-${PG_MAJOR}"; \
    apt-get autoremove -y; \
    apt-mark unhold locales; \
    rm -rf /var/lib/apt/lists/*
