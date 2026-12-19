"""E-26 수용 기준: 바뀐 파일을 보고 CI 에서 무엇을 돌릴지 가른다 (D2 AD-439).

모르는 파일이 하나라도 있으면 전부 돌린다: 덜 돌리는 쪽으로 틀리지 않는다.
"""

import os
import subprocess
import sys
import unittest

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))

from ci_changes import pick  # noqa: E402

SCRIPT = os.path.join(os.path.dirname(os.path.abspath(__file__)), "ci_changes.py")


class PickTest(unittest.TestCase):

    def test_문서만_바뀌면_둘_다_건너뛴다(self):
        self.assertEqual(pick(["docs/D9-dev-conventions.md"]), (False, False))
        self.assertEqual(pick(["docs/manual/install-operations.md", "README.md", "CLAUDE.md"]), (False, False))
        self.assertEqual(pick(["docs/manual/product-description.md"]), (False, False))
        # 모듈 폴더의 지침 파일과 Pack 의 설명 글도 문서다.
        self.assertEqual(pick(["server/core/CLAUDE.md", "web/CLAUDE.md", "packs/test-mini/README.md"]), (False, False))
        # docs/ 아래의 그림 따위도 문서다.
        self.assertEqual(pick(["docs/walkthrough/2026-11-27/01-relations.png"]), (False, False))

    def test_API_규격은_문서가_아니다_둘_다_돌린다(self):
        self.assertEqual(pick(["docs/api/openapi.yaml"]), (True, True))
        self.assertEqual(pick(["docs/D7-api-contract.md", "docs/api/openapi.yaml"]), (True, True))

    def test_제품에_싣는_사용_설명서는_문서가_아니다_둘_다_돌린다(self):
        # 서버의 빌드가 앱에 넣고 AI 도우미가 그 절을 그대로 싣는다 (카드 E-43, D2 AD-639).
        self.assertEqual(pick(["docs/manual/user-guide.md"]), (True, True))
        self.assertEqual(pick(["docs/D9-dev-conventions.md", "docs/manual/user-guide.md"]), (True, True))
        self.assertEqual(pick(["web/src/App.tsx", "docs/manual/user-guide.md"]), (True, True))
        # 이름이 비슷한 것은 문서 그대로다.
        self.assertEqual(pick(["docs/manual/user-guide.md.bak.md", "docs/user-guide.md", "packs/test-mini/user-guide.md"]),
                         (False, False))

    def test_화면만_바뀌면_서버를_건너뛴다(self):
        self.assertEqual(pick(["web/src/pages/AuditPage.tsx"]), (False, True))
        self.assertEqual(pick(["web/tests/audit.spec.ts", "web/package-lock.json", "docs/D9-dev-conventions.md"]),
                         (False, True))

    def test_서버가_바뀌면_화면_시험도_돌린다(self):
        # 화면 시험은 실제 서버를 띄워 묻는 하나뿐인 끝에서 끝까지의 확인이다 (대표가 정했다).
        self.assertEqual(pick(["server/core/src/main/java/com/altumlab/tabnit/core/ImpactQuery.java"]), (True, True))
        self.assertEqual(pick(["server/api/src/test/java/com/altumlab/tabnit/api/E2eSeedData.java"]), (True, True))
        self.assertEqual(pick(["server/api/src/main/resources/db/migration/V22__pack_rule_due_from.sql"]), (True, True))

    def test_그_밖의_것은_전부_돌린다(self):
        for path in ["packs/test-mini/rules/rules.ttl", "tools/package.sh", "deploy/install/install.sh",
                     "verify/run.sh", ".github/workflows/ci.yml", ".mcp.json", "unknown/thing.txt", "Makefile"]:
            self.assertEqual(pick([path]), (True, True), path)

    def test_하나라도_모르는_것이_섞이면_전부_돌린다(self):
        self.assertEqual(pick(["docs/D1-product-definition.md", "packs/test-mini/ontology.ttl"]), (True, True))
        self.assertEqual(pick(["web/src/App.tsx", "tools/build.sh"]), (True, True))

    def test_바뀐_것을_모르면_전부_돌린다(self):
        self.assertEqual(pick([]), (True, True))
        self.assertEqual(pick(["", "  "]), (True, True))

    def test_이름이_비슷한_것에_속지_않는다(self):
        # docs 로 시작하지만 docs/ 아래가 아니다. .md 로 끝나지 않는다.
        self.assertEqual(pick(["docs-old/file.txt"]), (True, True))
        self.assertEqual(pick(["web-tools/x.ts"]), (True, True))
        self.assertEqual(pick(["server/notes.mdx"]), (True, True))
        # 이름을 바꾼 줄 따위의 앞뒤 공백은 떼고 본다.
        self.assertEqual(pick(["  docs/D2-architecture-decisions.md  "]), (False, False))

    def test_차례가_달라도_같다(self):
        files = ["web/src/App.tsx", "docs/D9-dev-conventions.md", "server/build.gradle.kts"]
        self.assertEqual(pick(files), pick(list(reversed(files))))


class CommandTest(unittest.TestCase):
    """워크플로가 부르는 그대로 불러 본다: 표준 입력으로 받고 출력 두 줄을 낸다."""

    def run_with(self, text):
        return subprocess.run([sys.executable, SCRIPT], input=text, capture_output=True, text=True, check=True).stdout

    def test_출력은_두_줄이고_정해진_모양이다(self):
        self.assertEqual(self.run_with("docs/D1-product-definition.md\n"), "server=false\nweb=false\n")
        self.assertEqual(self.run_with("web/src/App.tsx\n"), "server=false\nweb=true\n")
        self.assertEqual(self.run_with("server/build.gradle.kts\n"), "server=true\nweb=true\n")
        self.assertEqual(self.run_with(""), "server=true\nweb=true\n")

    def test_이름에_한글과_공백이_있어도_된다(self):
        self.assertEqual(self.run_with("docs/지어낸 문서.md\n"), "server=false\nweb=false\n")


if __name__ == "__main__":
    unittest.main()
