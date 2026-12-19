#!/usr/bin/env python3
"""바뀐 파일을 보고 CI 에서 무엇을 돌릴지 가른다 (카드 E-26, D2 AD-439).

쓰는 법: 바뀐 파일의 이름을 한 줄에 하나씩 표준 입력으로 준다.
    git diff --name-only HEAD^1 HEAD | python3 tools/ci_changes.py
"server=true|false" 와 "web=true|false" 두 줄을 낸다 (GitHub Actions 의 출력 형식).

규칙:
  - 문서 (docs/ 아래와 .md 로 끝나는 파일. API 규격 docs/api/ 와 제품에 싣는 사용 설명서는 문서가 아니다): 아무것도
    더 돌리지 않는다.
  - 화면 (web/ 아래): 화면 작업만.
  - 서버 (server/ 아래): 서버 작업과 화면 작업. 화면 시험은 실제 서버를 띄워 묻는 하나뿐인 끝에서 끝까지의 확인이다.
  - 그 밖의 모든 것 (API 규격, 제품에 싣는 사용 설명서, Pack, 도구, 배포, 검증 질문, 워크플로, 모르는 파일): 둘 다.
  - 바뀐 것을 모르면 (빈 입력) 둘 다.
덜 돌리는 쪽으로 틀리지 않는다: 모르는 것은 전부 돌린다.
"""

import sys

# docs/ 아래에 있지만 제품에 싣는 파일 (카드 E-43, D2 AD-639). 서버의 빌드가 앱에 넣고 (server/api/build.gradle.kts),
# AI 도우미가 그 절을 그대로 싣는다: 합격 기준의 확인이 그 글을 본다. 빌드가 docs/ 의 다른 파일을 싣게 되면 여기에 더한다.
SHIPPED = ("docs/manual/user-guide.md",)


def _kind(path):
    """파일 하나가 어느 쪽인가: "docs", "web", "all"."""
    if path.startswith("docs/api/") or path in SHIPPED:
        return "all"
    if path.startswith("docs/") or path.endswith(".md"):
        return "docs"
    if path.startswith("web/"):
        return "web"
    # server/ 도 여기다: 서버가 바뀌면 화면 시험도 돌린다.
    return "all"


def pick(paths):
    """(서버 작업을 돌리는가, 화면 작업을 돌리는가)."""
    kinds = {_kind(path.strip()) for path in paths if path.strip()}
    if not kinds or "all" in kinds:
        return (True, True)
    return (False, "web" in kinds)


def main():
    server, web = pick(sys.stdin.read().splitlines())
    print("server=" + ("true" if server else "false"))
    print("web=" + ("true" if web else "false"))


if __name__ == "__main__":
    main()
