"""T-12 수용 기준: 복원한 상태가 백업한 때와 같은지 표마다 견준다 (D2 AD-510, AD-520).

감사 기록을 뺀 표는 행의 수와 내용의 해시가 같아야 한다. 감사 기록은 백업을 시작한 줄까지가 그대로이고 그 뒤의 줄은
복원의 줄뿐이어야 한다. 다르면 어느 표가 다른지 알린다. 표의 이름과 값은 지어낸 것이다.
"""

import os
import sys
import unittest

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))

from backup_restore_compare import compare  # noqa: E402

AUDIT = "audit_log"


def state(**tables):
    """표의 이름 → (행의 수, 내용의 해시)."""
    return {name: (rows, digest) for name, (rows, digest) in tables.items()}


BACKUP = state(alpha=(3, "a1"), beta=(0, "-"), audit_log=(11, "u-after-backup"))
CHANGED = state(alpha=(5, "a2"), beta=(1, "b2"), audit_log=(19, "u-changed"))
RESTORED = state(alpha=(3, "a1"), beta=(0, "-"), audit_log=(11, "u-after-restore"))
SUMMARY = {"alpha": 3, "beta": 0, "audit_log": 10}
RESTORE_TAIL = [(11, "restore", "SUCCESS")]


def run(**changes):
    given = dict(at_backup=BACKUP, changed=CHANGED, restored=RESTORED, summary=SUMMARY, audit_table=AUDIT,
                 audit_at_backup=(10, "p1"), audit_restored=(10, "p1"), audit_tail=RESTORE_TAIL)
    given.update(changes)
    return compare(**given)


class CompareTest(unittest.TestCase):

    def test_같으면_통과하고_표와_행의_수와_바뀌었던_표를_알린다(self):
        found = run()
        self.assertEqual(found["result"], "pass")
        self.assertEqual(found["differences"], [])
        self.assertEqual(found["tables"], 3)
        # 행의 수는 감사 기록을 뺀 표의 것과 감사 기록의 앞부분이다 (.summary 와 같다).
        self.assertEqual(found["rows"], 13)
        self.assertEqual(found["changedTables"], ["alpha", "beta"])
        self.assertEqual(found["audit"], {"table": AUDIT, "rowsAtBackup": 10, "addedByRestore": 1})

    def test_표의_행의_수가_다르면_그_표를_알리며_실패한다(self):
        found = run(restored=state(alpha=(4, "a1"), beta=(0, "-"), audit_log=(11, "x")))
        self.assertEqual(found["result"], "fail")
        self.assertEqual([d["table"] for d in found["differences"]], ["alpha"])
        self.assertIn("행의 수", found["differences"][0]["what"])

    def test_행의_수는_같고_내용만_달라도_실패한다(self):
        found = run(restored=state(alpha=(3, "a9"), beta=(0, "-"), audit_log=(11, "x")))
        self.assertEqual(found["result"], "fail")
        self.assertEqual([(d["table"], d["what"]) for d in found["differences"]], [("alpha", "내용의 해시가 다릅니다")])

    def test_표가_사라지거나_새로_생기면_실패한다(self):
        gone = run(restored=state(alpha=(3, "a1"), audit_log=(11, "x")))
        self.assertEqual([(d["table"], d["what"]) for d in gone["differences"]], [("beta", "복원한 뒤에 표가 없습니다")])
        added = run(restored=state(alpha=(3, "a1"), beta=(0, "-"), gamma=(1, "g"), audit_log=(11, "x")))
        self.assertEqual([(d["table"], d["what"]) for d in added["differences"]], [("gamma", "백업한 때에 없던 표입니다")])

    def test_백업_파일의_곁의_요약과_행의_수가_다르면_실패한다(self):
        found = run(summary={"alpha": 2, "beta": 0, "audit_log": 10})
        self.assertEqual(found["result"], "fail")
        self.assertEqual(found["differences"][0]["table"], "alpha")
        self.assertIn(".summary", found["differences"][0]["what"])
        # 요약에 없는 표, 요약에만 있는 표도 다르다.
        missing = run(summary={"alpha": 3, "audit_log": 10})
        self.assertEqual([d["table"] for d in missing["differences"]], ["beta"])
        extra = run(summary={"alpha": 3, "beta": 0, "delta": 4, "audit_log": 10})
        self.assertEqual([d["table"] for d in extra["differences"]], ["delta"])

    def test_감사_기록의_앞부분이_달라지면_실패한다(self):
        for restored in [(9, "p1"), (10, "p2")]:
            found = run(audit_restored=restored)
            self.assertEqual(found["result"], "fail", restored)
            self.assertEqual([d["table"] for d in found["differences"]], [AUDIT])
        # 요약의 행의 수와도 같아야 한다.
        self.assertEqual(run(summary={"alpha": 3, "beta": 0, "audit_log": 12})["result"], "fail")

    def test_감사_기록의_뒤에_복원이_아닌_줄이_있거나_복원의_줄이_없으면_실패한다(self):
        stray = run(audit_tail=[(11, "restore", "SUCCESS"), (12, "submitEdition", "SUCCESS")])
        self.assertEqual(stray["result"], "fail")
        self.assertIn("submitEdition", stray["differences"][0]["what"])
        none = run(audit_tail=[])
        self.assertEqual(none["result"], "fail")
        self.assertIn("복원의 줄이 없습니다", none["differences"][0]["what"])
        # 복원이 실패했다는 줄만 있어도 통과가 아니다.
        failed = run(audit_tail=[(11, "restore", "FAILED")])
        self.assertEqual(failed["result"], "fail")

    def test_백업한_뒤에_바꾼_것이_없으면_통과로_치지_않는다(self):
        found = run(changed=dict(BACKUP))
        self.assertEqual(found["result"], "fail")
        self.assertIn("바꾼 것이 없습니다", found["differences"][0]["what"])
        # 감사 기록만 달라진 것은 바꾼 것으로 치지 않는다.
        only_audit = run(changed=state(alpha=(3, "a1"), beta=(0, "-"), audit_log=(15, "z")))
        self.assertEqual(only_audit["result"], "fail")

    def test_다른_것이_여럿이면_표의_이름의_순으로_모두_알린다(self):
        found = run(restored=state(alpha=(4, "a9"), beta=(1, "b2"), audit_log=(11, "x")))
        self.assertEqual([d["table"] for d in found["differences"]], ["alpha", "beta"])

    def test_빈_상태는_견주지_않고_실패한다(self):
        self.assertEqual(run(at_backup={}, changed={}, restored={}, summary={})["result"], "fail")


if __name__ == "__main__":
    unittest.main()
