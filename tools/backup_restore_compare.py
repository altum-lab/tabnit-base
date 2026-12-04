"""복원한 상태가 백업한 때와 같은지 표마다 견준다 (카드 T-12, D2 AD-510, AD-520. 합격 기준 5-3).

tools/backup-restore-check.sh 가 부른다. 그 스크립트가 설치한 데이터베이스에서 표마다 행의 수와 내용의 해시를 세 번
(백업한 때, 바꾼 뒤, 복원한 뒤) 떠서 넘긴다. 여기서는 견주기만 한다: 데이터베이스에 붙지 않는다.

견주는 법 (D4 3절 "야간의 확인"):
- 감사 기록을 뺀 표: 복원한 뒤의 행의 수와 내용의 해시가 백업한 때와 같다. 행의 수는 백업 파일의 곁의 .summary 와도 같다.
- 감사 기록: 백업을 시작한 줄까지의 행의 수와 내용의 해시가 그대로다 (.summary 의 행의 수와도 같다). 그 뒤의 줄은
  복원의 줄뿐이고, 복원에 성공했다는 줄이 있다. 설치 스크립트가 복원한 것을 감사 기록에 남기기 때문에 이 표만 따로 본다.
- 백업한 뒤에 바꾼 것이 실제로 있었다 (감사 기록 말고 다른 표가 달랐다). 없으면 통과로 치지 않는다.

표의 이름을 적어 두지 않는다: 넘겨받은 표를 모두 본다.
"""

import argparse
import json
import sys


def compare(at_backup, changed, restored, summary, audit_table, audit_at_backup, audit_restored, audit_tail):
    """견준 결과를 돌려준다. result 는 pass 또는 fail, differences 는 다른 것의 목록 (표의 이름의 순)."""
    differences = []

    def differ(table, what):
        differences.append({"table": table, "what": what})

    if not at_backup or not restored:
        differ("-", "견줄 표가 없습니다 (백업한 때나 복원한 뒤의 상태가 비어 있습니다)")

    ordinary = sorted((set(at_backup) | set(restored) | set(summary)) - {audit_table})
    for table in ordinary:
        before = at_backup.get(table)
        after = restored.get(table)
        if before is None and after is None:
            differ(table, ".summary 에만 있는 표입니다")
        elif after is None:
            differ(table, "복원한 뒤에 표가 없습니다")
        elif before is None:
            differ(table, "백업한 때에 없던 표입니다")
        elif before[0] != after[0]:
            differ(table, "행의 수가 다릅니다 (백업한 때 %d, 복원한 뒤 %d)" % (before[0], after[0]))
        elif before[1] != after[1]:
            differ(table, "내용의 해시가 다릅니다")
        elif table not in summary:
            differ(table, "백업 파일의 곁의 .summary 에 없는 표입니다")
        elif summary[table] != after[0]:
            differ(table, "행의 수가 .summary 와 다릅니다 (.summary %d, 복원한 뒤 %d)" % (summary[table], after[0]))

    # 감사 기록: 백업을 시작한 줄까지가 그대로인가.
    if audit_at_backup != audit_restored:
        differ(audit_table, "백업을 시작한 줄까지가 달라졌습니다 (백업한 때 %d줄, 복원한 뒤 %d줄%s)" % (
            audit_at_backup[0], audit_restored[0],
            "" if audit_at_backup[0] != audit_restored[0] else ", 내용의 해시가 다릅니다"))
    if summary.get(audit_table) != audit_at_backup[0]:
        differ(audit_table, "백업을 시작한 줄까지의 행의 수가 .summary 와 다릅니다 (.summary %s, 백업한 때 %d)" % (
            summary.get(audit_table, "없음"), audit_at_backup[0]))
    # 그 뒤의 줄은 복원의 줄뿐이고, 성공의 줄이 있다.
    strangers = sorted({action for _, action, _ in audit_tail if action != "restore"})
    if strangers:
        differ(audit_table, "백업한 뒤의 줄에 복원이 아닌 것이 있습니다: " + ", ".join(strangers))
    if not any(action == "restore" and outcome == "SUCCESS" for _, action, outcome in audit_tail):
        differ(audit_table, "복원에 성공했다는 복원의 줄이 없습니다")

    # 백업한 뒤에 바꾼 것이 실제로 있었는가.
    changed_tables = sorted(table for table in set(at_backup) | set(changed)
                            if table != audit_table and at_backup.get(table) != changed.get(table))
    if at_backup and not changed_tables:
        differ("-", "백업한 뒤에 바꾼 것이 없습니다 (감사 기록 말고 달라진 표가 없습니다): 복원을 확인한 것이 아닙니다")

    rows = sum(count for table, (count, _) in restored.items() if table != audit_table) + audit_restored[0]
    return {
        "result": "fail" if differences else "pass",
        "tables": len(restored),
        "rows": rows,
        "changedTables": changed_tables,
        "audit": {"table": audit_table, "rowsAtBackup": audit_at_backup[0], "addedByRestore": len(audit_tail)},
        "differences": differences,
    }


def read_state(path):
    state = {}
    with open(path, encoding="utf-8") as lines:
        for line in lines:
            if not line.strip():
                continue
            name, count, digest = line.rstrip("\n").split("\t")
            if name in state:
                raise ValueError("%s: 표 %s 가 두 번 나옵니다" % (path, name))
            state[name] = (int(count), digest)
    return state


def read_summary(path):
    counts = {}
    with open(path, encoding="utf-8") as lines:
        for line in lines:
            if line.startswith("rows."):
                name, count = line.strip()[len("rows."):].split("=", 1)
                counts[name] = int(count)
    return counts


def read_pair(path):
    with open(path, encoding="utf-8") as lines:
        count, digest = lines.read().strip().split("\t")
    return (int(count), digest)


def read_tail(path):
    tail = []
    with open(path, encoding="utf-8") as lines:
        for line in lines:
            if line.strip():
                number, action, outcome = line.rstrip("\n").split("\t")
                tail.append((int(number), action, outcome))
    return tail


def main(argv):
    parser = argparse.ArgumentParser(description="복원한 상태가 백업한 때와 같은지 표마다 견준다")
    for name in ["at-backup", "changed", "restored", "summary", "audit-table", "audit-at-backup", "audit-restored",
                 "audit-tail", "version", "commit", "dirty", "ran-at", "out"]:
        parser.add_argument("--" + name, required=True)
    given = parser.parse_args(argv)
    found = compare(read_state(given.at_backup), read_state(given.changed), read_state(given.restored),
                    read_summary(given.summary), given.audit_table, read_pair(given.audit_at_backup),
                    read_pair(given.audit_restored), read_tail(given.audit_tail))
    report = {"check": "backup-restore", "version": given.version, "commit": given.commit,
              "dirty": given.dirty == "yes", "ranAt": given.ran_at}
    report.update(found)
    with open(given.out, "w", encoding="utf-8") as out:
        json.dump(report, out, ensure_ascii=False, indent=2, sort_keys=True)
        out.write("\n")
    if found["result"] == "pass":
        print("[확인] 복원한 상태가 백업한 때와 같습니다: 표 %d개, 행 %d개. 백업한 뒤에 바꿨던 표 %d개가 되돌아왔습니다. "
              "감사 기록은 백업을 시작한 줄까지 %d줄이 그대로이고 복원의 줄 %d개가 붙었습니다."
              % (found["tables"], found["rows"], len(found["changedTables"]), found["audit"]["rowsAtBackup"],
                 found["audit"]["addedByRestore"]))
        print("       결과: " + given.out)
        return 0
    print("[실패] 복원한 상태가 백업한 때와 다릅니다:", file=sys.stderr)
    for difference in found["differences"]:
        print("   %s: %s" % (difference["table"], difference["what"]), file=sys.stderr)
    print("       결과: " + given.out, file=sys.stderr)
    return 1


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
