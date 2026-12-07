# 제조 안전 Pack 의 예시 입력 파일과 검증 질문의 정답을 만든다.
#
# 자료는 모두 지어낸 것이다. 구조(유형 11개, 관계 11개, 수)는 시연 자료의 설계도를 본떴다.
# 정답은 엔진을 부르지 않고, 문서(D3 6절·7절, D8 1절·2절·3절·4절, D7 의 순서)의 규칙을 이 파일에 따로 구현해 계산한다.
#
# 쓰는 법 (저장소의 맨 위에서): python3 tools/packs/manufacturing-safety-build.py packs/manufacturing-safety
# 다시 돌리면 data/ 와 questions/S-01.yaml, questions/crosscheck/S-01.yaml 을 똑같이 다시 쓴다. 정의 파일(ttl)은 손대지 않는다.
#
# 이 계산이 하지 않는 것 (그래서 이 Pack 의 질문은 이런 경우를 묻지 않는다. 그 규칙은 엔진의 일반 시험과 시험용 Pack 이 본다):
# - 길이가 같은 근거 경로가 둘일 때 관계 식별자로 가리는 것 (D3 7절). 그런 경우를 만나면 멈춘다.
#   (같은 날짜 안의 경우를 말한다. 적용일과 전날의 경로가 길이가 같은 경우는 더 늦은 날짜의 것을 남기는 규칙으로 계산한다:
#   인원 셋이 같은 공정으로 함께 옮기는 32단계의 영향 범위에 그런 대상이 있고 전수 대조가 본다.)
# - 관계 유형과 상대 개체가 같은 관계가 둘일 때 관계 식별자로 차례를 정하는 것 (D3 5절). 질문의 정답을 만들다 만나면 멈춘다
#   (전수 대조는 관계 식별자로 차례를 정한다). 관계의 식별자는 값을 그대로 잇는다: 키에 세로 막대나 역빗금이 없어야 한다
#   (이 자료에는 없다).
# - 규칙이 상위 유형을 가리킬 때 하위 유형을 포함하는 것 (D8 3절). 이 Pack 의 규칙은 상위 유형을 쓰지 않는다.
# - 값을 읽은 뒤의 표기로 다듬어 견주는 것 (25 와 25.0, D2 AD-156). 이 자료에는 그런 값이 없다.
# - 속성 값의 유효기간만 달라진 것을 그 속성이 바뀐 것으로 보는 것, 적었지만 넣지 못한 것을 바뀐 것에서 빼는 것 (D8 2절).
#   이 자료에는 유효기간 열이 없고 값이 부딪히지 않는다.
# - 속성 값을 판의 적용일과 견주는 조건 (D8 3절). 이 Pack 의 규칙은 다른 대상의 속성이나 고정 값과만 견준다.
# 아래의 MAPPING, RULES, DIRECTION 은 정의 파일을 손으로 옮긴 것이다. 정의 파일을 고치면 여기도 고친다.
import csv, io, os, sys, datetime

PACK = "manufacturing-safety"
OUT = sys.argv[1]
D = datetime.date.fromisoformat

# ── 유형과 관계 (온톨로지와 같아야 한다) ────────────────────────────
T_REG, T_REQ, T_SUB, T_SDS = "안전법규", "법정요건", "화학물질", "물질안전자료"
T_PRC, T_EQP, T_STO, T_EMI = "제조공정", "공정설비", "약품보관소", "대기배출구"
T_WRK, T_INC, T_PMT = "작업인원", "안전사고", "작업허가"
# 영향 방향: 'ST' 출발→도착, 'TS' 도착→출발, None 퍼지지 않음
DIRECTION = {"요건부과": "ST", "요건적용": "TS", "자료기술": "TS", "물질사용": "TS", "설비구성": "ST",
             "인원배치": "ST", "물질보관": "ST", "배기연결": None, "사고관련": None, "이행증빙": None, "허가대상": None}
MAX_DEPTH = 3

def eid(t, k): return "|".join([PACK, t, k])

# ── 지어낸 자료 ────────────────────────────────────────────────
# 법규의 이름은 지어낸 사내 규정의 이름이다. 실제 법령이 아니다.
REGS = [("REG-01", "사내 물질정보 게시 규정 제3조", "2024-01-01"), ("REG-02", "사내 측정 주기 관리 규정 제5조", "2024-01-01"),
        ("REG-03", "사내 위험 요인 검토 규정 제2조", "2024-01-01"), ("REG-04", "사내 약품 취급 기준 제7조", "2024-07-01"),
        ("REG-05", "사내 보호구 지급 기준 제4조", "2024-07-01"), ("REG-06", "사내 배출 관리 기준 제9조", "2025-01-01")]
# 물질: 번호, 이름, 특별관리 여부
SUBS = [("MAT-01", "불산", True), ("MAT-02", "암모니아수", False), ("MAT-03", "과산화수소", False), ("MAT-04", "황산", True),
        ("MAT-05", "삼불화질소", False), ("MAT-06", "실란", False), ("MAT-07", "포스핀", True), ("MAT-08", "아르신", True),
        ("MAT-09", "육불화텅스텐", False), ("MAT-10", "현상액", False), ("MAT-11", "감광 용제", True), ("MAT-12", "이소프로필알코올", False)]
SDS_OF = {s[0]: "SDS-" + s[0][4:] for s in SUBS}
HAZARD = ["급성독성 구분3", "피부부식성 구분1", "산화성 구분2", "피부부식성 구분1", "산화성 가스 구분1", "인화성 가스 구분1",
          "급성독성 구분2", "급성독성 구분1", "급성독성 구분2", "급성독성 구분3", "인화성 액체 구분3", "인화성 액체 구분2"]
LIMIT = ["0.5", "25", "1", "0.2", "10", "5", "0.3", "0.005", "0.5", "1", "50", "200"]
# 요건: 번호, 이름, 구분, 근거 법규, 적용 물질
REQS = [("REQ-01", "게시물 최신화", "게시", "REG-01", ["MAT-01", "MAT-04", "MAT-02", "MAT-07"]),
        ("REQ-02", "변경 교육", "교육", "REG-01", ["MAT-01", "MAT-07", "MAT-08"]),
        ("REQ-03", "측정 재실시", "측정", "REG-02", ["MAT-01", "MAT-04", "MAT-11"]),
        ("REQ-04", "위험성평가 갱신", "평가", "REG-03", ["MAT-01", "MAT-07"]),
        ("REQ-05", "보호구 사양 확인", "보호구", "REG-05", ["MAT-01", "MAT-04"]),
        ("REQ-06", "보관 표지 관리", "보관", "REG-04", ["MAT-01", "MAT-03", "MAT-02"]),
        ("REQ-07", "배출 초과 보고", "배출", "REG-06", ["MAT-01"])]
# 공정: 번호, 동, 구역, 이름, 쓰는 물질, 설비 수, 인원 수
PRCS = [("가-세정-01", "가동", "세정", "게이트 전 세정", ["MAT-01", "MAT-02", "MAT-03"], 3, 7),
        ("가-세정-02", "가동", "세정", "산화막 식각 세정", ["MAT-01"], 3, 6),
        ("가-세정-03", "가동", "세정", "감광막 제거", ["MAT-04", "MAT-03"], 2, 5),
        ("가-식각-03", "가동", "식각", "챔버 세정", ["MAT-05"], 2, 5),
        ("가-확산-02", "가동", "확산", "다결정 증착", ["MAT-06", "MAT-07"], 2, 4),
        ("가-주입-01", "가동", "확산", "고전류 이온 주입", ["MAT-08", "MAT-07"], 2, 4),
        ("나-세정-02", "나동", "세정", "접촉부 세정", ["MAT-01", "MAT-03"], 3, 6),
        ("나-증착-01", "나동", "증착", "금속 플러그 증착", ["MAT-09", "MAT-06"], 2, 5),
        ("나-노광-01", "나동", "노광", "불화아르곤 현상", ["MAT-10", "MAT-11"], 2, 5),
        ("나-연마-01", "나동", "연마", "산화막 연마", ["MAT-12"], 2, 4),
        ("다-세정-01", "다동", "세정", "연마 후 세정", ["MAT-01", "MAT-02"], 3, 5),
        ("다-노광-02", "다동", "노광", "불화크립톤 현상", ["MAT-10", "MAT-11"], 2, 4),
        ("나-세정-03", "나동", "세정", "신규 세정 설비", ["MAT-01"], 4, 0)]
STOS = [("STO-가-A", "가동 약품 공급실 A", ["MAT-01", "MAT-02", "MAT-03"]), ("STO-나-B", "나동 약품 공급실 B", ["MAT-01", "MAT-03"]),
        ("STO-다-A", "다동 약품 창고 A", ["MAT-01", "MAT-02"])]
EMIS = [("EMI-가-03", "가동 배출구 3", ["가-세정-01", "가-세정-02", "가-세정-03"]), ("EMI-나-07", "나동 배출구 7", ["나-세정-02", "나-증착-01"]),
        ("EMI-다-02", "다동 배출구 2", ["다-세정-01"])]
NAMES = ["가람", "나래", "다온", "라온", "마루", "바다", "새론", "아라", "자람", "차오름", "한울", "누리", "미르", "보람", "슬기", "이든",
         "도담", "소담", "해솔", "여울"]

def equipment():
    rows = []
    for p in PRCS:
        for i in range(1, p[5] + 1):
            planned = p[0] == "나-세정-03"
            rows.append((f"{p[0]}-E{i}", "습식 세정기" if p[2] == "세정" else "공정 챔버", "계획" if planned else "운영", p[0]))
    return rows

def workers():
    rows, n = [], 0
    for p in PRCS:
        for i in range(p[6]):
            n += 1
            role = "파트장" if i == 0 else "설비기술자" if i < 2 else "운전원"
            trained = f"2025-{1 + (n * 7) % 12:02d}-{1 + (n * 11) % 27:02d}"
            rows.append((f"W-{1000 + n}", f"{NAMES[(n - 1) % 20]} {1 + (n - 1) // 20}", role, trained, p[0]))
    return rows

EQPS = equipment()
WRKS = workers()
INCS = [("INC-2024-031", "아차사고", "2024-06-11", "다-세정-01-E2", "MAT-01"), ("INC-2025-012", "아차사고", "2025-02-03", "나-세정-02-E3", "MAT-01"),
        ("INC-2023-077", "아차사고", "2023-11-20", "가-세정-01-E2", "MAT-01"), ("INC-2025-091", "아차사고", "2025-09-05", "가-세정-02-E3", "MAT-01"),
        ("INC-2025-117", "가스 경보", "2025-09-17", "가-확산-02-E1", "MAT-07")]
PMTS = [("PMT-0917-03", "화학물질 작업", "가-세정-02"), ("PMT-0917-05", "밀폐공간 작업", "가-확산-02"),
        ("PMT-0917-11", "화기 작업", "가-세정-02"), ("PMT-0917-08", "전기 작업", "가-세정-03")]
# 요건이 적용되는 다른 대상
REQ_STO = [("REQ-06", s[0]) for s in STOS]
REQ_EMI = [("REQ-07", e[0]) for e in EMIS]
# 설비에 걸린 요건. REQ-04 는 실란을 쓰는 공정의 설비 하나에만 걸려 있어, 실란 자료가 바뀌면 깊이 4 에서야 닿는다.
REQ_EQP = [("REQ-05", "가-세정-01-E1"), ("REQ-05", "가-세정-03-E1"), ("REQ-04", "가-확산-02-E1")]
# 증빙: 변경 교육을 이수한 인원 25명 (앞의 34명 가운데 넷마다 하나를 빼고 앞에서부터 25명. W-1033 까지 닿는다)
EVID = [("REQ-02", w[0]) for i, w in enumerate(WRKS[:34]) if i % 4 != 3][:25]

# ── 입력 자료의 판 (열 이름, 행) ─────────────────────────────────
def yn(b): return "예" if b else "아니오"

def sds_rows(version_of, hazard_of, limit_of, special_of):
    rows = []
    for i, s in enumerate(SUBS):
        k = SDS_OF[s[0]]
        rows.append([k, str(version_of.get(k, 6 if i == 0 else 3 + i % 4)), revised.get(k, f"2025-{1 + i % 8:02d}-15"),
                     hazard_of.get(k, HAZARD[i]), limit_of.get(k, LIMIT[i]), yn(special_of.get(k, False))])
    return rows

revised = {}
SOURCES = {}  # 입력 자료 → [(파일 이름, 적용일, 열, 행)]
def edition(source, name, date, cols, rows): SOURCES.setdefault(source, []).append((name, date, cols, [list(map(str, r)) for r in rows]))

D0 = "2026-01-01"
edition("regulation", "regulation-v1.csv", D0, ["법규번호", "법규명칭", "시행일자"], REGS)
edition("requirement", "requirement-v1.csv", D0, ["요건번호", "요건명칭", "요건구분", "근거법규"], [r[:4] for r in REQS])
edition("requirement-substance", "requirement-substance-v1.csv", D0, ["요건번호", "물질번호"], [(r[0], m) for r in REQS for m in r[4]])
edition("requirement-storage", "requirement-storage-v1.csv", D0, ["요건번호", "보관소번호"], REQ_STO)
edition("requirement-emission", "requirement-emission-v1.csv", D0, ["요건번호", "배출구번호"], REQ_EMI)
edition("requirement-equipment", "requirement-equipment-v1.csv", D0, ["요건번호", "설비번호"], REQ_EQP)
edition("substance", "substance-v1.csv", D0, ["물질번호", "물질명칭", "특별관리여부", "자료번호"], [(s[0], s[1], yn(s[2]), SDS_OF[s[0]]) for s in SUBS])
SDS_COLS = ["자료번호", "자료판번호", "자료개정일", "유해성구분", "노출기준값", "자료특별관리"]
edition("safety-sheet", "safety-sheet-v1.csv", D0, SDS_COLS, sds_rows({}, {}, {}, {}))
edition("process", "process-v1.csv", D0, ["공정번호", "공정명칭", "소속동", "공정구역", "공정상태"],
        [(p[0], p[3], p[1], p[2], "계획" if p[0] == "나-세정-03" else "운영") for p in PRCS])
edition("process-substance", "process-substance-v1.csv", D0, ["공정번호", "물질번호"], [(p[0], m) for p in PRCS for m in p[4]])
edition("equipment", "equipment-v1.csv", D0, ["설비번호", "설비종류", "설비상태", "소속공정"], EQPS)
edition("storage", "storage-v1.csv", D0, ["보관소번호", "보관소명칭", "표지판번호"], [(s[0], s[1], 6) for s in STOS])
edition("substance-storage", "substance-storage-v1.csv", D0, ["물질번호", "보관소번호"], [(m, s[0]) for s in STOS for m in s[2]])
edition("emission-point", "emission-point-v1.csv", D0, ["배출구번호", "배출구명칭"], [e[:2] for e in EMIS])
edition("process-emission", "process-emission-v1.csv", D0, ["공정번호", "배출구번호"], [(p, e[0]) for e in EMIS for p in e[2]])
WRK_COLS = ["사번", "인원이름", "인원역할", "교육이수일", "배치공정"]
edition("worker", "worker-v1.csv", D0, WRK_COLS, WRKS)
edition("incident", "incident-v1.csv", D0, ["사고번호", "사고종류", "사고발생일", "관련설비"], [i[:4] for i in INCS])
edition("incident-substance", "incident-substance-v1.csv", D0, ["사고번호", "물질번호"], [(i[0], i[4]) for i in INCS])
edition("permit", "permit-v1.csv", D0, ["허가번호", "허가종류", "대상공정"], PMTS)
edition("evidence", "evidence-v1.csv", D0, ["요건번호", "사번"], EVID)

# 2026-09-02: 물질안전자료가 바뀐다. 불산 자료가 7판이 되며 유해성 구분이 오르고 특별관리 대상이 된다. 황산 자료는 6판에서 7판이 되며 노출기준이 바뀐다.
DA = "2026-09-02"
revised.update({"SDS-01": DA, "SDS-04": DA})
edition("safety-sheet", "safety-sheet-v2.csv", DA, SDS_COLS,
        sds_rows({"SDS-01": 7, "SDS-04": 7}, {"SDS-01": "급성독성 구분2"}, {"SDS-04": "0.1"}, {"SDS-01": True}))
# 2026-10-01: 인원이 바뀐다. W-1003 이 가-세정-01 에서 나-세정-02 로 옮기고, W-1061 이 다-세정-01 에 새로 오고, W-1052 가 빠진다.
DB = "2026-10-01"
moved = [list(w) for w in WRKS if w[0] != "W-1052"]
for w in moved:
    if w[0] == "W-1003": w[4] = "나-세정-02"
moved.append(["W-1061", "가람 4", "운전원", "2026-09-20", "다-세정-01"])
# 같은 판에서 실란을 쓰는 공정의 인원 셋은 교육 이수일만 바뀐다 (배치는 그대로다). 실란 자료의 개정일(2026-09-15)의
# 뒤, 당일, 전날이다: 규칙 0001 이 이수일을 자료의 개정일과 견주는 것의 경계를 본다.
RETRAINED = {"W-1024": "2026-09-25", "W-1038": "2026-09-15", "W-1039": "2026-09-14"}
for w in moved:
    if w[0] in RETRAINED: w[3] = RETRAINED[w[0]]
edition("worker", "worker-v2.csv", DB, WRK_COLS, moved)
# 2026-10-15: 계획이던 공정 나-세정-03 이 운영을 시작한다.
DC = "2026-10-15"
edition("process", "process-v2.csv", DC, ["공정번호", "공정명칭", "소속동", "공정구역", "공정상태"],
        [(p[0], p[3], p[1], p[2], "운영") for p in PRCS])
# 같은 날: 그 공정의 설비 넷도 운영이 된다.
edition("equipment", "equipment-v2.csv", DC, ["설비번호", "설비종류", "설비상태", "소속공정"], [(e[0], e[1], "운영", e[3]) for e in EQPS])
# 2026-10-20: 물질의 이름 하나를 고친다. 이 행은 자료를 가리키므로 자료도 변동 대상이 된다.
DG = "2026-10-20"
edition("substance", "substance-v2.csv", DG, ["물질번호", "물질명칭", "특별관리여부", "자료번호"],
        [(s[0], "암모니아수 (희석)" if s[0] == "MAT-02" else s[1], yn(s[2]), SDS_OF[s[0]]) for s in SUBS])
# 2026-11-20: 불산 자료가 한 번 더 바뀐다 (8판, 유해성 구분이 또 오른다). 실란 자료도 바뀐다 (유해성 구분).
# 실란 자료의 개정일은 2026-09-15 다: 개정된 자료가 이 판에서야 들어온다. 개정일과 판의 적용일이 다른 경우다.
DD = "2026-11-20"
# 같은 날 먼저: 공정 다-세정-01 이 불산을 더 쓰지 않는다. 이 관계는 2026-11-20 에 끝난다.
edition("process-substance", "process-substance-v2.csv", DD, ["공정번호", "물질번호"],
        [(p[0], m) for p in PRCS for m in p[4] if (p[0], m) != ("다-세정-01", "MAT-01")])
revised.update({"SDS-01": DD, "SDS-06": "2026-09-15"})
edition("safety-sheet", "safety-sheet-v3.csv", DD, SDS_COLS,
        sds_rows({"SDS-01": 8, "SDS-04": 7, "SDS-06": 5}, {"SDS-01": "급성독성 구분1", "SDS-06": "인화성 가스 구분1, 자연발화성"},
                 {"SDS-04": "0.1"}, {"SDS-01": True}))

# 2026-12-10: 새 공정 다-세정-02 를 들인다 (시연의 "새 설비와 새 물질의 변경관리"를 본떴다. D2 AD-400). 모두 계획 상태다.
# 새 물질 둘(하나는 특별관리 물질이다)과 그 자료 둘, 새 공정 하나, 새 설비 넷(셋은 습식 세정기, 하나는 약액 공급 장치),
# 나-연마-01 에서 옮겨 오는 인원 셋, 새 공정의 배기 연결 하나, 새 공정이 쓰는 물질 셋(새 물질 둘과 이미 있던 불산).
# 모두 같은 날이고 투입하는 차례가 정답에 닿는다: 공정이 물질을 쓰게 되는 판이 마지막이라 그때 인원이 이미 배치되어 있다.
DH = "2026-12-10"
NEW_SUBS = [("MAT-13", "구연산 세정액", False, "SDS-13", "피부자극성 구분2", "10"), ("MAT-14", "불화암모늄 혼합액", True, "SDS-14", "급성독성 구분3", "0.5")]
NEW_PRC = ("다-세정-02", "다동", "세정", "신규 약액 세정")
edition("safety-sheet", "safety-sheet-v4.csv", DH, SDS_COLS, SOURCES["safety-sheet"][-1][3] + [[m[3], "1", "2026-11-28", m[4], m[5], yn(m[2])] for m in NEW_SUBS])
edition("substance", "substance-v3.csv", DH, ["물질번호", "물질명칭", "특별관리여부", "자료번호"],
        SOURCES["substance"][-1][3] + [[m[0], m[1], yn(m[2]), m[3]] for m in NEW_SUBS])
edition("process", "process-v3.csv", DH, ["공정번호", "공정명칭", "소속동", "공정구역", "공정상태"],
        SOURCES["process"][-1][3] + [[NEW_PRC[0], NEW_PRC[3], NEW_PRC[1], NEW_PRC[2], "계획"]])
edition("equipment", "equipment-v3.csv", DH, ["설비번호", "설비종류", "설비상태", "소속공정"],
        SOURCES["equipment"][-1][3] + [[f"{NEW_PRC[0]}-E{i}", "습식 세정기" if i < 4 else "약액 공급 장치", "계획", NEW_PRC[0]] for i in range(1, 5)])
# 나-연마-01 의 인원 넷 가운데 파트장을 뺀 셋이 옮겨 온다.
JOINING = [w[0] for w in WRKS if w[4] == "나-연마-01"][1:]
edition("worker", "worker-v3.csv", DH, WRK_COLS, [[w[0], w[1], w[2], w[3], NEW_PRC[0] if w[0] in JOINING else w[4]] for w in SOURCES["worker"][-1][3]])
edition("process-emission", "process-emission-v2.csv", DH, ["공정번호", "배출구번호"], SOURCES["process-emission"][-1][3] + [[NEW_PRC[0], "EMI-다-02"]])
edition("process-substance", "process-substance-v3.csv", DH, ["공정번호", "물질번호"],
        SOURCES["process-substance"][-1][3] + [[NEW_PRC[0], m] for m in ("MAT-01", "MAT-13", "MAT-14")])

# 시나리오: 투입하는 차례
# 물질안전자료를 화학물질보다 먼저 넣는다: 화학물질의 행이 물질안전자료를 가리킨다. 거꾸로 넣으면 화학물질의 첫 판에
# 참조로만 만들어진 개체의 알림이 물질마다 나온다 (D2 AD-378, AD-382). 첫 판들이라 차례는 정답에 닿지 않는다.
ORDER = ["regulation", "requirement", "safety-sheet", "substance", "process", "process-substance", "equipment", "storage",
         "substance-storage", "emission-point", "process-emission", "worker", "incident", "incident-substance", "permit", "evidence",
         "requirement-substance", "requirement-storage", "requirement-emission", "requirement-equipment"]
STEPS = [(s, 0) for s in ORDER] + [("safety-sheet", 1), ("worker", 1), ("process", 1), ("equipment", 1), ("substance", 1), ("process-substance", 1), ("safety-sheet", 2),
                                         ("safety-sheet", 3), ("substance", 2), ("process", 2), ("equipment", 2), ("worker", 2), ("process-emission", 1), ("process-substance", 2)]

# ── 매핑 (매핑 파일과 같아야 한다): 행 → 개체의 속성, 관계 ─────────────────
# 입력 자료 → (키 열, 주 개체 (유형, 열), 개체 [(유형, 열, {속성: 열})], 관계 [(관계 유형, (출발 유형, 열), (도착 유형, 열))])
MAPPING = {
    "regulation": (["법규번호"], (T_REG, "법규번호"), [(T_REG, "법규번호", {"법규명칭": "법규명칭", "시행일자": "시행일자"})], []),
    "requirement": (["요건번호"], (T_REQ, "요건번호"), [(T_REQ, "요건번호", {"요건명칭": "요건명칭", "요건구분": "요건구분"})],
                    [("요건부과", (T_REG, "근거법규"), (T_REQ, "요건번호"))]),
    "requirement-substance": (["요건번호", "물질번호"], (T_REQ, "요건번호"), [], [("요건적용", (T_REQ, "요건번호"), (T_SUB, "물질번호"))]),
    "requirement-storage": (["요건번호", "보관소번호"], (T_REQ, "요건번호"), [], [("요건적용", (T_REQ, "요건번호"), (T_STO, "보관소번호"))]),
    "requirement-emission": (["요건번호", "배출구번호"], (T_REQ, "요건번호"), [], [("요건적용", (T_REQ, "요건번호"), (T_EMI, "배출구번호"))]),
    "requirement-equipment": (["요건번호", "설비번호"], (T_REQ, "요건번호"), [], [("요건적용", (T_REQ, "요건번호"), (T_EQP, "설비번호"))]),
    "substance": (["물질번호"], (T_SUB, "물질번호"), [(T_SUB, "물질번호", {"물질명칭": "물질명칭", "특별관리여부": "특별관리여부"})],
                  [("자료기술", (T_SUB, "물질번호"), (T_SDS, "자료번호"))]),
    "safety-sheet": (["자료번호"], (T_SDS, "자료번호"), [(T_SDS, "자료번호", {"자료판번호": "자료판번호", "자료개정일": "자료개정일",
                     "유해성구분": "유해성구분", "노출기준값": "노출기준값", "자료특별관리": "자료특별관리"})], []),
    "process": (["공정번호"], (T_PRC, "공정번호"), [(T_PRC, "공정번호", {"공정명칭": "공정명칭", "소속동": "소속동", "공정구역": "공정구역",
                "공정상태": "공정상태"})], []),
    "process-substance": (["공정번호", "물질번호"], (T_PRC, "공정번호"), [], [("물질사용", (T_PRC, "공정번호"), (T_SUB, "물질번호"))]),
    "equipment": (["설비번호"], (T_EQP, "설비번호"), [(T_EQP, "설비번호", {"설비종류": "설비종류", "설비상태": "설비상태"})],
                  [("설비구성", (T_PRC, "소속공정"), (T_EQP, "설비번호"))]),
    "storage": (["보관소번호"], (T_STO, "보관소번호"), [(T_STO, "보관소번호", {"보관소명칭": "보관소명칭", "표지판번호": "표지판번호"})], []),
    "substance-storage": (["물질번호", "보관소번호"], (T_SUB, "물질번호"), [], [("물질보관", (T_SUB, "물질번호"), (T_STO, "보관소번호"))]),
    "emission-point": (["배출구번호"], (T_EMI, "배출구번호"), [(T_EMI, "배출구번호", {"배출구명칭": "배출구명칭"})], []),
    "process-emission": (["공정번호", "배출구번호"], (T_PRC, "공정번호"), [], [("배기연결", (T_PRC, "공정번호"), (T_EMI, "배출구번호"))]),
    "worker": (["사번"], (T_WRK, "사번"), [(T_WRK, "사번", {"인원이름": "인원이름", "인원역할": "인원역할", "교육이수일": "교육이수일"})],
               [("인원배치", (T_PRC, "배치공정"), (T_WRK, "사번"))]),
    "incident": (["사고번호"], (T_INC, "사고번호"), [(T_INC, "사고번호", {"사고종류": "사고종류", "사고발생일": "사고발생일"})],
                 [("사고관련", (T_INC, "사고번호"), (T_EQP, "관련설비"))]),
    "incident-substance": (["사고번호", "물질번호"], (T_INC, "사고번호"), [], [("사고관련", (T_INC, "사고번호"), (T_SUB, "물질번호"))]),
    "permit": (["허가번호"], (T_PMT, "허가번호"), [(T_PMT, "허가번호", {"허가종류": "허가종류"})],
               [("허가대상", (T_PMT, "허가번호"), (T_PRC, "대상공정"))]),
    "evidence": (["요건번호", "사번"], (T_REQ, "요건번호"), [], [("이행증빙", (T_REQ, "요건번호"), (T_WRK, "사번"))]),
}
# 규칙 (규칙 파일과 같아야 한다):
# 번호 → (우선순위, 변동의 종류, 걸리는 입력 자료, 바뀐 것(속성이나 관계 유형. None 이면 무엇이 바뀌든), 대상 쪽, 대상 유형, 조건들, 기한 일수)
# 조건: (보는 쪽, "type", 유형) / (보는 쪽, 속성, 값) / (보는 쪽, 속성, "<", (다른 쪽, 다른 속성))
RULES = {
    "0001": (1, {"CHANGED"}, {"safety-sheet"}, {"유해성구분", "노출기준값"}, "IMPACT", T_WRK,
             [("CHANGE", "type", T_SDS), ("IMPACT", "교육이수일", "<", ("CHANGE", "자료개정일"))], 14),
    "0002": (2, {"CHANGED"}, {"safety-sheet"}, {"유해성구분"}, "IMPACT", T_EQP, [("CHANGE", "type", T_SDS), ("IMPACT", "설비상태", "운영")], 7),
    "0003": (2, {"CHANGED"}, {"safety-sheet"}, {"유해성구분"}, "IMPACT", T_STO, [("CHANGE", "type", T_SDS)], 7),
    "0004": (1, {"CHANGED"}, {"safety-sheet"}, None, "CHANGE", T_SDS, [], 3),
    "0005": (1, {"CHANGED"}, {"safety-sheet"}, {"자료특별관리"}, "IMPACT", T_WRK, [("CHANGE", "type", T_SDS), ("CHANGE", "자료특별관리", "예")], 30),
    "0006": (2, {"ADDED", "CHANGED"}, {"worker"}, {"인원배치"}, "CHANGE", T_WRK, [], 10),
    # 0007 ~ 0017: 새로 들인 것(추가)에 걸리는 변경관리의 규칙 (D2 AD-400).
    "0007": (1, {"ADDED"}, {"substance"}, None, "CHANGE", T_SUB, [], 7),
    "0008": (2, {"ADDED"}, {"process-substance"}, None, "CHANGE", T_PRC, [], 7),
    "0009": (1, {"ADDED"}, {"process-substance"}, None, "CHANGE", T_PRC, [], 14),
    "0010": (2, {"ADDED"}, {"process"}, None, "CHANGE", T_PRC, [], 30),
    "0011": (1, {"ADDED"}, {"process-substance"}, None, "IMPACT", T_WRK, [("CHANGE", "type", T_PRC)], 14),
    "0012": (2, {"ADDED"}, {"substance"}, None, "CHANGE", T_SUB, [("CHANGE", "type", T_SUB), ("CHANGE", "특별관리여부", "예")], 30),
    "0013": (2, {"ADDED"}, {"process-substance"}, None, "IMPACT", T_WRK, [("CHANGE", "type", T_PRC)], 21),
    "0014": (1, {"ADDED"}, {"equipment"}, None, "CHANGE", T_EQP, [("CHANGE", "type", T_EQP), ("CHANGE", "설비종류", "습식 세정기")], 10),
    "0015": (2, {"ADDED"}, {"process-emission"}, None, "CHANGE", T_EMI, [], 30),
    "0016": (3, {"ADDED"}, {"process"}, None, "CHANGE", T_PRC, [], 30),
    "0017": (1, {"ADDED"}, {"equipment"}, None, "CHANGE", T_EQP, [], 10),
}

# ── 문서의 규칙을 따로 구현한 계산 ────────────────────────────────
def key_of(source, row, cols):
    return "|".join(row[cols.index(c)] for c in MAPPING[source][0])

def row_facts(source, row, cols):
    """행이 만드는 것: 개체(참조 포함), 속성 값, 관계."""
    _, primary, entities, relations = MAPPING[source]
    v = lambda c: row[cols.index(c)]
    ents, attrs, rels = [], {}, []
    for t, c, props in entities:
        ents.append(eid(t, v(c)))
        for p, pc in props.items():
            if v(pc) != "": attrs[(eid(t, v(c)), p)] = v(pc)
    for rt, (st, sc), (tt, tc) in relations:
        if v(sc) == "" or v(tc) == "": continue
        rels.append((rt, eid(st, v(sc)), eid(tt, v(tc))))
        ents += [eid(st, v(sc)), eid(tt, v(tc))]
    prim = eid(primary[0], v(primary[1]))
    if prim not in ents: ents.append(prim)
    return prim, sorted(set(ents)), attrs, rels

REL, ATT = [], []   # 관계 [rt, s, t, from, to, source, 판 번호], 속성 [entity, prop, value, from, to, source]
IMPACTS, ACTIONS = {}, {}
EDITION_NO, EVENTS = {}, {}  # 단계 → 변동 [(항목의 키, 종류, 주 개체, 변동 대상, 적용일, 입력 자료, 판 번호, 바뀐 것)]

def changed_names(old, new):
    """그 행에서 바뀐 속성과 관계 유형의 이름 (D2 AD-291). 추가는 넣은 것 전부 (old 가 없다), 삭제는 넣었던 것 전부 (new 가 없다)."""
    old_att, old_rel = (old[2], set(old[3])) if old else ({}, set())
    new_att, new_rel = (new[2], set(new[3])) if new else ({}, set())
    names = {k[1] for k in set(old_att) | set(new_att) if old_att.get(k) != new_att.get(k)}
    return names | {rel[0] for rel in old_rel ^ new_rel}
PREV = {}
CHANGED_VALUES = {}  # (단계, 항목의 키) → [(개체, 속성, 이전 값, 새 값)]

def changed_values(old, new):
    """그 행에서 바뀐 속성의 이전 값과 새 값 (D5 5절 change_event_changed_value, D2 AD-367). 바뀐 속성의 이름과 같은 기준이다:
    추가는 넣은 것 전부 (이전 값이 없다), 삭제는 넣었던 것 전부 (새 값이 없다), 변경은 두 판에서 다른 것. 개체, 속성의 이름 순."""
    old_att = old[2] if old else {}
    new_att = new[2] if new else {}
    return [(k[0], k[1], old_att.get(k), new_att.get(k)) for k in sorted(set(old_att) | set(new_att)) if old_att.get(k) != new_att.get(k)]
def ingest(step_no, source, idx):
    name, date, cols, rows = SOURCES[source][idx]
    EDITION_NO[source] = EDITION_NO.get(source, 0) + 1
    new = {key_of(source, r, cols): row_facts(source, r, cols) for r in rows}
    old = PREV.get(source, {})
    events = []
    if source in PREV:
        for k in sorted(set(new) | set(old)):
            if k in new and k not in old: kind, targets, prim = "ADDED", new[k][1], new[k][0]
            elif k in old and k not in new: kind, targets, prim = "REMOVED", old[k][1], old[k][0]
            elif new[k][2] != old[k][2] or new[k][3] != old[k][3]:
                kind, targets, prim = "CHANGED", sorted(set(new[k][1]) | set(old[k][1])), new[k][0]
            else: continue
            events.append((k, kind, prim, targets, date, source, EDITION_NO[source], changed_names(old.get(k), new.get(k))))
            CHANGED_VALUES[(step_no, k)] = changed_values(old.get(k), new.get(k))
    # 관계: 이 입력 자료가 넣은 것 가운데 새 판에 없는 것은 적용일로 끝내고, 새로 생긴 것은 적용일부터 시작한다.
    now_rels = {rel for f in new.values() for rel in f[3]}
    for r in REL:
        if r[5] == source and r[4] is None and (r[0], r[1], r[2]) not in now_rels: r[4] = date
    live = {(r[0], r[1], r[2]) for r in REL if r[5] == source and r[4] is None}
    for rel in sorted(now_rels - live): REL.append([rel[0], rel[1], rel[2], date, None, source, EDITION_NO[source]])
    now_att = {k: val for f in new.values() for k, val in f[2].items()}
    for a in ATT:
        if a[5] == source and a[4] is None and now_att.get((a[0], a[1])) != a[2]: a[4] = date
    live_att = {(a[0], a[1]) for a in ATT if a[5] == source and a[4] is None}
    for k, val in sorted(now_att.items()):
        if k not in live_att: ATT.append([k[0], k[1], val, date, None, source])
    PREV[source] = new
    EVENTS[step_no] = events
    # 영향 범위와 조치는 판을 투입한 직후의 자료로 계산해 둔다 (D2 AD-119). 뒤에 들어온 판은 닿지 않는다.
    for e in events:
        IMPACTS[(step_no, e[0])] = impact(e)
        ACTIONS[(step_no, e[0])] = actions(e)

def valid(item_from, item_to, day): return item_from <= day and (item_to is None or day < item_to)

def attr(entity, prop, day, prev):
    for d in (day, prev):
        for a in ATT:
            if a[0] == entity and a[1] == prop and valid(a[3], a[4], d): return a[2]
    return None

def type_of(entity): return entity.split("|")[1]

def bfs(starts, day):
    """그 날짜에 유효한 관계로 영향 방향대로 따라간다. 대상 → (깊이, 경로, 시작한 변동 대상). 한계 너머까지 본다."""
    found, frontier, depth = {}, [(s, [], s) for s in sorted(starts)], 0
    seen = set(starts)
    while frontier:
        depth += 1
        nxt = {}
        for node, path, start in frontier:
            for r in REL:
                if not valid(r[3], r[4], day) or DIRECTION[r[0]] is None: continue
                if DIRECTION[r[0]] == "ST" and r[1] == node: other = r[2]
                elif DIRECTION[r[0]] == "TS" and r[2] == node: other = r[1]
                else: continue
                if other in seen: continue
                cand = (path + [(r[0], r[1], r[2], r[3])], start)
                # 길이가 같은 경로가 둘이면 관계 식별자로 가려야 한다. 이 자료에는 그런 경우가 없어야 한다 (있으면 멈춘다).
                if other in nxt and nxt[other] != cand: raise SystemExit(f"경로가 둘이다: {other}")
                nxt[other] = cand
        for other, (path, start) in nxt.items():
            found[other] = (depth, path, start)
            seen.add(other)
        frontier = [(o, p, s) for o, (p, s) in nxt.items()]
    return found

def impact(event):
    _, kind, prim, targets, date, source, edition_no, _ = event
    day = date
    prev = (D(date) - datetime.timedelta(days=1)).isoformat()
    on_prev, on_day = bfs(targets, prev), bfs(targets, day)
    merged = {}
    for o in set(on_prev) | set(on_day):
        a, b = on_prev.get(o), on_day.get(o)
        # 더 짧은 경로를, 길이가 같으면 더 늦은 날짜(적용일)의 경로를 남긴다.
        if b is not None and (a is None or b[0] <= a[0]): merged[o] = (b[0], b[1], b[2], day)
        else: merged[o] = (a[0], a[1], a[2], prev)
    within = {o: v for o, v in merged.items() if v[0] <= MAX_DEPTH}
    # 한계에서 멈췄다: 어느 날짜에서든 최대 깊이 너머에 합친 결과(깊이 안)에 없는 대상이 있다.
    truncated = any(o not in within for o in list(on_prev) + list(on_day))
    ordered = sorted(within.items(), key=lambda kv: (kv[1][0], type_of(kv[0]), kv[0]))
    return ordered, truncated, day, prev

# 담당자 배정 (D6 8절 assignments.ttl, D2 AD-450, AD-453). 규칙의 역할과 배정 표를 엔진과 따로 여기에 적는다:
# packs/manufacturing-safety/rules/rules.ttl 의 tabnit:assigneeRole, assignments.ttl 과 같아야 한다.
# 역할마다 (범위 속성, {범위 값: 담당자}, 그 밖의 담당자). 범위 속성이 없으면 그 밖의 줄만 쓴다.
ROLE_OF = {"0001": "교육", "0011": "교육", "0005": "보건", "0006": "보건", "0013": "보건", "0002": "설비", "0014": "설비",
           "0017": "설비", "0003": "물질 관리", "0004": "물질 관리", "0007": "물질 관리", "0012": "물질 관리", "0015": "환경",
           "0008": "공정 안전", "0009": "공정 안전", "0010": "공정 안전", "0016": "공정 안전"}
ASSIGN = {"교육": (None, {}, "ms-training"), "보건": (None, {}, "ms-health"), "설비": (None, {}, "ms-facility"),
          "물질 관리": (None, {}, "ms-chemical"), "환경": (None, {}, "ms-env"),
          "공정 안전": ("소속동", {"가동": "ms-process-ga", "나동": "ms-process-na", "다동": "ms-process-da"}, "ms-process")}

def assignee(no, target, day, prev):
    """조치의 담당자. 역할이 없는 규칙이면 None (미배정). 범위 속성의 값은 조건이 보는 값과 같은 날의 값이다."""
    role = ROLE_OF.get(no)
    if role is None: return None
    scope, by_value, rest = ASSIGN[role]
    value = attr(target, scope, day, prev) if scope else None
    return by_value.get(value, rest)

def actions(event):
    key, kind, prim, targets, date, source, edition_no, changed = event
    ordered, truncated, day, prev = impact(event)
    out = []
    for no, (priority, kinds, sources, changed_any, side, target_type, conds, due) in RULES.items():
        if kind not in kinds: continue
        # 걸리는 입력 자료에서 나온 변동이고, 적은 것 가운데 하나가 그 행에서 바뀌었어야 한다 (D2 AD-290, AD-291).
        if source not in sources: continue
        if changed_any is not None and not (changed_any & changed): continue
        candidates = [(o, v[2]) for o, v in ordered] if side == "IMPACT" else [(t, t) for t in sorted(targets, key=lambda t: (type_of(t), t))]
        for target, start in candidates:
            if type_of(target) != target_type: continue
            ok = True
            for cond in conds:
                subject, what, value = cond[0], cond[1], cond[2]
                who = start if subject == "CHANGE" else target
                if what == "type": ok &= type_of(who) == value
                elif value == "<":
                    # 다른 대상의 속성과 견준다. 어느 한쪽에 값이 없으면 만족하지 않는다 (D2 AD-292). 날짜는 2026-09-15 의 꼴이라 글자로 견줘도 날짜 순이다.
                    other = attr(start if cond[3][0] == "CHANGE" else target, cond[3][1], day, prev)
                    mine = attr(who, what, day, prev)
                    ok &= mine is not None and other is not None and mine < other
                else: ok &= attr(who, what, day, prev) == value
            if ok:
                due_date = (D(date) + datetime.timedelta(days=due)).isoformat()
                out.append((due_date, priority, no, target, prim, source, edition_no, assignee(no, target, day, prev)))
    # 제품이 내놓는 순서: 기한, 우선순위, 규칙 번호, 대상의 식별자 (D2 AD-243)
    return sorted(out)

def relations_as_of(entity, day):
    rows = []
    for r in REL:
        if valid(r[3], r[4], day) and entity in (r[1], r[2]):
            other = r[2] if r[1] == entity else r[1]
            rows.append((r[0], other, r[1], r[2], r[3], r[4]))
    keys = [(r[0], r[1]) for r in rows]
    if len(keys) != len(set(keys)): raise SystemExit(f"관계 유형과 상대가 같은 관계가 둘이다: {entity}")
    return sorted(rows)


for n, (source, idx) in enumerate(STEPS, start=1): ingest(n, source, idx)

# ── 파일 쓰기 ─────────────────────────────────────────────────
os.makedirs(os.path.join(OUT, "data"), exist_ok=True)
os.makedirs(os.path.join(OUT, "questions"), exist_ok=True)
for source, editions in SOURCES.items():
    for name, date, cols, rows in editions:
        buf = io.StringIO()
        w = csv.writer(buf, lineterminator="\n")
        w.writerow(cols)
        w.writerows(rows)
        open(os.path.join(OUT, "data", name), "w", encoding="utf-8").write(buf.getvalue())

def ref(entity):
    _, t, k = entity.split("|")
    return "{ type: %s, key: %s }" % (t, k)

def find(step, key):
    for e in EVENTS[step]:
        if e[0] == key: return e
    raise SystemExit(f"{step}단계에 {key} 의 변동이 없다")

STEP_A, STEP_B, STEP_C, STEP_E, STEP_G, STEP_F, STEP_D, STEP_H1, STEP_H2, STEP_H3, STEP_H4, STEP_H5, STEP_H6, STEP_H7 = (len(ORDER) + i for i in range(1, 15))
y = []
y.append("""# 제조 안전 Pack 의 검증 질문. 형식은 D4 3절이다.
#
# 상태: Q-01 ~ Q-26 은 확정 (2026-11-22, D2 AD-315). Q-27 부터는 초안이다 (2026-11-26, D2 AD-400: 새 공정을 들이는 판을 더했다.
# 대표가 확정하기 전이다). 자료나 규칙을 바꿔 정답이 달라지면 다시 확정한다 (D4 4절: 정답은 대표가 정한다).
# 모든 이름과 값은 지어낸 것이다. 실제 회사, 현장, 법령, 문서와 관계가 없다.
#
# 정답을 만든 방법: 자료가 커서 (개체 157개) 손으로 적지 않았다. 예시 입력 파일에서 문서의 규칙
# (D3 6절·7절의 변동 대상과 영향 범위, D8 의 두 날짜와 규칙의 조건, D7 의 순서)을 엔진과 따로 구현한 계산으로 만들었다.
# 제품이 낸 답을 옮겨 적은 것이 아니다. 질문마다 무엇 때문에 그 답인지를 주석으로 적었다.
#
# 개체는 유형의 이름과 입력의 키로 가리킨다. 목록의 순서는 제품이 내놓는 순서다 (D4 4절, D2 AD-282).
# 영향 범위와 조치는 판을 투입한 직후에 그때의 자료로 한 번 계산해 저장한 것이다 (D2 AD-119).
# 영향이 퍼지는 길: 물질안전자료 → 화학물질 → 제조공정·약품보관소·법정요건 → 공정설비·작업인원 (최대 깊이 3).
#
# 이 질문들이 묻지 않는 것: 길이가 같은 근거 경로가 둘인 경우, 관계 유형과 상대 개체가 같은 관계가 둘인 경우.
# 정답을 만든 계산이 그 두 규칙(관계 식별자로 가리기)을 구현하지 않아 그런 자료를 넣지 않았다.
# 그 규칙은 엔진의 일반 시험과 시험용 Pack 의 질문이 본다.
""")
y.append("scenario:\n  id: S-01\n  title: 물질안전자료가 두 번 바뀌고 인원이 옮기고 공정이 운영을 시작하고 물질의 이름을 고치고 물질 하나를 쓰지 않게 되고 새 공정을 들인다\n  steps:")
y.append("    # 2026-01-01: 처음 자료가 들어온다. 모두 첫 판이라 변동은 없다.")
for n, (source, idx) in enumerate(STEPS, start=1):
    name, date, _, _ = SOURCES[source][idx]
    note = {STEP_A: "    # 2026-09-02: 불산 자료(SDS-01)가 7판이 되며 유해성 구분이 오르고 특별관리 대상이 된다. 황산 자료(SDS-04)는 7판이 되며 노출기준이 바뀐다.",
            STEP_B: "    # 2026-10-01: W-1003 이 가-세정-01 에서 나-세정-02 로 옮기고, W-1061 이 새로 오고, W-1052 가 빠진다. 인원 셋(W-1024, W-1038, W-1039)은 교육 이수일만 바뀐다.",
            STEP_G: "    # 2026-10-20: 물질 MAT-02 의 이름을 고친다. 물질의 행은 자료를 가리키므로 자료 SDS-02 도 변동 대상이 된다.",
            STEP_C: "    # 2026-10-15: 계획이던 공정 나-세정-03 이 운영을 시작한다. 같은 날 그 공정의 설비 넷도 운영이 된다.",
            STEP_F: "    # 2026-11-20: 공정 다-세정-01 이 불산을 더 쓰지 않는다. 그 뒤에 같은 날의 물질안전자료가 들어온다 (차례가 정답에 닿는다).",
            STEP_D: "    # 2026-11-20: 불산 자료가 한 번 더 바뀐다 (8판, 유해성 구분이 또 오른다). 실란 자료(SDS-06)도 유해성 구분이 바뀐다. 실란 자료의 개정일은 2026-09-15 다.",
            STEP_H1: "    # 2026-12-10: 새 공정 다-세정-02 를 들인다. 새 물질 둘(MAT-13, 특별관리 물질인 MAT-14)과 그 자료, 새 공정, 새 설비 넷, 옮겨 오는 인원 셋, 배기 연결, 공정이 쓰는 물질 셋이 차례로 들어온다 (차례가 정답에 닿는다)."}.get(n)
    if note: y.append(note)
    y.append("    - { step: %d, inputSource: %s, file: data/%s, effectiveDate: %s }" % (n, source, name, date))
y.append("\n# 시점: 과거 2026-01-01 과 2026-09-30 / 2026-10-01 (인원이 옮기는 경계), 현재 2026-12-01 (새 공정을 들이기 전의 마지막 판 뒤), 2026-12-10 (새 공정을 들인 날).\n\nquestions:\n")

def q_relations(qid, title, t, k, day, why):
    y.append("  - id: %s\n    kind: relations-as-of\n    title: %s\n    asOf: %s\n    entity: { type: %s, key: %s }" % (qid, title, day, t, k))
    y.append("    # " + why)
    rows = relations_as_of(eid(t, k), day)
    if not rows:
        y.append("    expect:\n      relations: []\n")
        return
    y.append("    expect:\n      relations:")
    for rt, other, s, tgt, f, to in rows:
        y.append("        - { type: %s, source: %s, target: %s, validFrom: %s, validTo: %s }" % (rt, ref(s), ref(tgt), f, to or "null"))
    y.append("")

def key_list(key):
    """항목의 키를 열마다 나눠 적는다 (키 열이 둘인 입력 자료: 공정 번호와 물질 번호)."""
    return ", ".join(key.split("|"))

def q_changes(qid, title, step, why):
    y.append("  - id: %s\n    kind: changes\n    title: %s\n    step: %d\n    # %s\n    expect:\n      changes:" % (qid, title, step, why))
    for e in EVENTS[step]:
        y.append("        - { itemKey: [%s], kind: %s }" % (key_list(e[0]), e[1].lower()))
    y.append("")

def q_impact(qid, title, step, key, why):
    e = find(step, key)
    ordered, truncated, day, prev = IMPACTS[(step, key)]
    y.append("  - id: %s\n    kind: impact\n    title: %s\n    change: { step: %d, itemKey: [%s] }\n    # %s\n    expect:\n      targets:" % (qid, title, step, key_list(key), why))
    by_type, by_depth = {}, {}
    for o, (depth, path, start, used) in ordered:
        rels = ", ".join("{ type: %s, source: %s, target: %s }" % (p[0], ref(p[1]), ref(p[2])) for p in path)
        y.append("        - entity: %s\n          depth: %d\n          path: { from: %s, asOf: %s, relations: [ %s ] }" % (ref(o), depth, ref(start), used, rels))
        by_type[type_of(o)] = by_type.get(type_of(o), 0) + 1
        by_depth[depth] = by_depth.get(depth, 0) + 1
    if not ordered: y[-1] = y[-1] + " []"
    y.append("      countsByType: { %s }" % ", ".join("%s: %d" % kv for kv in sorted(by_type.items())))
    y.append("      countsByDepth: { %s }" % ", ".join("%d: %d" % kv for kv in sorted(by_depth.items())))
    y.append("      truncated: %s\n" % ("true" if truncated else "false"))
    return ordered, truncated

def q_actions(qid, title, step, key, why):
    e = find(step, key)
    acts = ACTIONS[(step, key)]
    y.append("  - id: %s\n    kind: actions\n    title: %s\n    change: { step: %d, itemKey: [%s] }\n    # %s\n    expect:\n      actions:%s" % (qid, title, step, key_list(key), why, "" if acts else " []"))
    for due, priority, no, target, prim, source, edition_no, who in acts:
        y.append('        - { rule: "%s", priority: %d, target: %s, dueDate: %s, assignee: %s, basis: { entity: %s, inputSource: %s, edition: %d } }'
                 % (no, priority, ref(target), due, who or "null", ref(prim), source, edition_no))
    y.append("")
    return acts

y.append("  # ── 시점 조회 ──────────────────────────────────────────────\n")
q_relations("Q-01", "처음 자료가 들어온 날, 불산(MAT-01)의 관계", T_SUB, "MAT-01", "2026-01-01",
            "시작일 당일이라 들어온다. 불산을 쓰는 공정 다섯, 보관소 셋, 걸린 요건 일곱, 관련 사고 넷, 자료 하나다. 순서는 관계 유형, 상대 개체.")
q_relations("Q-02", "W-1003 이 옮기기 전날의 관계 (종료일 전날)", T_WRK, "W-1003", "2026-09-30",
            "배치는 2026-10-01 에 끝난다. 전날에는 가-세정-01 의 배치가 아직 유효하다. 변경 교육의 증빙도 이 인원을 가리킨다.")
q_relations("Q-03", "W-1003 이 옮긴 날의 관계 (종료일 당일, 새 시작일 당일)", T_WRK, "W-1003", "2026-10-01",
            "가-세정-01 의 배치는 이날 끝나 들지 않고, 나-세정-02 의 배치가 이날 시작해 든다.")
q_relations("Q-04", "W-1052 가 빠진 날의 관계", T_WRK, "W-1052", "2026-10-01",
            "인원의 행이 사라져 배치는 2026-10-01 에 끝났다. 이 인원을 가리키는 다른 관계가 없으면 빈 목록이다.")
q_relations("Q-05", "현재, 공정 나-세정-02 의 관계", T_PRC, "나-세정-02", "2026-12-01",
            "옮겨 온 W-1003 의 배치는 시작일이 2026-10-01 이다. 나머지는 처음 자료의 것이다. 배기와 작업허가도 든다.")
y.append("  # ── 변동 ───────────────────────────────────────────────────\n")
q_changes("Q-06", "물질안전자료의 둘째 판에서 나온 변동", STEP_A, "불산 자료와 황산 자료의 행이 바뀌었다. 나머지 열 행은 그대로다. 순서는 항목의 키.")
q_changes("Q-07", "인원의 둘째 판에서 나온 변동 (추가, 변경, 삭제가 모두 있다)", STEP_B, "W-1003 은 배치 공정이 바뀌어 변경, W-1024 와 W-1038 과 W-1039 는 교육 이수일이 바뀌어 변경, W-1052 는 행이 없어져 삭제, W-1061 은 새 행이라 추가.")
q_changes("Q-08", "물질안전자료의 셋째 판에서 나온 변동 (한 번 바뀐 것이 또 바뀐다)", STEP_D, "불산 자료가 8판이 되고, 실란 자료가 처음 바뀐다. 황산 자료는 둘째 판과 같아 변동이 아니다.")
q_changes("Q-23", "물질의 둘째 판에서 나온 변동", STEP_G, "MAT-02 의 이름만 바뀌었다. 나머지 열한 행은 그대로다.")
q_changes("Q-17", "설비의 둘째 판에서 나온 변동", STEP_E, "나-세정-03 의 설비 넷의 상태가 계획에서 운영으로 바뀌었다. 나머지 스물여덟 대는 그대로다.")
y.append("  # ── 영향 범위 ──────────────────────────────────────────────\n")
i9, t9 = q_impact("Q-09", "불산 자료가 7판이 된 것의 영향 범위", STEP_A, "SDS-01",
                  "변동 대상은 물질안전자료 SDS-01 하나다 (이 자료의 행은 물질을 가리키지 않는다). 깊이 1 은 불산, 깊이 2 는 불산을 쓰는 공정 다섯과 보관소 셋과 걸린 요건 일곱, 깊이 3 은 그 공정의 설비와 인원이다. 설비에 걸린 요건(REQ-05)은 이미 깊이 2 에서 찾았으므로 한계 너머에 새 대상이 없다.")
i10, t10 = q_impact("Q-10", "황산 자료의 노출기준이 바뀐 것의 영향 범위", STEP_A, "SDS-04",
                    "황산을 쓰는 공정은 가-세정-03 하나다. 황산은 보관소에 없다. 걸린 요건은 셋이다.")
i11, t11 = q_impact("Q-11", "W-1003 이 옮긴 것의 영향 범위 (참조로만 나온 공정도 변동 대상이다)", STEP_B, "W-1003",
                    "변동 대상은 W-1003 과, 앞 판과 새 판의 행이 가리킨 두 공정(가-세정-01, 나-세정-02)이다. 두 공정의 설비와 인원이 깊이 1 이고, 설비 가-세정-01-E1 에 걸린 요건 REQ-05 가 깊이 2 다. 공정에서 물질 쪽으로는 퍼지지 않는다 (물질사용은 물질에서 공정으로만).")
i16, t16 = q_impact("Q-16", "실란 자료가 바뀐 것의 영향 범위 (한계에서 멈춘다)", STEP_D, "SDS-06",
                    "실란을 쓰는 공정은 가-확산-02 와 나-증착-01 이다. 실란은 보관소에 없고 걸린 요건도 없다. 깊이 3 의 설비 가-확산-02-E1 에 걸린 요건 REQ-04 는 깊이 4 라 들지 않고, 그래서 한계에서 멈췄다는 표시가 켜진다.")
i18, t18 = q_impact("Q-18", "공정 나-세정-03 이 운영을 시작한 것의 영향 범위", STEP_C, "나-세정-03",
                    "변동 대상은 공정 나-세정-03 하나다. 그 공정의 설비 넷이 깊이 1 이다. 배치된 인원은 없다. 공정에서 물질 쪽으로는 퍼지지 않는다.")
i21, t21 = q_impact("Q-21", "불산 자료가 8판이 된 것의 영향 범위 (적용일 전날의 관계로만 닿는 대상이 있다)", STEP_D, "SDS-01",
                    "공정 다-세정-01 이 불산을 쓰는 관계는 같은 날(2026-11-20) 먼저 들어온 판에서 끝났다. 적용일에는 유효하지 않고 전날(2026-11-19)에는 유효하다. 그래서 다-세정-01 과 그 설비 셋, 인원 다섯은 전날의 관계로만 닿고 근거 경로의 날짜가 2026-11-19 다. 나머지는 두 날짜 모두 닿아 적용일의 경로가 남는다. 옮겨 온 W-1003 은 나-세정-02 의, 새로 온 W-1061 은 다-세정-01 의 인원으로 든다.")
y.append("  # ── 조치 ───────────────────────────────────────────────────\n  # 순서는 제품이 내놓는 순서다: 기한이 이른 것부터, 같으면 우선순위, 규칙 번호, 대상 식별자 (D2 AD-243, AD-282).\n  # 근거는 변동이 생긴 행의 주 개체와, 그 변동이 나온 입력 자료의 판이다 (D2 AD-120).\n")
a12 = q_actions("Q-12", "불산 자료가 7판이 되어 생긴 조치", STEP_A, "SDS-01",
                "이 행에서 바뀐 것은 판 번호, 개정일, 유해성 구분, 특별관리다. 규칙 0004 (자료 자신의 게시물 교체, 3일), 0002 (유해성 구분이 바뀌어 운영 중인 설비의 표지, 7일: 계획인 나-세정-03 의 설비 넷은 빠진다), 0003 (보관소 표지, 7일), 0001 (교육 이수일이 자료의 개정일 2026-09-02 보다 앞선 인원의 변경 교육, 14일: 모두 앞선다), 0005 (특별관리가 바뀌었고 그 값이 예라 특수검진 대상 갱신, 30일).")
a13 = q_actions("Q-13", "황산 자료의 노출기준이 바뀌어 생긴 조치", STEP_A, "SDS-04",
                "이 행에서 바뀐 것은 판 번호, 개정일, 노출기준이다. 유해성 구분은 그대로라 표지를 바꾸는 0002 와 0003 은 걸리지 않는다. 노출기준이 바뀌어 0001 (변경 교육)은 걸린다. 특별관리는 바뀌지 않아 0005 도 걸리지 않는다. 0004 (게시물)는 자료의 행이 어떻게 바뀌든 걸린다.")
a14 = q_actions("Q-14", "W-1003 이 옮겨 생긴 조치", STEP_B, "W-1003",
                "규칙 0006 (배치가 바뀐 인원의 배치 전 검진, 10일) 하나다. 인원의 입력 자료에서 나온 변동이고 그 행의 배치(인원배치)가 바뀌었다. 변동 대상인 인원 자신에게 건다. 0001 ~ 0005 는 물질안전자료의 입력 자료에서 나온 변동에만 걸린다.")
a15 = q_actions("Q-15", "불산 자료가 8판이 되어 생긴 조치 (운영이 된 설비와 옮긴 인원이 반영된다)", STEP_D, "SDS-01",
                "이 행에서 바뀐 것은 판 번호, 개정일, 유해성 구분이다. 특별관리는 7판에서 이미 예였고 바뀌지 않아 0005 는 걸리지 않는다 (Q-12 에서는 걸렸다). 나-세정-03 의 설비 넷은 2026-10-15 에 상태가 운영이 되어 이번에는 0002 에 든다 (Q-12 에서는 계획이라 빠졌다). 다-세정-01 은 적용일 전날의 관계로 닿았으므로 그 설비와 인원에게도 조치가 생긴다. W-1052 는 빠져 들지 않는다. 인원의 교육 이수일은 모두 개정일 2026-11-20 보다 앞선다.")
a19 = q_actions("Q-19", "W-1061 이 새로 와서 생긴 조치 (추가)", STEP_B, "W-1061",
                "규칙 0006 은 추가와 변경에 걸린다. 새로 온 인원 자신에게 배치 전 검진 하나가 생긴다.")
a20 = q_actions("Q-20", "W-1052 가 빠져서 생긴 조치 (삭제에는 조치가 없다)", STEP_B, "W-1052",
                "규칙 0006 은 삭제에는 걸리지 않는다. 다른 규칙은 물질안전자료의 입력 자료에서 나온 변동에만 걸린다. 조치가 없다.")
a22 = q_actions("Q-22", "설비 나-세정-03-E1 의 상태가 바뀌어 생긴 조치 (없다)", STEP_E, "나-세정-03-E1",
                "설비의 행이 바뀐 변동에 걸리는 규칙이 없다. 조치가 없다.")
a24 = q_actions("Q-24", "W-1024 의 교육 이수일만 바뀌어 생긴 조치 (없다. 배치가 바뀌지 않았다)", STEP_B, "W-1024",
                "인원의 입력 자료에서 나온 변경이지만 그 행에서 바뀐 것은 교육 이수일뿐이다. 규칙 0006 은 배치(인원배치)가 바뀐 변동에만 걸린다. 조치가 없다.")
a25 = q_actions("Q-25", "물질 MAT-02 의 이름을 고쳐 생긴 조치 (없다. 물질의 입력 자료에서 나온 변동이다)", STEP_G, "MAT-02",
                "물질의 행이 자료를 가리켜 자료 SDS-02 도 변동 대상이고 영향 범위에는 공정, 설비, 인원이 있다. 그러나 규칙 0001 ~ 0005 는 물질안전자료의 입력 자료에서 나온 변동에만 걸린다. 조치가 없다.")
a26 = q_actions("Q-26", "실란 자료의 유해성 구분이 바뀌어 생긴 조치 (교육 이수일이 개정일보다 앞선 인원만 교육한다)", STEP_D, "SDS-06",
                "실란 자료의 개정일은 2026-09-15 다 (판의 적용일 2026-11-20 과 다르다). 규칙 0001 은 교육 이수일이 개정일보다 앞선 인원에게만 건다: 이수일이 2026-09-25 인 W-1024 와 개정일 당일(2026-09-15)인 W-1038 은 빠지고, 전날(2026-09-14)인 W-1039 는 든다. 설비의 표지(0002)와 게시물(0004)은 이수일과 무관하다. 실란은 보관소에 없어 0003 이 없고, 특별관리가 바뀌지 않아 0005 도 없다.")
y.append("  # ── 새 공정을 들인다 (2026-12-10). 여기부터는 초안이다 (D2 AD-400) ──────────────\n  # 규칙 0007 ~ 0017 은 추가에만 걸린다. 그 앞의 판에는 이 규칙이 걸리는 입력 자료의 추가가 없어 Q-01 ~ Q-26 의 정답은 그대로다.\n")
q_changes("Q-27", "물질의 셋째 판에서 나온 변동 (추가 둘)", STEP_H2, "새 물질 MAT-13 과 MAT-14 의 행이 새로 생겼다. 나머지 열두 행은 그대로다.")
q_changes("Q-28", "공정이 쓰는 물질의 셋째 판에서 나온 변동 (추가 셋)", STEP_H7, "새 공정 다-세정-02 가 쓰는 물질 셋의 행이 새로 생겼다. 항목의 키는 공정 번호와 물질 번호다.")
a29 = q_actions("Q-29", "새 물질의 자료 SDS-13 이 추가되어 생긴 조치 (없다)", STEP_H1, "SDS-13",
                "물질안전자료의 입력 자료에 걸리는 규칙 0001 ~ 0005 는 변경에만 걸린다. 추가에는 조치가 없다. 자료를 확보해 등록하라는 조치는 물질이 추가될 때 나온다 (Q-30).")
a30 = q_actions("Q-30", "새 물질 MAT-13 이 추가되어 생긴 조치 (특별관리 물질이 아니다)", STEP_H2, "MAT-13",
                "규칙 0007 (새 물질의 자료를 확보해 등록, 7일) 하나다. 특별관리 물질이 아니라 0012 (측정 계획)는 걸리지 않는다. 물질의 행이 자료 SDS-13 을 가리켜 자료도 변동 대상이지만 두 규칙의 대상은 화학물질이다.")
a31 = q_actions("Q-31", "새 물질 MAT-14 가 추가되어 생긴 조치 (특별관리 물질이다)", STEP_H2, "MAT-14",
                "규칙 0007 (7일)과, 특별관리 물질이라 0012 (측정 계획 등록, 30일)가 걸린다.")
a32 = q_actions("Q-32", "새 공정 다-세정-02 가 추가되어 생긴 조치", STEP_H3, "다-세정-02",
                "규칙 0010 (변경관리 심의와 공정안전자료 갱신, 30일, 우선순위 2)과 0016 (폐액 처리 경로 확인, 30일, 우선순위 3)이다. 기한이 같아 우선순위 순이다.")
a33 = q_actions("Q-33", "새 설비 다-세정-02-E1 이 추가되어 생긴 조치 (습식 세정기다)", STEP_H4, "다-세정-02-E1",
                "규칙 0014 (물질을 다루는 설비의 설치검사: 설비 종류가 습식 세정기일 때)와 0017 (안전검사와 연동 장치 시험)이다. 둘 다 10일, 우선순위 1 이라 규칙 번호 순이다. 설비의 행이 공정을 가리켜 공정도 변동 대상이지만 두 규칙의 대상은 공정 설비다.")
a34 = q_actions("Q-34", "새 설비 다-세정-02-E4 가 추가되어 생긴 조치 (습식 세정기가 아니다)", STEP_H4, "다-세정-02-E4",
                "설비 종류가 약액 공급 장치라 0014 는 걸리지 않고 0017 하나다.")
a35 = q_actions("Q-35", "W-%s 이 새 공정으로 옮겨 생긴 조치" % JOINING[0][2:], STEP_H5, JOINING[0],
                "규칙 0006 (배치가 바뀐 인원의 배치 전 검진, 10일) 하나다. 새 규칙들은 인원의 입력 자료에서 나온 변동에 걸리지 않는다.")
a36 = q_actions("Q-36", "새 공정이 배출구에 이어져 생긴 조치", STEP_H6, "다-세정-02|EMI-다-02",
                "규칙 0015 (배출 시설의 변경 신고, 30일) 하나다. 대상은 배출구다. 이 행은 공정도 가리키지만 규칙의 대상은 대기 배출구다.")
q_relations("Q-41", "새 공정을 들인 날, 공정 다-세정-02 의 관계 (초안)", T_PRC, NEW_PRC[0], DH,
            "모든 관계가 이날 시작해 당일에 든다: 배기 연결 하나, 쓰는 물질 셋, 설비 넷, 옮겨 온 인원 셋. 전날에는 이 공정의 관계가 없다.")
i37, t37 = q_impact("Q-37", "새 공정이 새 물질 MAT-13 을 쓰게 된 것의 영향 범위", STEP_H7, "다-세정-02|MAT-13",
                    "변동 대상은 공정 다-세정-02 와 물질 MAT-13 이다. 공정의 설비 넷과 같은 날 먼저 옮겨 온 인원 셋이 깊이 1 이다. MAT-13 을 쓰는 다른 공정은 없고 보관소에도 없고 걸린 요건도 없다. 배기 연결로는 퍼지지 않는다.")
a38 = q_actions("Q-38", "새 공정이 새 물질 MAT-13 을 쓰게 되어 생긴 조치", STEP_H7, "다-세정-02|MAT-13",
                "공정 자신에게 0008 (취급 장소에 자료 게시, 7일)과 0009 (위험성평가, 14일), 그 공정의 인원 셋에게 0011 (취급 교육, 14일)과 0013 (보호구 지급, 21일)이다. 인원은 같은 날 먼저 들어온 판에서 옮겨 와 있다. 공정이 쓰는 물질마다 변동이 따로라 같은 조치가 물질마다 생긴다 (Q-39 도 같다).")
i39, t39 = q_impact("Q-39", "새 공정이 이미 있던 불산(MAT-01)을 쓰게 된 것의 영향 범위", STEP_H7, "다-세정-02|MAT-01",
                    "변동 대상은 공정 다-세정-02 와 불산이다. 불산에서 불산을 쓰는 다른 공정 넷, 보관소 셋, 걸린 요건 일곱으로 퍼지고 그 공정의 설비와 인원까지 닿는다. 다-세정-01 은 2026-11-20 에 불산을 쓰지 않게 되어 들지 않는다.")
a40 = q_actions("Q-40", "새 공정이 불산을 쓰게 되어 생긴 조치 (다른 공정의 인원에게는 걸리지 않는다)", STEP_H7, "다-세정-02|MAT-01",
                "영향 범위에는 불산을 쓰는 다른 공정의 인원도 있지만, 0011 과 0013 은 근거 경로가 공정에서 시작한 인원에게만 건다 (변동 대상의 유형이 제조 공정일 때). 다른 공정의 인원은 근거 경로가 불산에서 시작해 빠진다. 그래서 Q-38 과 같은 대상에 같은 조치다.")
# ── 손으로 적은 것 ──────────────────────────────────────────────────
# 계산으로 만들지 않고 손으로 적어 대표가 확정한 것을 여기에 둔다. 다시 돌려도 저장소의 파일과 글자까지 같다.
# - 머리의 상태와 골든셋의 대응 (카드 T-08, D2 AD-421), 대응하는 질문의 golden.
# - 속성 값의 시점 조회를 묻는 Q-42, Q-43 (D2 AD-433): 정답을 예시 입력 파일에서 손으로 읽어 적었다.
HEAD_GENERATED = """# 상태: Q-01 ~ Q-26 은 확정 (2026-11-22, D2 AD-315). Q-27 부터는 초안이다 (2026-11-26, D2 AD-400: 새 공정을 들이는 판을 더했다.
# 대표가 확정하기 전이다). 자료나 규칙을 바꿔 정답이 달라지면 다시 확정한다 (D4 4절: 정답은 대표가 정한다)."""
HEAD_CONFIRMED = """# 상태: Q-01 ~ Q-26 은 확정 (2026-11-22, D2 AD-315). Q-42, Q-43 은 확정 (2026-11-28, D2 AD-433: 속성 값의 시점 조회).
# Q-27 ~ Q-41 은 초안이다 (2026-11-26, D2 AD-400: 새 공정을 들이는 판을 더했다. 대표가 확정하기 전이다). 자료나 규칙을 바꿔 정답이 달라지면 다시 확정한다 (D4 4절: 정답은 대표가 정한다)."""
GOLDEN_NOTE = """# 골든셋 (시연의 CQ-01 ~ CQ-10) 과의 대응 (카드 T-08, D2 AD-421). 대응하는 질문에는 golden 으로 번호를 적었다.
#   CQ-01, CQ-02 (어느 날짜에 유효한 문서의 판): Q-42, Q-43 (속성 값의 시점 조회)
#   CQ-03 (한 인원의 두 날짜의 배치): Q-02, Q-03
#   CQ-04 (두 판에서 바뀐 항목): Q-06     CQ-05 (영향 범위의 집계): Q-09     CQ-06 (조치와 근거): Q-12
#   CQ-07 (결함 레코드의 격리와 신뢰도): 질문 없음. 기능 1-4 의 카드(범위 대조 문서의 4-9)에서 생긴다
#   CQ-08 (권한 없는 역할에게 건강 정보를 가린다): 질문 없음. 기능 5-1 의 카드(범위 대조 문서의 3-3)에서 생긴다
#   CQ-09 (읽기만 하는 토큰의 등록은 403): 부분. 서버 시험이 담당자의 Pack 적재가 403 인 것을 본다. 질문은 없다:
#          읽기만 하는 역할과 등록 API 의 카드(범위 대조 문서의 3-1, 4-2)에서 생긴다
#   CQ-10 (서명이 훼손된 피드의 거부): 질문 없음. 기능 3-3 의 카드(범위 대조 문서의 3-7, 4-4)에서 생긴다
#"""
GOLDEN = {"Q-02": "CQ-03", "Q-03": "CQ-03", "Q-06": "CQ-04", "Q-09": "CQ-05", "Q-12": "CQ-06"}
DRAFT_GENERATED = "  # ── 새 공정을 들인다 (2026-12-10). 여기부터는 초안이다 (D2 AD-400) ──────────────"
DRAFT_CONFIRMED = "  # ── 새 공정을 들인다 (2026-12-10). 여기부터 Q-41 까지는 초안이다 (D2 AD-400) ──────────────"
ATTRIBUTE_QUESTIONS = """
  # ── 속성 값의 시점 조회 (확정 2026-11-28, D2 AD-433. 카드 T-08, D2 AD-421) ─────────────
  # 정답을 만든 방법: 물질안전자료의 파일 넷(data/safety-sheet-v1 ~ v4.csv)에서 SDS-01 의 행을 판마다 읽어 손으로 적었다.
  # 판의 적용일은 시나리오의 3, 21, 27, 28단계다 (2026-01-01, 2026-09-02, 2026-11-20, 2026-12-10).
  # 값의 시작일은 그 값이 처음 적힌 판의 적용일이고, 종료일은 다른 값이 적힌 다음 판의 적용일이다 (시작일 포함, 종료일 제외).
  # 값이 그대로면 이어진다 (노출기준값 0.5 는 네 판 모두 같다). 참·거짓은 true, false 로 저장된다 (D6 5절).
  # 순서는 속성의 이름의 글자 코드 순이다 (D7 4절 "속성 값의 시점 조회").

  - id: Q-42
    kind: attribute-values-as-of
    title: 불산 자료 SDS-01 이 7판이 된 날의 속성 값 (새 시작일 당일)
    golden: CQ-01
    asOf: 2026-09-02
    entity: { type: 물질안전자료, key: SDS-01 }
    # 둘째 판(21단계)의 행: 7, 2026-09-02, 급성독성 구분2, 0.5, 예. 셋째 판(2026-11-20)에서 판번호, 개정일, 유해성구분이 다시 바뀐다.
    # 자료특별관리는 셋째, 넷째 판에서도 예라 종료일이 없다.
    expect:
      values:
        - { attribute: 노출기준값, value: "0.5", validFrom: 2026-01-01, validTo: null }
        - { attribute: 유해성구분, value: 급성독성 구분2, validFrom: 2026-09-02, validTo: 2026-11-20 }
        - { attribute: 자료개정일, value: "2026-09-02", validFrom: 2026-09-02, validTo: 2026-11-20 }
        - { attribute: 자료특별관리, value: "true", validFrom: 2026-09-02, validTo: null }
        - { attribute: 자료판번호, value: "7", validFrom: 2026-09-02, validTo: 2026-11-20 }

  - id: Q-43
    kind: attribute-values-as-of
    title: 불산 자료 SDS-01 이 7판이 되기 전날의 속성 값 (종료일 전날)
    golden: CQ-02
    asOf: 2026-09-01
    entity: { type: 물질안전자료, key: SDS-01 }
    # 첫 판(3단계)의 행: 6, 2025-01-15, 급성독성 구분3, 0.5, 아니오. 2026-09-02 에 넷이 바뀌므로 그날이 종료일이다.
    expect:
      values:
        - { attribute: 노출기준값, value: "0.5", validFrom: 2026-01-01, validTo: null }
        - { attribute: 유해성구분, value: 급성독성 구분3, validFrom: 2026-01-01, validTo: 2026-09-02 }
        - { attribute: 자료개정일, value: "2025-01-15", validFrom: 2026-01-01, validTo: 2026-09-02 }
        - { attribute: 자료특별관리, value: "false", validFrom: 2026-01-01, validTo: 2026-09-02 }
        - { attribute: 자료판번호, value: "6", validFrom: 2026-01-01, validTo: 2026-09-02 }
"""

def with_hand_written(text):
    def once(old, new):
        if text.count(old) != 1:
            raise SystemExit("손으로 적은 것을 넣을 자리를 찾지 못했습니다: " + old[:60])
        return text.replace(old, new)
    text = once(HEAD_GENERATED, HEAD_CONFIRMED)
    lines = text.split("\n")
    # 골든셋의 대응은 머리의 열째 줄(빈 주석) 뒤에 둔다.
    if lines[9] != "#":
        raise SystemExit("머리의 모양이 바뀌었습니다. 골든셋의 대응을 넣을 자리를 다시 정하세요.")
    lines[10:10] = GOLDEN_NOTE.split("\n")
    out, pending = [], None
    for line in lines:
        out.append(line)
        if line.startswith("  - id: "):
            pending = GOLDEN.get(line[len("  - id: "):])
        elif pending and line.startswith("    title: "):
            out.append("    golden: " + pending)
            pending = None
    text = "\n".join(out)
    if text.count("    golden: ") != len(GOLDEN):
        raise SystemExit("golden 을 적을 질문을 찾지 못했습니다.")
    text = text.replace(DRAFT_GENERATED, DRAFT_CONFIRMED) if text.count(DRAFT_GENERATED) == 1 else once(DRAFT_GENERATED, DRAFT_CONFIRMED)
    return text + ATTRIBUTE_QUESTIONS

open(os.path.join(OUT, "questions", "S-01.yaml"), "w", encoding="utf-8").write(with_hand_written("\n".join(y)))
print("Q-29", len(a29), "| Q-30", len(a30), "| Q-31", len(a31), "| Q-32", len(a32), "| Q-33", len(a33), "| Q-34", len(a34), "| Q-35", len(a35), "| Q-36", len(a36), "| Q-37", len(i37), t37, "| Q-38", len(a38), "| Q-39", len(i39), t39, "| Q-40", len(a40))
for s in (STEP_H1, STEP_H2, STEP_H3, STEP_H4, STEP_H5, STEP_H6, STEP_H7): print(s, [(e[0], e[1]) for e in EVENTS[s]])

n_entities = len({e for f in PREV.values() for x in f.values() for e in x[1]})
print("개체", n_entities, "관계", len(REL), "단계", len(STEPS))
print("Q-09", len(i9), t9, "| Q-10", len(i10), t10, "| Q-11", len(i11), t11, "| Q-16", len(i16), t16)
print("Q-12", len(a12), "| Q-13", len(a13), "| Q-14", len(a14), "| Q-15", len(a15), "| Q-19", len(a19), "| Q-20", len(a20), "| Q-22", len(a22), "| Q-18", len(i18), t18, "| Q-21", len(i21), t21)
print("Q-24", len(a24), "| Q-25", len(a25), "| Q-26", len(a26), [(a[2], a[3].split("|")[2]) for a in a26 if a[2] == "0001"])
for s in (STEP_A, STEP_B, STEP_C, STEP_E, STEP_G, STEP_F, STEP_D): print(s, [(e[0], e[1], sorted(e[7])) for e in EVENTS[s]])

# ── 전수 대조 (A-09, D2 AD-369) ─────────────────────────────────────
# 질문이 묻지 않은 변동과 개체까지 모두, 같은 계산으로 만든 값을 적는다. 검증 질문을 돌릴 때 엔진의 답과 견준다 (D4 3절).
# 길이가 같은 근거 경로가 둘인 변동은 이 자료에 없다 (있었다면 위의 bfs 가 멈췄다). 자료를 바꿔 그런 변동이 생기면
# 퇴직연금 Pack 의 스크립트처럼 관계 식별자로 가리는 계산을 옮겨 와야 한다. 관계 유형과 상대가 같은 관계가
# 둘일 때와 관계 지도의 간선은 관계 식별자로 차례를 정한다.
def rel_id(r):
    """관계의 식별자: 출발, 도착, 유형, 출처(입력 자료와 판 번호), 시작일을 이은 글자 (D5 1절)."""
    return "|".join([r[1], r[2].split("|", 1)[1], r[0], r[5], str(r[6]), r[3]])

def relations_as_of_all(entity, day):
    rows = []
    for r in REL:
        if valid(r[3], r[4], day) and entity in (r[1], r[2]):
            other = r[2] if r[1] == entity else r[1]
            rows.append((r[0], other, rel_id(r), r[1], r[2], r[3], r[4]))
    return [(rt, other, s_, t_, f, to) for rt, other, _, s_, t_, f, to in sorted(rows)]

MAX_NODES = 200

def relation_map(center, day, depth):
    """관계 지도 (D7 4절 "관계 지도", D2 AD-352, AD-357). 그 날짜에 유효한 관계를 방향과 무관하게 따라간다.
    가까운 단계부터 따라가다가 찾은 노드가 한도를 넘으면 그 단계에서 멈춘다. 노드는 깊이, 유형, 식별자 순으로 한도까지,
    간선은 두 끝이 모두 담긴 노드인 관계를 유형, 출발, 도착, 관계 식별자 순으로 담는다."""
    near = {}
    live = [r for r in REL if valid(r[3], r[4], day)]
    for r in live:
        near.setdefault(r[1], set()).add(r[2])
        near.setdefault(r[2], set()).add(r[1])
    found, frontier, reached = {center: 0}, [center], depth
    for d in range(1, depth + 1):
        nxt = sorted({o for n in frontier for o in near.get(n, ()) if o not in found})
        for o in nxt: found[o] = d
        frontier = nxt
        if len(found) > MAX_NODES:
            reached = d
            break
    ordered = sorted(found.items(), key=lambda kv: (kv[1], type_of(kv[0]), kv[0]))
    nodes = ordered[:MAX_NODES]
    kept = {o for o, _ in nodes}
    edges = sorted((r for r in live if r[1] in kept and r[2] in kept), key=lambda r: (r[0], r[1], r[2], rel_id(r)))
    return nodes, edges, len(found), len(found) > MAX_NODES, reached

x = ["""# 제조 안전 Pack 의 전수 대조. 형식은 D4 3절 "전수 대조"다.
#
# 손으로 고치지 않는다: tools/packs/manufacturing-safety-build.py 가 만든다.
# 질문이 아니다. 대표가 확정한 정답이 아니라, 예시 입력 파일에서 문서의 규칙을 엔진과 따로 구현한 계산으로 만든 값이다.
# 엔진의 답과 다르면 엔진의 결함이거나 이 계산의 잘못이다: 어느 쪽인지 가려서 고친다.
#
# 담은 것: 시나리오의 모든 변동의 영향 범위 (X-I), 모든 개체의 경계 날짜의 관계 (X-R: 그 개체의 관계가 시작하거나 끝나는
# 날과 그 전날, 그리고 현재), 모든 개체의 현재의 관계 지도 깊이 1 과 유형마다 한 개체의 깊이 2, 3 (X-M).
# 모든 변동의 조치 (X-A: 근거 규칙, 우선순위, 대상, 기한, 근거 조항과 그 판).
# 모든 단계의 바뀐 항목과 바뀐 값 (X-C: 항목의 키, 추가·변경·삭제, 속성마다 이전 값과 새 값).

scenario: S-01
checks:
"""]
# 마지막 판(2026-12-10) 뒤의 날이다. 질문의 "현재"(2026-12-01)와 다르다: 새 공정까지 든 자료의 관계 지도를 본다.
CURRENT = "2026-12-31"
ALL_ENTITIES = sorted({e for f in PREV.values() for v in f.values() for e in v[1]} | {r[1] for r in REL} | {r[2] for r in REL})
def day_before(day): return (D(day) - datetime.timedelta(days=1)).isoformat()
n_i = 0
for step in sorted(EVENTS):
    for e in EVENTS[step]:
        n_i += 1
        ordered, truncated, day, prev = IMPACTS[(step, e[0])]
        x.append("  - id: X-I-%04d\n    kind: impact\n    change: { step: %d, itemKey: [%s] }\n    expect:\n      targets:%s" % (n_i, step, ", ".join(e[0].split("|")), "" if ordered else " []"))
        by_type, by_depth = {}, {}
        for o, (depth, path, start, used) in ordered:
            rels = ", ".join("{ type: %s, source: %s, target: %s }" % (p[0], ref(p[1]), ref(p[2])) for p in path)
            x.append("        - { entity: %s, depth: %d, path: { from: %s, asOf: %s, relations: [ %s ] } }" % (ref(o), depth, ref(start), used, rels))
            by_type[type_of(o)] = by_type.get(type_of(o), 0) + 1
            by_depth[depth] = by_depth.get(depth, 0) + 1
        x.append("      countsByType: { %s }" % ", ".join("%s: %d" % kv for kv in sorted(by_type.items())))
        x.append("      countsByDepth: { %s }" % ", ".join("%d: %d" % kv for kv in sorted(by_depth.items())))
        x.append("      truncated: %s" % ("true" if truncated else "false"))
# 변동 (C-10, D2 AD-372): 모든 단계의 바뀐 항목과 바뀐 값. 첫 판의 단계는 변동이 없다. 항목의 키 순이다.
# 바뀐 값은 저장한 글자로 견준다 (D5 5절). 참·거짓 속성은 매핑이 적은 글자("예", "아니오")가 아니라 true, false 로
# 저장된다 (D6 5절의 값의 형식, 7절의 trueValue 와 falseValue). 이 자료의 참·거짓 속성은 아래 둘이다 (온톨로지와 같아야 한다).
# 이 Pack 의 다른 형식(글자, 수, 날짜)의 값은 파일에 적힌 글자가 저장되는 글자와 같다.
BOOLEAN_ATTRIBUTES = {"자료특별관리", "특별관리여부"}
def stored(prop, v):
    if v is None or prop not in BOOLEAN_ATTRIBUTES: return v
    return {"예": "true", "아니오": "false"}[v]
def yaml_text(v): return "null" if v is None else '"%s"' % v.replace("\\", "\\\\").replace('"', '\\"')
n_c = 0
for step in sorted(EVENTS):
    n_c += 1
    x.append("  - id: X-C-%04d\n    kind: changes\n    step: %d\n    expect:\n      changes:%s" % (n_c, step, "" if EVENTS[step] else " []"))
    for e in EVENTS[step]:
        vals = CHANGED_VALUES[(step, e[0])]
        x.append("        - itemKey: [%s]\n          kind: %s\n          changedValues:%s" % (", ".join(e[0].split("|")), e[1].lower(), "" if vals else " []"))
        for entity, prop, before, after in vals:
            x.append("            - { entity: %s, attribute: %s, before: %s, after: %s }" % (ref(entity), prop, yaml_text(stored(prop, before)), yaml_text(stored(prop, after))))
# 조치 (B-10, D2 AD-371): 모든 변동의 조치. 제품이 내놓는 순서다 (기한, 우선순위, 규칙 번호, 대상의 식별자).
n_a = 0
for step in sorted(EVENTS):
    for e in EVENTS[step]:
        n_a += 1
        acts = ACTIONS[(step, e[0])]
        x.append("  - id: X-A-%04d\n    kind: actions\n    change: { step: %d, itemKey: [%s] }\n    expect:\n      actions:%s" % (n_a, step, ", ".join(e[0].split("|")), "" if acts else " []"))
        for due, priority, no, target, prim, source, edition_no, who in acts:
            x.append('        - { rule: "%s", priority: %d, target: %s, dueDate: %s, assignee: %s, basis: { entity: %s, inputSource: %s, edition: %d } }'
                     % (no, priority, ref(target), due, who or "null", ref(prim), source, edition_no))
n_r = 0
for entity in ALL_ENTITIES:
    days = {CURRENT}
    for r in REL:
        if entity in (r[1], r[2]):
            for edge in (r[3], r[4]):
                if edge is not None: days |= {edge, day_before(edge)}
    for day in sorted(days):
        n_r += 1
        rows = relations_as_of_all(entity, day)
        x.append("  - id: X-R-%05d\n    kind: relations-as-of\n    asOf: %s\n    entity: %s\n    expect:\n      relations:%s" % (n_r, day, ref(entity), "" if rows else " []"))
        for rt, other, s_, t_, f, to in rows:
            x.append("        - { type: %s, source: %s, target: %s, validFrom: %s, validTo: %s }" % (rt, ref(s_), ref(t_), f, to or "null"))
n_m = 0
deep, seen_types = [], set()
for entity in ALL_ENTITIES:
    if type_of(entity) not in seen_types:
        seen_types.add(type_of(entity))
        deep.append(entity)
cut_short = 0
for entity, depth in [(e, 1) for e in ALL_ENTITIES] + [(e, d) for e in deep for d in (2, 3)]:
    n_m += 1
    nodes, edges, total, truncated, reached = relation_map(entity, CURRENT, depth)
    cut_short += 1 if reached < depth else 0
    x.append("  - id: X-M-%04d\n    kind: relation-map\n    asOf: %s\n    entity: %s\n    depth: %d\n    expect:\n      nodes:" % (n_m, CURRENT, ref(entity), depth))
    for o, d in nodes: x.append("        - { entity: %s, depth: %d }" % (ref(o), d))
    x.append("      edges:" + ("" if edges else " []"))
    for r in edges:
        x.append("        - { type: %s, source: %s, target: %s, validFrom: %s, validTo: %s }" % (r[0], ref(r[1]), ref(r[2]), r[3], r[4] or "null"))
    x.append("      totalNodes: %d\n      truncated: %s\n      reachedDepth: %d" % (total, "true" if truncated else "false", reached))
os.makedirs(os.path.join(OUT, "questions", "crosscheck"), exist_ok=True)
open(os.path.join(OUT, "questions", "crosscheck", "S-01.yaml"), "w", encoding="utf-8").write("\n".join(x) + "\n")
print("전수 대조: 변동", n_c, "단계", sum(len(v) for v in CHANGED_VALUES.values()), "값 | 영향 범위", n_i, "조치", n_a, sum(len(v) for v in ACTIONS.values()), "건", "시점 조회", n_r, "관계 지도", n_m, "| 얕은 데서 멈춘 지도", cut_short)


# ── 합격 기준의 정답 (카드 T-11, D2 AD-461, D4 3절 "합격 기준의 정답") ─────────────────
# 기능마다 파일 하나를 questions/acceptance/ 에 쓴다. 정답은 위의 계산 (엔진과 따로 구현한 것)에서 나오고, 확인마다
# 어느 입력 파일의 어느 행에서 어떻게 나왔는지 (sources)를 적는다. 손으로 고치지 않는다.
# 기준의 글은 GS 사전상담 자료 11쪽의 합격 기준(안)을 docs/scope-crosscheck.md 1절에 옮겨 적은 것이다.
import json, hashlib, shutil

ACC = os.path.join(OUT, "questions", "acceptance")
shutil.rmtree(ACC, ignore_errors=True)
os.makedirs(os.path.join(ACC, "data"))

def file_of(source, edition_no): return "data/" + SOURCES[source][edition_no - 1][0]
def row_of(source, edition_no, pred):
    """그 판의 파일에서 pred 가 참인 첫 행의 번호 (머리 줄이 1행이다)."""
    _, _, cols, rows = SOURCES[source][edition_no - 1]
    for i, r in enumerate(rows):
        if pred(r, cols): return i + 2
    raise SystemExit("출처의 행을 찾지 못했다: %s %d판" % (source, edition_no))
def rel_src(r):
    """관계 하나가 나온 곳: 그 관계가 시작한 판의 파일과 행."""
    n = row_of(r[5], r[6], lambda row, cols: (r[0], r[1], r[2]) in row_facts(r[5], row, cols)[3])
    return "%s %d행" % (file_of(r[5], r[6]), n)
def rel_text(r):
    k = lambda e: e.split("|", 2)[2]
    return "%s: %s --%s--> %s (%s 부터%s)" % (rel_src(r), k(r[1]), r[0], k(r[2]), r[3], (" " + r[4] + " 전까지") if r[4] else "")
def event_src(step, key):
    """변동이 나온 행. 삭제된 항목은 그 판에 행이 없다: 앞 판의 행을 적는다."""
    source, idx = STEPS[step - 1]
    here = lambda row, cols: key_of(source, row, cols) == key
    if any(here(row, SOURCES[source][idx][2]) for row in SOURCES[source][idx][3]):
        return "%s %d행 (항목 %s)" % (file_of(source, idx + 1), row_of(source, idx + 1, here), key)
    return "%s 에는 없고 앞 판 %s %d행에 있던 항목 %s" % (file_of(source, idx + 1), file_of(source, idx), row_of(source, idx, here), key)
def live_rel(rt, s, t, day):
    for r in REL:
        if (r[0], r[1], r[2]) == (rt, s, t) and valid(r[3], r[4], day): return r
    raise SystemExit("그 날짜에 유효한 관계가 없다: %s %s %s %s" % (rt, s, t, day))
def kref(entity):
    _, t, k = entity.split("|")
    return {"type": t, "key": k}

# 전수 대조의 번호: 위에서 번호를 붙인 차례와 같다.
XI, XA, XC, XM = {}, {}, {}, {}
_n = 0
for _step in sorted(EVENTS):
    XC[_step] = "X-C-%04d" % (sorted(EVENTS).index(_step) + 1)
    for _e in EVENTS[_step]:
        _n += 1
        XI[(_step, _e[0])] = "X-I-%04d" % _n
        XA[(_step, _e[0])] = "X-A-%04d" % _n
for _i, (_entity, _depth) in enumerate([(e, 1) for e in ALL_ENTITIES] + [(e, d) for e in deep for d in (2, 3)], start=1):
    XM[(_entity, _depth)] = "X-M-%04d" % _i

# 대표가 확정한 정답 (D4 4절: 정답은 대표가 정한다). 확인의 번호 → (확정한 날, 그때의 입력과 정답의 지문).
# 지문은 확인의 종류, 입력, 정답 (제목과 출처는 뺀다)의 SHA-256 앞 열여섯 글자다. **입력이나 정답이 달라지면 이 도구가 멈춘다**:
# 달라진 정답을 확정된 것으로 내지 않는다. 대표가 다시 확정한 뒤에 날짜와 지문을 고친다. 임의로 고치지 않는다.
CONFIRMED = {
    # 묶음 ① (2026-11-29, D2 AD-462)
    "1-1-a": ("2026-11-29", "bd1cf8fb7b6eef87"), "1-2-a": ("2026-11-29", "ef8c81fd47000a88"), "1-3-a": ("2026-11-29", "4a7308c5a69c425d"),
    "1-5-a": ("2026-11-29", "2a07af4d876809a6"), "1-7-a": ("2026-11-29", "9f51dc6eff3ceff1"),
    # 묶음 ② (2026-11-29, D2 AD-463)
    "2-2-a": ("2026-11-29", "675b66d4e822d3cd"), "2-3-a": ("2026-11-29", "4d014b8e5a317d46"), "2-4-a": ("2026-11-29", "8718e01ddc5c12a1"), "2-4-b": ("2026-11-29", "6deb2c8d333bf12a"),
    # 묶음 ④ (2026-11-29, D2 AD-464)
    "4-2-a": ("2026-11-29", "ce1fbf08542b7071"), "4-3-a": ("2026-11-29", "167d1f728baa2ed6"), "4-5-a": ("2026-11-29", "f3719800ced06243"), "4-6-a": ("2026-11-29", "2bf9247c76c355dd"),
    # 묶음 ⑤ (2026-11-29, D2 AD-465)
    "5-1-a": ("2026-11-29", "24fcbb1eeb316b8b"), "5-2-a": ("2026-11-29", "12da3d261c878a38"), "5-4-a": ("2026-11-29", "692a85220b602315"), "5-4-b": ("2026-11-29", "3cc444b3613a9b31"),
    # 펼쳐서 다시 보인 것 (2026-11-29, D2 AD-466)
    "2-6-a": ("2026-11-29", "bdc406e12757ac9d"), "2-6-b": ("2026-11-29", "b20851f44daae7cd"), "3-4-a": ("2026-11-29", "42f46115135de5c1"), "3-5-a": ("2026-11-29", "3bbed1f61e2ab6c3"),
    "3-6-a": ("2026-11-29", "5aaa79e67cf38e0d"), "4-4-a": ("2026-11-29", "71009bf78dcad91f"),
    # JSON 입력의 정답 (2026-11-29, 카드 C-18, D2 AD-483)
    "1-1-e": ("2026-11-29", "5f63f452027e12ef"), "3-2-a": ("2026-11-29", "262801374d4e7842"), "3-4-b": ("2026-11-29", "3612727f93a69f16"),
    # 질문의 답으로 쓸 수 있게 된 정답 (2026-11-29, D2 AD-484). 5-4-c 는 카드 B-32 로 통과한다. 나머지 셋은 아직 통과하지 않는 확인이다.
    "1-5-b": ("2026-11-29", "9d7c1f8fd576bc48"), "3-3-a": ("2026-11-29", "9218d897edf677ec"), "3-3-b": ("2026-11-29", "76f11c661069d410"), "5-4-c": ("2026-11-29", "ed6ad0aa67566e4b"),
    # 네 역할의 허용 표 (2026-11-30, 카드 E-29, D2 AD-487)
    "5-1-c": ("2026-11-30", "adc40359637b19c6"),
    # 원본의 해시 (2026-12-04, 카드 C-30, D2 AD-511)
    "1-1-b": ("2026-12-04", "04745cc53bfbb535"), "1-1-f": ("2026-12-04", "162db0380cd86699"), "1-1-g": ("2026-12-04", "35b62e6fe126b890"),
    # 가장 짧은 경로의 수 (2026-12-04, 카드 A-22, D2 AD-513)
    "2-3-b": ("2026-12-04", "74192d1c3dc9acda"),
    "2-2-b": ("2026-12-04", "81815579b04e5055"),
    "4-4-b": ("2026-12-04", "6506d6c9512edc42"),
    "5-1-b": ("2026-12-04", "bcf833d1af0cf358"),
    "5-3-a": ("2026-12-04", "c652fb64f975c1bc"),
    "2-5-a": ("2026-12-04", "1abc4868c73a542e"),
    "2-1-a": ("2026-12-04", "7971a51965fca527"),
    "1-1-d": ("2026-12-04", "8815dc36fac2a17c"),
    "1-1-c": ("2026-12-04", "82459c826d0382a3"),
    # 품질 게이트의 정답 (2026-12-03, 카드 C-22, D2 AD-500)
    "1-4-a": ("2026-12-03", "406b2a924978ea45"),
    # 남긴 판정의 정답 (2026-12-04, 카드 C-29, D2 AD-532)
    "1-4-b": ("2026-12-04", "9bc7fb18be2b48e6"),
    # 데이터 계약의 호환 판정과 영향 목록 (2026-12-07, 카드 I-12, D2 AD-581)
    "1-6-a": ("2026-12-07", "93c860b80db340a8"), "1-6-b": ("2026-12-07", "20bc8714c33ec055"), "1-6-c": ("2026-12-07", "6898bda0f853418c"),
    # 가린 필드의 미노출 (2026-12-07, 카드 I-12 와 함께, D2 AD-580)
    "5-1-d": ("2026-12-07", "c802718b98e1edbf"),
    # 초안으로 남아 있던 다섯 (2026-12-07, 카드 T-12, D2 AD-579): 대표가 확인마다의 입력과 정답을 보고 확정했다
    "3-1-a": ("2026-12-07", "77808ec26c7648cb"), "4-1-a": ("2026-12-07", "c45809fce2e0f887"), "4-1-b": ("2026-12-07", "e1cde7227e19a96e"), "4-7-a": ("2026-12-07", "b36a642188cf3c52"), "4-7-b": ("2026-12-07", "bdcbb76ed227255b"),
}
def answer_print(c):
    kept = {k: v for k, v in c.items() if k not in ("title", "sources", "confirmed", "status", "reason")}
    return hashlib.sha256(json.dumps(kept, ensure_ascii=False, sort_keys=True).encode("utf-8")).hexdigest()[:16]

ACC_FILES = []
def feature(no, title, criterion, checks=(), unwritten=(), users=(), note=None):
    ACC_FILES.append((no, title, criterion, list(checks), list(unwritten), list(users), note))
def check(cid, title, kind, sources, status="pass", reason=None, **body):
    c = {"id": cid, "title": title, "kind": kind, "status": status}
    if reason: c["reason"] = reason
    c.update(body)
    if cid in CONFIRMED:
        day, printed = CONFIRMED[cid]
        if printed != answer_print(c):
            raise SystemExit("확정한 정답 %s 의 입력이나 정답이 달라졌다 (확정할 때의 지문 %s, 지금 %s). 대표가 다시 확정해야 한다." % (cid, printed, answer_print(c)))
        c["confirmed"] = day
    c["sources"] = list(sources)
    return c
def unwritten(part, reason, questions=()): return {"part": part, "reason": reason, "questions": list(questions)}

SDS_KEY = "SDS-01"                       # 불산 자료: 7단계 뒤의 판에서 유해성 구분과 특별관리가 바뀐다
EV = find(STEP_A, SDS_KEY)
EV_TARGETS, _, EV_DAY, EV_PREV = IMPACTS[(STEP_A, SDS_KEY)]
EV_ACTIONS = ACTIONS[(STEP_A, SDS_KEY)]
MOVED = eid(T_WRK, "W-1003")             # 2026-10-01 에 다른 공정으로 옮기는 인원
OFFICER, AUDITEE, ADMIN = "acceptance-officer", "acceptance-auditee", "acceptance-admin"
# 역할을 권한의 묶음으로 바꾸기 전의 담당자가 하던 일 (보기, 판 올리기, 조치 결정)을 하는 역할들 (D2 AD-486).
# 실행기가 만드는 관리자 (acceptance-admin)는 네 역할을 모두 갖는다.
FORMER_OFFICER = ["DATA_MANAGER", "FIELD_OFFICER"]
# 역할 하나만 가진 사용자 넷 (5-1-c 의 허용 표가 쓴다. D2 AD-486).
ROLE_USERS = {"DATA_MANAGER": "acceptance-data-manager", "RULE_MANAGER": "acceptance-rule-manager",
              "FIELD_OFFICER": "acceptance-field-officer", "SYSTEM_OPERATOR": "acceptance-system-operator"}


def role_row(method, path, only):
    """허용 표의 한 줄. only 가 없으면 네 역할 모두 허용이고, 있으면 그 역할만 허용이다."""
    row = {"method": method, "path": path}
    if method == "POST":
        row["body"] = "{}"
    for key in ("data", "rule", "field", "operator"):
        row[key] = "allowed" if only in (None, key) else "forbidden"
    return row

# 표 모양의 JSON 으로 옮긴 물질안전자료 (카드 C-18, D2 AD-482). 판마다 같은 내용의 JSON 파일을 questions/acceptance/data/ 에
# 쓴다. 수는 수로, 참·거짓은 true 와 false 로 적는다 (CSV 의 "예", "아니오"): 형식을 아는 칸으로 읽히는 것까지 본다.
# 이 파일들은 매핑을 JSON 으로 고친 사본의 실행 (variant)에서 CSV 대신 올린다. Pack 의 정의와 시나리오는 그대로다.
JSON_STEPS = [n for n, (source, idx) in enumerate(STEPS, start=1) if source == "safety-sheet"]
JSON_FILES = {}
for n in JSON_STEPS:
    name, _, cols, rows = SOURCES["safety-sheet"][STEPS[n - 1][1]]
    def as_json(col, v):
        if col in ("자료판번호", "노출기준값"): return v
        if col == "자료특별관리": return {"예": "true", "아니오": "false"}[v]
        return json.dumps(v, ensure_ascii=False)
    body = ",\n".join("  { " + ", ".join("%s: %s" % (json.dumps(c, ensure_ascii=False), as_json(c, v)) for c, v in zip(cols, r)) + " }" for r in rows)
    out_name = name.replace(".csv", ".json")
    open(os.path.join(ACC, "data", out_name), "w", encoding="utf-8").write("[\n" + body + "\n]\n")
    JSON_FILES[str(n)] = "questions/acceptance/data/" + out_name
sheet_mapping = open(os.path.join(OUT, "mappings", "safety-sheet.ttl"), encoding="utf-8").read()
csv_format = "tabnit:fileFormat tabnit:Csv ;"
assert sheet_mapping.count(csv_format) == 1, "물질안전자료의 매핑에 파일의 종류를 적은 줄이 하나여야 한다"
JSON_VARIANT = {"edits": [{"file": "mappings/safety-sheet.ttl", "find": csv_format, "replace": "tabnit:fileFormat tabnit:Json ;"}],
                "stepFiles": JSON_FILES}
JSON_SOURCES = ["mappings/safety-sheet.ttl 의 파일의 종류를 JSON 으로 고친 사본으로 시나리오를 처음부터 넣는다. 물질안전자료의 단계 (%s)에는 CSV 대신 같은 내용의 JSON 을 올린다"
                % ", ".join(map(str, JSON_STEPS)),
                "JSON 파일은 이 도구가 CSV 와 같은 행에서 만든다: %s" % ", ".join("%s ← %s" % (JSON_FILES[str(n)], file_of("safety-sheet", STEPS[n - 1][1] + 1)) for n in JSON_STEPS),
                "행마다 객체 하나다. 판번호와 노출기준값은 수로, 특별관리는 true 와 false 로 적었다 (CSV 의 예, 아니오)",
                "정답: 받아들이고, 입력 자료의 첫 판과 둘째 판이므로 판의 번호가 1 과 2 다"]

# 1-1
first_steps = list(range(1, len(ORDER) + 1))
sub_file = SOURCES["substance"][0][0]
sub_order = open(os.path.join(OUT, "data", sub_file), encoding="utf-8").readline().strip().split(",")[0]
sub_hash = hashlib.sha256(open(os.path.join(OUT, "data", sub_file), "rb").read()).hexdigest()
# 소스에서 읽은 판의 원본 (AD-504)을 이 도구가 따로 적어 해시를 낸다.
def _sub_rows():
    import csv
    with open(os.path.join(OUT, "data", sub_file), encoding="utf-8", newline="") as f:
        return [row for row in csv.reader(f) if any(cell.strip() for cell in row)]
_rows = _sub_rows()
_quoted = lambda cells: ",".join('"' + cell.replace('"', '""') + '"' for cell in cells) + "\n"
_ordered = sorted(_rows[1:], key=lambda row: row[_rows[0].index(sub_order)])
sub_db_hash = hashlib.sha256((_quoted(_rows[0]) + "".join(_quoted(row) for row in _ordered)).encode("utf-8")).hexdigest()
_objects = ["\n  {" + ", ".join(json.dumps(name, ensure_ascii=False) + ": " + json.dumps(value, ensure_ascii=False)
                              for name, value in zip(_rows[0], row)) + "}" for row in _rows[1:]]
sub_rest_hash = hashlib.sha256(("[" + ",".join(_objects) + "\n]\n").encode("utf-8")).hexdigest()
feature("1-1", "소스 연결 (DB·파일·API)", "모의 DB, CSV·JSON 파일, 모의 REST API 의 3종 모두 등록 성공, 원본 해시 일치", [
    check("1-1-a", "CSV 파일의 첫 판 스무 개를 올리면 모두 받아들인다", "edition-accepted",
          ["시나리오 1 ~ %d단계의 파일 (data/ 의 첫 판 스무 개): 파일이 있고 형식이 매핑과 맞으므로 받아들여야 한다" % len(ORDER)], steps=first_steps),
    check("1-1-b", "올린 원본의 해시가 파일의 해시와 같다", "seam", ["data/%s 의 바이트 전체의 SHA-256 (이 도구가 계산했다)" % sub_file],
          seam="original-hash", input={"step": ORDER.index("substance") + 1, "file": "data/" + sub_file}, expect={"sha256": sub_hash}),
    check("1-1-c", "데이터베이스의 표를 소스로 등록한다", "seam",
          ["data/%s 의 행을 표로 옮긴 모의 데이터베이스: 등록이 되어야 한다" % sub_file,
           "등록은 그 표가 들어갈 입력 자료 (substance)와, 행의 차례를 정하는 열 (그 파일의 첫 열 %s: 행마다 값이 다르다)을 함께 적는다 (D7 \"소스\", 카드 C-23, C-24)" % sub_order,
           "등록되고 제품이 그 데이터베이스에 붙어 표를 읽을 수 있어야 등록된 것으로 친다 (연결 테스트)"],
          seam="register-source", input={"kind": "database", "rowsFrom": "data/" + sub_file, "inputSource": "substance", "orderColumns": [sub_order]},
          expect={"registered": True}),
    check("1-1-d", "REST API 를 소스로 등록한다", "seam",
          ["data/%s 의 행을 답하는 모의 REST API (행마다 객체 하나인 표 모양의 JSON): 등록이 되어야 한다" % sub_file,
           "등록은 그 답이 들어갈 입력 자료 (substance)를 함께 적는다 (D7 \"소스\", 카드 C-23, C-25)",
           "등록되고 제품이 그 주소를 불러 답을 받아야 등록된 것으로 친다 (연결 테스트)"],
          seam="register-source", input={"kind": "rest-api", "rowsFrom": "data/" + sub_file, "inputSource": "substance"},
          expect={"registered": True}),
    check("1-1-e", "JSON 파일의 첫 판을 올리면 받아들인다", "editions-registered", JSON_SOURCES[:3],
          variant=JSON_VARIANT, steps=JSON_STEPS[:1], expect={"editionNos": [1]}),
    check("1-1-f", "데이터베이스의 소스에서 읽은 판의 원본의 해시가 읽어 온 표를 적은 CSV 의 해시와 같다", "seam",
          ["원본이 무엇인지: D2 AD-504 (대표가 정했다, 2026-12-03). 데이터베이스의 소스에서 읽은 판의 원본은 읽어 온 표를 적은 CSV 다",
           "CSV 를 적는 법: D7 \"소스에서 읽어 오기\". UTF-8, 맨 앞의 표시 (BOM) 없음, 첫 줄은 열의 이름, 칸마다 큰따옴표로 감싸고 값 안의 큰따옴표는 둘로, 줄의 끝은 \\n",
           "행의 차례: 차례를 정하는 열 (%s)의 값의 글자 코드 순" % sub_order,
           "data/%s 의 행을 그 법으로 적은 글의 SHA-256 (이 도구가 계산했다. 제품의 답을 옮겨 적지 않았다)" % sub_file,
           "이 실행의 Pack 의 판을 바꾸지 않도록 Pack 의 사본에 읽어 넣는다"],
          seam="source-original-hash", input={"kind": "database", "rowsFrom": "data/" + sub_file, "inputSource": "substance", "orderColumns": [sub_order]},
          expect={"sha256": sub_db_hash}),
    check("1-1-g", "REST API 의 소스에서 읽은 판의 원본의 해시가 주소가 답한 바이트의 해시와 같다", "seam",
          ["원본이 무엇인지: D2 AD-504. REST API 의 소스에서 읽은 판의 원본은 주소가 답한 바이트 그대로다",
           "모의 REST API 가 답하는 것: data/%s 의 행을 행마다 객체 하나로 적은 JSON. 꼴은 '[' 뒤에 행마다 줄을 바꿔 두 칸 들여 '{\"열\": \"값\", …}' 를 쉼표로 잇고, 끝은 줄을 바꿔 ']' 와 줄바꿈이다" % sub_file,
           "그 글의 UTF-8 바이트의 SHA-256 (이 도구가 계산했다)",
           "사본에서 그 입력 자료의 매핑의 형식을 JSON 으로 바꿔 읽어 넣는다 (REST API 의 소스는 JSON 을 받는 매핑이어야 한다)"],
          seam="source-original-hash", input={"kind": "rest-api", "rowsFrom": "data/" + sub_file, "inputSource": "substance"},
          expect={"sha256": sub_rest_hash}),
])

# 1-2
wrk_events = EVENTS[STEP_B]
feature("1-2", "수집 스케줄·증분", "원천을 고친 뒤 예약 실행: 증분 건수 = 변경 건수", [
    check("1-2-a", "인원 목록의 첫 판과 둘째 판 사이의 증분 건수가 바뀐 행의 수와 같다", "seam",
          ["%s 와 %s 를 항목의 키 (사번)로 견줘 추가, 변경, 삭제된 행을 셌다: %d건" % (file_of("worker", 1), file_of("worker", 2), len(wrk_events))]
          + ["%s: %s" % (event_src(STEP_B, e[0]), {"ADDED": "추가", "CHANGED": "변경", "REMOVED": "삭제"}[e[1]]) for e in wrk_events],
          seam="incremental-ingest", input={"inputSource": "worker", "before": file_of("worker", 1), "after": file_of("worker", 2)},
          expect={"incrementCount": len(wrk_events)}),
])

# 1-3: 결함을 심은 인원 목록. 마지막 판의 행에서 하나를 빼고, 하나를 고치고, 새 행 하나와 틀린 행 넷을 더한다.
w_name, w_date, w_cols, w_rows = SOURCES["worker"][-1]
defect = [list(r) for r in w_rows]
gone = defect.pop(5)
defect[0][2] = "교대조장" if defect[0][2] != "교대조장" else "운전원"
proc = defect[0][4]
tail = [["W-9001", "새로 1", "운전원", "2026-11-01", proc],      # 맞는 새 행
        ["W-9002", "새로 2", "운전원", "2026-13-45", proc],      # 날짜가 틀렸다
        ["", "이름 없음", "운전원", "2026-11-01", proc],          # 키가 비었다
        ["W-9003", "겹침 1", "운전원", "2026-11-01", proc],      # 키가 겹친다
        ["W-9003", "겹침 2", "운전원", "2026-11-02", proc]]
skipped = [len(defect) + 2 + i for i in (1, 2, 3, 4)]
defect += tail
buf = io.StringIO()
w = csv.writer(buf, lineterminator="\n")
w.writerow(w_cols)
w.writerows(defect)
open(os.path.join(ACC, "data", "worker-defects.csv"), "w", encoding="utf-8").write(buf.getvalue())
feature("1-3", "정제·식별자 매핑", "매핑 결과와 실패 건이 정답 집합과 일치", [
    check("1-3-a", "결함을 심은 인원 목록을 매핑에 돌리면 받아들일 항목의 수, 바뀐 항목의 수, 건너뛴 행이 정답과 같다", "mapping-test",
          ["questions/acceptance/data/worker-defects.csv: %s (마지막 판, 항목 %d개)에서 만들었다" % (file_of("worker", len(SOURCES["worker"])), len(w_rows)),
           "뺀 행: %s %d행의 항목 %s (삭제 1)" % (file_of("worker", len(SOURCES["worker"])), 5 + 2, gone[0]), "2행: 항목 %s 의 인원역할을 고쳤다 (변경 1)" % defect[0][0],
           "%d행: 새 항목 W-9001, 값이 모두 맞다 (추가 1)" % (skipped[0] - 1),
           "%d행: 교육이수일이 없는 날짜 2026-13-45 (건너뛴다)" % skipped[0], "%d행: 키 (사번)가 비었다 (건너뛴다)" % skipped[1],
           "%d행, %d행: 키 W-9003 이 겹친다 (둘 다 건너뛴다. D5 5절, D2 AD-157)" % (skipped[2], skipped[3]),
           "받아들일 항목의 수 = %d - 1 + 1" % len(w_rows),
           "이 확인이 보지 않는 것: 받아들인 항목 하나하나의 값 (돌려 보는 길은 수와 알림을 준다)"],
          inputSource="worker", effectiveDate="2026-12-20", file="questions/acceptance/data/worker-defects.csv",
          expect={"outcome": "WOULD_ACCEPT", "itemCount": len(w_rows), "added": 1, "changed": 1, "removed": 1, "skippedRows": skipped}),
])

# 1-4: 결함을 심은 물질안전자료 목록 (카드 C-22, D2 AD-471, AD-496). 물질안전자료의 매핑에 격리의 기준을 적은 사본에서 돌려 본다:
# 예시 Pack 의 매핑에는 기준을 적지 않는다 (이미 확정된 정답이 그대로다).
# 점수의 규칙 (D6 6절 "행의 점수")을 엔진과 따로 구현한다: 점수 = 제약을 지킨 속성의 수 ÷ 제약이 걸린 속성의 수, 소수 둘째 자리 (반은 올린다).
# 물질안전자료에 제약이 걸린 속성은 둘이다 (constraints.ttl 의 물질안전자료제약): 자료판번호 (있어야 하고 1 이상), 노출기준값 (있으면 0 이상).
Q_THRESHOLD = "0.85"
threshold_at = 'tabnit:inputSourceId "safety-sheet" ;'
assert sheet_mapping.count(threshold_at) == 1, "물질안전자료의 매핑에 입력 자료의 식별자를 적은 줄이 하나여야 한다"
Q_VARIANT = {"edits": [{"file": "mappings/safety-sheet.ttl", "find": threshold_at,
                        "replace": threshold_at + "\n    tabnit:qualityThreshold " + Q_THRESHOLD + " ;"}]}
q_name, q_date, q_cols, q_rows = SOURCES["safety-sheet"][-1]
assert q_cols == SDS_COLS and len(q_rows) >= 3
q_defect = [list(r) for r in q_rows]
q_defect[0][1] = "0"                                  # 2행: 있던 자료의 판 번호가 0 (1 이상이어야 한다)
q_defect[1][4] = "-1"                                 # 3행: 있던 자료의 노출 기준값이 음수 (0 이상이어야 한다)
q_defect[2][4] = ""                                   # 4행: 있던 자료의 노출 기준값을 비웠다 (있어야 하는 속성이 아니다: 지킨 것이다)
q_first_new = len(q_defect) + 2
q_defect += [["SDS-93", "", "2026-12-01", "피부자극성 구분2", "5", "아니오"],       # 판 번호가 없다 (있어야 한다)
             ["SDS-94", "0", "2026-12-01", "피부자극성 구분2", "-0.5", "아니오"],   # 둘 다 어겼다
             ["SDS-95", "1", "2026-12-01", "피부자극성 구분2", "5", "아니오"],      # 맞는 새 행
             ["SDS-96", "많음", "2026-12-01", "피부자극성 구분2", "5", "아니오"]]   # 판 번호가 숫자가 아니다: 읽지 못해 건너뛴다 (격리가 아니다)
def q_score(row):
    """행의 점수와 어긴 속성. 엔진과 따로 구현한 계산이다."""
    failed = []
    if row[1] == "" or int(row[1]) < 1:
        failed.append("자료판번호")
    if row[4] != "" and float(row[4]) < 0:
        failed.append("노출기준값")
    # 둘 가운데 지킨 수: 2 → 1.00, 1 → 0.50, 0 → 0.00 (소수 둘째 자리).
    # 어긴 속성은 이름의 글자 코드 순으로 적는다 (D7 5절).
    return "%.2f" % ((2 - len(failed)) / 2), sorted(failed)
q_quarantined, q_skipped, q_accepted = [], [], 0
for q_i, q_row in enumerate(q_defect):
    if not q_row[1].lstrip("-").isdigit() and q_row[1] != "":
        q_skipped.append(q_i + 2)
        continue
    q_s, q_failed = q_score(q_row)
    if float(q_s) < float(Q_THRESHOLD):
        q_quarantined.append({"rowNo": q_i + 2, "score": q_s, "failedAttributes": q_failed})
    else:
        q_accepted += 1
buf = io.StringIO()
w = csv.writer(buf, lineterminator="\n")
w.writerow(q_cols)
w.writerows(q_defect)
open(os.path.join(ACC, "data", "safety-sheet-defects.csv"), "w", encoding="utf-8").write(buf.getvalue())
# 남긴 판정의 확인 (카드 C-29, D2 AD-531): 위의 파일을 올려 세 행의 판정을 남기고, 다음 파일을 올린다.
# 다음 파일: 위와 같고, SDS-94 의 노출기준값만 -0.5 → -0.7 (여전히 둘 다 어겼지만 값이 달라졌다), SDS-95 의 노출기준값 5 → 6 (맞는 행의 변경).
q_next = [list(r) for r in q_defect]
q_changed_no = q_first_new + 1
assert q_next[q_changed_no - 2][0] == "SDS-94" and q_next[q_changed_no - 1][0] == "SDS-95"
q_next[q_changed_no - 2][4] = "-0.7"
q_next[q_changed_no - 1][4] = "6"
buf = io.StringIO()
w = csv.writer(buf, lineterminator="\n")
w.writerow(q_cols)
w.writerows(q_next)
open(os.path.join(ACC, "data", "safety-sheet-defects-next.csv"), "w", encoding="utf-8").write(buf.getvalue())
# 남기는 판정: 2행 승인, 3행 반려, SDS-94 의 행 반려. 엔진과 따로 적은 정답이다: 같은 키의 행이 같은 값으로 다시 왔을 때만 따른다.
q_decisions = [{"rowNo": 2, "decision": "APPROVE"}, {"rowNo": 3, "decision": "REJECT"}, {"rowNo": q_changed_no, "decision": "REJECT"}]
q_remembered = {2: "AUTO_APPROVED", 3: "AUTO_REJECTED"}       # 다음 파일에서 값이 그대로인 행
q_rows_no = [q["rowNo"] for q in q_quarantined]
assert set(d["rowNo"] for d in q_decisions) <= set(q_rows_no)
q_next_expect = [{"rowNo": n, "status": q_remembered.get(n, "PENDING"), "fromDecisionOfRow": n if n in q_remembered else None} for n in q_rows_no]
# 2행의 것을 끈 뒤 첫 파일을 돌려 본다: 2행은 다시 격리될 행, 3행은 자동 반려, SDS-94 의 행은 판정했을 때의 값으로 돌아왔으므로 자동 반려.
q_after_disable = [{"rowNo": n, "status": "PENDING" if n == 2 else "AUTO_REJECTED" if n in (3, q_changed_no) else "PENDING"} for n in q_rows_no]
q_rules_expect = sorted(({"itemKey": q_defect[d["rowNo"] - 2][0], "decision": d["decision"] + ("D" if d["decision"] == "APPROVE" else "ED"),
                          "appliedCount": 1 if d["rowNo"] in q_remembered else 0} for d in q_decisions), key=lambda r: r["itemKey"])
# 받아들일 항목: 지킨 행, 그리고 격리된 행 가운데 앞 판에 있던 항목 (그 항목은 앞 판의 것이 그대로 이어진다: 삭제가 아니다).
q_carried = sum(1 for q in q_quarantined if q["rowNo"] - 2 < len(q_rows))
feature("1-4", "품질 규칙 검사·리포트", "결함을 심은 레코드: 격리 대상 집합 일치 (누락·과잉 0), 점수 일치", [
    check("1-4-a", "결함을 심은 물질안전자료 목록을 돌리면 격리될 행의 집합과 그 점수와 어긴 속성이 정답과 같다", "mapping-test",
          ["questions/acceptance/data/safety-sheet-defects.csv: %s (마지막 판, 항목 %d개)에서 만들었다" % (file_of("safety-sheet", len(SOURCES["safety-sheet"])), len(q_rows)),
           "mappings/safety-sheet.ttl 에 격리의 기준 %s 를 적은 사본으로 시나리오를 처음부터 넣고 돌려 본다 (예시 Pack 의 매핑에는 기준이 없다)" % Q_THRESHOLD,
           "점수 = 제약을 지킨 속성의 수 ÷ 제약이 걸린 속성의 수, 소수 둘째 자리 (D6 6절 \"행의 점수\", D2 AD-496). 점수가 기준에 못 미치는 행을 격리한다",
           "constraints.ttl 의 물질안전자료제약: 제약이 걸린 속성은 둘이다. 자료판번호는 있어야 하고 1 이상 (sh:minCount 1, sh:minInclusive 1), 노출기준값은 0 이상 (sh:minInclusive 0)",
           "2행: 항목 %s 의 자료판번호를 0 으로 고쳤다: 하나를 어겼다 (0.50, 격리). 앞 판의 그 항목은 그대로 이어진다" % q_defect[0][0],
           "3행: 항목 %s 의 노출기준값을 -1 로 고쳤다: 하나를 어겼다 (0.50, 격리). 앞 판의 그 항목은 그대로 이어진다" % q_defect[1][0],
           "4행: 항목 %s 의 노출기준값을 비웠다: 있어야 하는 속성이 아니므로 어긴 것이 없다 (1.00, 받아들인다. 변경 1)" % q_defect[2][0],
           "%d행: 새 항목 SDS-93, 자료판번호가 없다: 하나를 어겼다 (0.50, 격리)" % q_first_new,
           "%d행: 새 항목 SDS-94, 자료판번호 0 과 노출기준값 -0.5: 둘 다 어겼다 (0.00, 격리)" % (q_first_new + 1),
           "%d행: 새 항목 SDS-95, 값이 모두 맞다 (1.00, 받아들인다. 추가 1)" % (q_first_new + 2),
           "%d행: 새 항목 SDS-96, 자료판번호가 숫자가 아니다: 읽지 못하는 행은 점수를 매기지 않고 건너뛴다 (격리가 아니다)" % (q_first_new + 3),
           "받아들일 항목의 수 = 지킨 행 %d + 격리된 행 가운데 앞 판의 것이 이어지는 항목 %d" % (q_accepted, q_carried),
           "이 확인이 보지 않는 것: 격리된 행을 승인하거나 반려한 뒤의 상태 (제품의 시험이 본다)"],
          variant=Q_VARIANT, inputSource="safety-sheet", effectiveDate="2026-12-20", file="questions/acceptance/data/safety-sheet-defects.csv",
          expect={"outcome": "WOULD_ACCEPT", "itemCount": q_accepted + q_carried, "added": 1, "changed": 1, "removed": 0,
                  "skippedRows": q_skipped, "quarantinedRows": q_quarantined}),
    check("1-4-b", "격리된 행의 판정을 남기면 다음 판에서 같은 행이 그 판정대로 자동으로 처리되고, 어느 판정에서 왔는지가 남으며, 끄면 다시 격리된다", "quarantine-remember",
          ["questions/acceptance/data/safety-sheet-defects.csv 를 2026-12-20 의 판으로 올린다 (1-4-a 가 돌려 본 그 파일). 격리된 행은 1-4-a 의 정답과 같다: %s행" % ", ".join(str(n) for n in q_rows_no),
           "판정을 남긴다 (remember): 2행 (%s) 승인, 3행 (%s) 반려, %d행 (SDS-94) 반려" % (q_defect[0][0], q_defect[1][0], q_changed_no),
           "questions/acceptance/data/safety-sheet-defects-next.csv 를 2026-12-21 의 판으로 올린다: 앞의 파일에서 SDS-94 의 노출기준값을 -0.5 에서 -0.7 로, SDS-95 의 노출기준값을 5 에서 6 으로 고쳤다. 다른 행은 그대로다",
           "남긴 판정은 같은 키의 행이 같은 값으로 다시 왔을 때만 따른다 (D3 6절 \"남긴 판정\", D2 AD-531). 2행과 3행은 값이 그대로다: 자동 승인, 자동 반려. 그 행에 적힌 남긴 판정의 번호는 그 행을 판정할 때 받은 번호다",
           "SDS-94 의 행은 값이 달라졌다: 남긴 판정을 따르지 않고 다시 격리된다 (판정을 기다린다). SDS-93 의 행은 남긴 판정이 없다: 격리된다",
           "남긴 판정의 목록: 셋이다. 자동으로 처리한 행의 수는 2행과 3행의 것이 1, SDS-94 의 것이 0",
           "2행의 남긴 판정을 끈 뒤 첫 파일을 2026-12-22 로 돌려 보면 (올리지 않는다. 바로 앞 판과 같은 바이트의 파일은 바뀐 것이 없다고 답하므로 첫 파일로 돌려 본다) 2행은 다시 격리될 행이고 3행은 여전히 자동 반려다. SDS-94 의 행은 판정했을 때의 값 (-0.5)으로 돌아왔다: 남긴 반려를 따른다",
           "이 확인이 보지 않는 것: 승인한 행이 만든 변동과 조치 (제품의 시험이 본다)"],
          variant=Q_VARIANT, inputSource="safety-sheet", effectiveDate="2026-12-20", file="questions/acceptance/data/safety-sheet-defects.csv",
          decisions=q_decisions, nextFile="questions/acceptance/data/safety-sheet-defects-next.csv", nextEffectiveDate="2026-12-21",
          disableDecisionOfRow=2, trialEffectiveDate="2026-12-22",
          expect={"first": [{"rowNo": n, "status": "PENDING"} for n in q_rows_no], "next": q_next_expect,
                  "rules": q_rules_expect, "afterDisable": q_after_disable}),
])

# 1-5
pack_text = open(os.path.join(OUT, "pack.ttl"), encoding="utf-8").read()
label_line = [l for l in pack_text.split("\n") if l.strip().startswith("rdfs:label ")]
version_line = [l for l in pack_text.split("\n") if l.strip().startswith("tabnit:packVersion ")]
format_line = [l for l in pack_text.split("\n") if l.strip().startswith("tabnit:formatVersion ")]
assert len(label_line) == len(version_line) == len(format_line) == 1, "pack.ttl 의 이름표, 버전, 형식의 버전은 한 줄씩이어야 한다"
old_label = label_line[0].split('"')[1]
old_version = version_line[0].split('"')[1]
major, minor, patch = old_version.split(".")
new_version = "%s.%s.%d" % (major, minor, int(patch) + 1)
new_label = old_label + " (고쳐 적재)"
feature("1-5", "온톨로지 정의 관리", "제약 위반 입력은 거부(400), 정의의 버전 이력 보존", [
    check("1-5-a", "정의를 고쳐 버전을 올려 적재하면 앞뒤의 버전과 바뀐 것의 앞뒤 값이 이력에 남는다", "load-history",
          ["pack.ttl 의 rdfs:label 줄: 이 확인이 이름표의 끝에 글자를 더한다", "pack.ttl 의 tabnit:packVersion 줄: %s 을 %s 로 올린다" % (old_version, new_version),
           "정답은 이 확인이 고친 것 그대로다: 바뀐 것은 Pack 의 이름표 하나, 앞의 값과 뒤의 값"],
          edits=[{"file": "pack.ttl", "find": label_line[0], "replace": label_line[0].replace(old_label, new_label)},
                 {"file": "pack.ttl", "find": version_line[0], "replace": version_line[0].replace(old_version, new_version)}],
          expect={"packVersion": new_version, "previousVersion": old_version,
                  "changes": [{"kind": "PACK", "change": "CHANGED", "before": old_label, "after": new_label}]}),
    check("1-5-b", "제약을 어기는 개체를 하나씩 등록하면 거부한다", "seam",
          ["constraints.ttl 의 물질안전자료제약: 자료판번호는 1 이상이어야 한다 (sh:minInclusive 1)",
           "입력은 그 제약을 어기는 자료 하나다 (자료판번호 0). 지어낸 번호라 이미 있는 자료와 겹치지 않는다",
           "정답: 하나씩 등록하는 API 는 제약 위반을 400 으로 거부한다 (D2 AD-476). 판으로 올리는 자료는 지금처럼 받고 보고한다: 이 확인이 보지 않는다"],
          seam="register-entity",
          input={"entityType": T_SDS, "key": "SDS-91", "values": {"자료판번호": "0", "자료개정일": "2026-12-20", "유해성구분": "피부자극성 구분2"}},
          expect={"status": 400}),
])

# 1-6
feature("1-6", "데이터 계약 관리", "필드 추가(호환)는 통과, 제거는 경고와 영향 목록", [
    check("1-6-a", "응답에 필드 하나를 더한 규격은 통과로 판정한다", "seam", ["이 확인이 만든 규격의 두 판: 뒤의 판이 응답의 항목 하나를 더했다"],
          seam="contract-compatibility", input={"change": "ADD_RESPONSE_FIELD"}, expect={"verdict": "PASS"}),
    check("1-6-b", "응답에서 필드 하나를 뺀 규격은 경고로 판정한다", "seam", ["이 확인이 만든 규격의 두 판: 뒤의 판이 응답의 항목 하나를 뺐다"],
          seam="contract-compatibility", input={"change": "REMOVE_RESPONSE_FIELD"}, expect={"verdict": "WARNING"}),
    check("1-6-c", "필드를 뺀 규격의 영향 목록에 그 주소를 부르는 화면과 그 필드를 열로 읽는 Pack 의 매핑이 나온다", "seam",
          ["화면: 제품의 규격 (docs/api/openapi.yaml)에서 주소 getApiContract 의 응답의 필드 operationCount 를 뺀 규격을 제품의 규격과 견준다. 그 주소를 부르는 화면은 데이터 계약 하나다 (화면의 코드에서 뽑은 표 docs/api/screen-usage.json)",
           "Pack: 이 확인이 만든 밖의 규격의 두 판. 주소 listWorkers 가 사번, 인원이름, 인원역할을 필드로 가진 목록을 답하고, 뒤의 판이 인원역할을 뺐다",
           "mappings/worker.ttl: 입력 자료 worker 가 열 인원역할을 속성 인원역할로 읽는다. 그 매핑은 오는 주소 (tabnit:contractOperation)를 적지 않았다: 열의 이름이 같아 꼽힌다 (declared 가 false)",
           "영향으로 무엇을 꼽는지는 대표가 정했다 (D2 AD-578, AD-580): 화면은 그 주소를 부르는 것, Pack 은 그 필드를 열로 읽는 매핑"],
          seam="contract-impact",
          input={"productField": "operationCount", "operationId": "listWorkers", "columns": ["사번", "인원이름", "인원역할"], "removedColumn": "인원역할"},
          expect={"verdict": "WARNING", "screens": ["데이터 계약"],
                  "packs": [{"inputSourceId": "worker", "column": "인원역할", "declared": False, "attributes": ["인원역할"]}]}),
])

# 1-7, 2-4
moved_rels = [r for r in REL if r[0] == "인원배치" and r[2] == MOVED]
moved_rels += [r for r in REL if r[0] != "인원배치" and MOVED in (r[1], r[2])]
as_of_sources = ["질문 Q-02, Q-03 의 정답: 그 개체가 끝인 관계 가운데 조회 시점에 유효한 것 (시작일 포함, 종료일 제외)"] + [rel_text(r) for r in moved_rels]
feature("1-7", "시점 버전 관리", "같은 질의를 두 조회 시점으로: 시점별 유효 관계 집합이 정답과 100% 일치 (2-4 와 한 줄)", [
    check("1-7-a", "옮긴 인원의 관계가 옮기기 전날과 옮긴 날에 정답과 같다", "questions", as_of_sources, ids=["Q-02", "Q-03"]),
])
sds_attr = [a for a in ATT if a[0] == eid(T_SDS, SDS_KEY)]
feature("2-4", "시점 조회", "같은 질의를 두 조회 시점으로: 시점별 유효 관계 집합이 정답과 100% 일치 (1-7 과 한 줄)", [
    check("2-4-a", "옮긴 인원의 관계가 두 조회 시점에서 정답과 같다", "questions", as_of_sources, ids=["Q-02", "Q-03"]),
    check("2-4-b", "물질안전자료의 속성 값이 판이 바뀐 날과 그 전날에 정답과 같다", "questions",
          ["질문 Q-42, Q-43 의 정답: 그 개체의 속성 값 가운데 조회 시점에 유효한 것. 이 두 질문의 정답은 이 도구의 계산이 아니라 아래의 행에서 손으로 적은 것이다 (대표가 확정했다, D2 AD-433)",
           "%s %d행, %s %d행: 항목 %s (판마다의 적용일이 값의 시작일이다)" % (
               file_of("safety-sheet", 1), row_of("safety-sheet", 1, lambda row, cols: row[0] == SDS_KEY),
               file_of("safety-sheet", 2), row_of("safety-sheet", 2, lambda row, cols: row[0] == SDS_KEY), SDS_KEY)]
          + ["%s = %s (%s 부터%s)" % (a[1], a[2], a[3], (" " + a[4] + " 전까지") if a[4] else "") for a in sds_attr][:12], ids=["Q-42", "Q-43"]),
])

# 2-1: 깊이 2 의 지도. 유형마다 한 개체 가운데 노드가 가장 적은 것 하나의 간선을 모두 적는다.
centers = sorted(deep, key=lambda e: (relation_map(e, CURRENT, 2)[2], e))
center = centers[0]
nodes2, edges2, total2, _, _ = relation_map(center, CURRENT, 2)
feature("2-1", "관계 지도 (2D/3D)", "출발 노드와 깊이 2: 노드·관계 목록이 정답 집합과 일치 (2-1 ~ 2-3 이 한 줄이다. 그 줄의 필터는 2-2 가, 경로와 경로 수는 2-3 이 본다)", [
    check("2-1-a", "유형마다 한 개체를 가운데 둔 깊이 2 의 지도의 노드와 관계가 정답과 같다", "questions",
          ["전수 대조 X-M 의 깊이 2 (%d개): 조회 시점 %s 에 유효한 관계를 방향과 무관하게 두 걸음 따라간 노드와, 두 끝이 모두 그 안인 관계" % (len(deep), CURRENT),
           "예: 가운데 %s 의 지도는 노드 %d개, 관계 %d개다. 그 관계가 나온 행:" % (center.split("|", 1)[1], total2, len(edges2))]
          + [rel_text(r) for r in edges2], ids=[XM[(e, 2)] for e in deep]),
])

# 2-2
subs = sorted(e for e in ALL_ENTITIES if type_of(e) == T_SUB)
sub_rows = []
for n_ed, (name, _, cols, rows) in enumerate(SOURCES["substance"], start=1):
    for i, r in enumerate(rows):
        if n_ed == 1 or r[0] not in [x[0] for x in SOURCES["substance"][0][3]]:
            if not any(s.startswith("%s %s" % (r[0], "")) for s in sub_rows): sub_rows.append("%s ← data/%s %d행" % (r[0], name, i + 2))
sub_rows = sorted(set(sub_rows))
assert sorted(s.split(" ")[0] for s in sub_rows) == [e.split("|")[2] for e in subs], "화학물질의 출처가 개체와 맞지 않는다"
# 속성으로 거르기 (D2 AD-506): 조회 시점에 유효한 값이 그 값과 같은 개체.
eqps = sorted(e for e in ALL_ENTITIES if type_of(e) == T_EQP)
FILTER_VALUE = "운영"
filtered = [e for e in eqps if attr(e, "설비상태", CURRENT, CURRENT) == FILTER_VALUE]
filtered_first = [e for e in eqps if attr(e, "설비상태", D0, D0) == FILTER_VALUE]
assert filtered and len(filtered) < len(eqps), "속성으로 거르는 예가 알맞지 않다: 맞는 것과 맞지 않는 것이 함께 있어야 한다"
assert len(filtered) != len(filtered_first), "속성으로 거르는 예가 알맞지 않다: 조회 시점에 따라 달라야 한다"
feature("2-2", "검색·필터", "유형·속성 필터 결과가 정답 집합과 일치 (2-1 과 한 줄)", [
    check("2-2-a", "유형으로 거른 개체의 집합이 정답과 같다", "entity-search",
          ["물질의 입력 자료의 모든 판에서 항목의 키 (물질번호)를 모았다: %d개" % len(subs)] + sub_rows,
          entityType=T_SUB, asOf=CURRENT, expect={"keys": [e.split("|")[2] for e in subs]}),
    check("2-2-b", "속성 하나로 거른 개체의 집합이 정답과 같다", "entity-search",
          ["속성 필터가 무엇인지: D2 AD-506, AD-514 (대표가 정했다, 2026-12-03, 12-04). 속성 하나를 골라 조회 시점에 그 값이 적은 값과 같은 개체만 남긴다 (값 전체가 같아야 한다. 영어 대소문자만 가리지 않는다)",
           "설비의 입력 자료의 모든 판에서, 조회 시점 %s 에 유효한 설비상태의 값이 '%s' 인 설비를 모았다 (이 도구가 계산했다): %d개. 다른 값의 설비 %d개는 빠진다" % (CURRENT, FILTER_VALUE, len(filtered), len(eqps) - len(filtered)),
           "값은 판이 바뀌며 달라진다: 같은 속성과 값으로 조회 시점 %s 에 물으면 %d개다 (이 확인은 %s 로 묻는다)" % (D0, len(filtered_first), CURRENT)],
          entityType=T_EQP, attribute="설비상태", attributeValue=FILTER_VALUE, asOf=CURRENT,
          expect={"keys": [e.split("|")[2] for e in filtered]}),
])

# 2-3: 두 개체 사이의 가장 짧은 경로. 그 날짜에 유효한 관계를 방향과 무관하게 너비 우선으로 넓힌다.
def shortest(a, b, day):
    live = [r for r in REL if valid(r[3], r[4], day)]
    near = {}
    for r in live:
        near.setdefault(r[1], []).append((r[2], r))
        near.setdefault(r[2], []).append((r[1], r))
    came, frontier = {a: None}, [a]
    while frontier and b not in came:
        nxt = []
        for n in frontier:
            for o, r in sorted(near.get(n, []), key=lambda x: (x[0], rel_id(x[1]))):
                if o not in came:
                    came[o] = (n, r)
                    nxt.append(o)
        frontier = nxt
    if b not in came: return None
    path, at = [], b
    while came[at] is not None:
        path.append(came[at][1])
        at = came[at][0]
    return path[::-1]
# 가장 짧은 경로의 수 (D2 AD-507). 경로 하나는 관계의 차례다: 두 개체 사이에 관계가 둘이면 경로도 둘이다.
# 출발 개체에서의 거리를 너비 우선으로 정한 뒤, 가까운 개체부터 "거리가 하나 느는 관계"마다 길의 수를 더한다.
def shortest_count(a, b, day):
    live = [r for r in REL if valid(r[3], r[4], day)]
    near = {}
    for r in live:
        near.setdefault(r[1], []).append(r[2])
        near.setdefault(r[2], []).append(r[1])
    dist, frontier = {a: 0}, [a]
    while frontier:
        nxt = []
        for n in frontier:
            for o in near.get(n, []):
                if o not in dist:
                    dist[o] = dist[n] + 1
                    nxt.append(o)
        frontier = nxt
    if b not in dist: return 0
    ways = {a: 1}
    for n in sorted(dist, key=lambda x: (dist[x], x)):
        for o in near.get(n, []):
            if dist[o] == dist[n] + 1:
                ways[o] = ways.get(o, 0) + ways[n]
    return ways[b]
path_to = eid(T_REQ, "REQ-01")
path_23 = shortest(MOVED, path_to, D0)
assert path_23 and 2 <= len(path_23) <= 6, "경로의 예가 알맞지 않다"
count_23 = shortest_count(MOVED, path_to, D0)
assert count_23 >= 1, "경로의 수의 예가 알맞지 않다"
feature("2-3", "경로 추적", "경로, 경로 수 일치 (2-1 과 한 줄)", [
    check("2-3-a", "두 개체 사이의 가장 짧은 경로의 길이가 정답과 같다", "relation-path",
          ["조회 시점 %s 에 유효한 관계를 방향과 무관하게 너비 우선으로 넓혀 처음 닿은 걸음 수: %d" % (D0, len(path_23)), "그 길이의 경로 하나:"]
          + [rel_text(r) for r in path_23], **{"from": kref(MOVED), "to": kref(path_to), "asOf": D0, "expect": {"found": True, "length": len(path_23)}}),
    check("2-3-b", "두 개체 사이의 가장 짧은 경로의 수가 정답과 같다", "relation-path",
          ["경로 수가 무엇인지: D2 AD-507, AD-512 (대표가 정했다, 2026-12-03, 12-04). 같은 길이의 가장 짧은 경로가 몇 개인가. 경로 하나는 관계의 차례이고 관계는 저장된 것마다 하나다 (두 개체 사이에 관계가 둘이면 경로도 둘)",
           "조회 시점 %s 에 유효한 관계를 방향과 무관하게 넓혀 출발 개체에서의 거리를 정하고, 가까운 개체부터 거리가 하나 느는 관계마다 길의 수를 더했다 (이 도구가 계산했다)" % D0,
           "2-3-a 와 같은 두 개체다. 가장 짧은 길이 %d, 그 길이의 경로 %d개" % (len(path_23), count_23),
           "수는 10진수의 글자로 견준다 (제품이 글자로 준다: 아주 클 수 있다)"],
          **{"from": kref(MOVED), "to": kref(path_to), "asOf": D0,
             "expect": {"found": True, "length": len(path_23), "shortestPathCount": str(count_23)}}),
])

# 2-5
feature("2-5", "관계 API", "출발 개체와 조회 시점으로 영향을 묻는 호출: 응답 스키마 일치 (조회 시점과 근거 포함) (2-6 과 한 줄)", [
    check("2-5-a", "영향을 묻는 호출의 답이 규격 파일의 모양과 맞고 조회 시점과 대상마다의 근거 경로가 있다", "schema",
          ["docs/api/openapi.yaml 의 getImpactFromEntity 의 200 응답 (application/json)",
           "출발 개체: %s %d행 (항목 %s). 조회 시점 %s" % (file_of("safety-sheet", 1), row_of("safety-sheet", 1, lambda row, cols: row[0] == SDS_KEY), SDS_KEY, DA),
           "대조하는 것: 형식, 필수 항목, 열거 값, 날짜의 꼴. 규격에 없는 항목이 답에 있는지는 보지 않는다 (D2 AD-461 의 (4))"],
          path="/api/v1/impact", operationId="getImpactFromEntity", query={"entityId": kref(eid(T_SDS, SDS_KEY)), "asOf": DA},
          present=["asOf"], equal={"asOf": DA}, each="targets", eachPresent=["path.steps"], atLeast=1),
])

# 2-6
total_actions = sum(len(v) for v in ACTIONS.values())
feature("2-6", "내보내기", "파일 건수 = 화면 건수 (2-5 와 한 줄)", [
    check("2-6-a", "조치의 목록의 전체 건수와 내보낸 파일의 행 수가 정답과 같다", "export-count",
          ["모든 변동의 조치의 수를 더했다 (전수 대조 X-A 의 계산): %d건" % total_actions]
          + ["%d단계 (%s): %d건" % (s, file_of(*[(src, i + 1) for src, i in [STEPS[s - 1]]][0]), sum(len(ACTIONS[(s, e[0])]) for e in EVENTS[s]))
             for s in sorted(EVENTS) if sum(len(ACTIONS[(s, e[0])]) for e in EVENTS[s])]
          + ["%s: 조치 %d건" % (event_src(s, e[0]), len(ACTIONS[(s, e[0])])) for s in sorted(EVENTS) for e in EVENTS[s] if ACTIONS[(s, e[0])]]
          + ["화면에 적힌 건수는 목록 API 가 준 전체 수다. 화면에서 읽는 것은 web/tests/exports.spec.ts 가 지어낸 작은 Pack 으로 본다"],
          list="/api/v1/actions", export="/api/v1/action-exports", query={"packId": "$packId"}, expect={"total": total_actions}),
    check("2-6-b", "변동 하나의 영향 대상의 전체 건수와 내보낸 파일의 행 수가 정답과 같다", "export-count",
          ["%s 의 변동의 영향 대상의 수 (전수 대조 %s 의 계산): %d건" % (event_src(STEP_A, SDS_KEY), XI[(STEP_A, SDS_KEY)], len(EV_TARGETS))],
          list="/api/v1/impact-scopes", export="/api/v1/impact-target-exports",
          query={"changeEventId": {"step": STEP_A, "itemKey": SDS_KEY.split("|")}}, expect={"total": len(EV_TARGETS)}),
])

# 3-1
# 기준의 글은 GS 사전상담 자료에 없다: 우리가 적은 초안이다 (D2 AD-557). 자료에는 docs/gs-material-fixes.md 대로 채운다.
_kinds = {"ADDED": "추가", "CHANGED": "변경", "REMOVED": "삭제"}
feature("3-1", "데이터 변동 이벤트", "판을 올리면 바뀐 항목마다 변동 이벤트가 하나씩 생기고 종류 (추가·변경·삭제)와 수가 정답과 일치", [
    check("3-1-a", "둘째 판부터의 모든 판에서 나온 변동 이벤트의 항목과 종류가 정답과 같다", "questions",
          ["시나리오의 둘째 판부터의 파일을 앞 판과 항목의 키로 견줘 나온 변동: %d건 (추가 %d, 변경 %d, 삭제 %d)"
           % (len(all_events_31 := [(s, e) for s in sorted(EVENTS) for e in EVENTS[s]]),
              sum(1 for _, e in all_events_31 if e[1] == "ADDED"), sum(1 for _, e in all_events_31 if e[1] == "CHANGED"),
              sum(1 for _, e in all_events_31 if e[1] == "REMOVED")),
           "판마다의 변동을 전수 대조 X-C 가 항목의 키와 종류까지 견준다 (%s ~ %s). 확정된 질문 Q-06, Q-07, Q-08 도 함께 본다" % (XC[sorted(EVENTS)[0]], XC[sorted(EVENTS)[-1]]),
           "판마다의 수:"]
          + ["%d단계: 변동 %d건 (%s)" % (s, len(EVENTS[s]),
                                      ", ".join("%s %d" % (_kinds[k], sum(1 for e in EVENTS[s] if e[1] == k)) for k in ("ADDED", "CHANGED", "REMOVED") if any(e[1] == k for e in EVENTS[s])) or "없다")
             for s in sorted(EVENTS)],
          ids=["Q-06", "Q-07", "Q-08"] + [XC[s] for s in sorted(EVENTS)]),
], note="기준의 글은 GS 사전상담 자료 11쪽에 없다: 우리가 적은 초안이다 (D2 AD-557)")

# 3-2, 3-3
feature("3-2", "구조화 문서 반입·버전 등록", "구조화 문서 두 판 (JSON, 16항목): 버전 등록 (3-4 와 한 줄)", [
    check("3-2-a", "물질안전자료를 JSON 으로 두 판 올리면 받아들이고 판의 번호가 1 과 2 다", "editions-registered",
          JSON_SOURCES + ["기준의 '16항목'은 자료의 숫자다: 이 Pack 의 물질안전자료는 판마다 자료 %d건, 자료마다 항목 여섯이다 (D2 AD-480, AD-482)" % len(SOURCES["safety-sheet"][0][3])],
          variant=JSON_VARIANT, steps=JSON_STEPS[:2], expect={"editionNos": [1, 2]}),
])
feature("3-3", "오프라인 변동 피드 반입", "서명 훼손 파일은 거부, 정상 파일은 이벤트 건수 일치", [
    check("3-3-a", "서명이 맞는 변동 피드를 넣으면 담긴 변동의 수만큼 변동 이벤트가 생긴다", "seam",
          ["피드에 담는 것: %s 와 %s 사이에 바뀐 항목 (1-2-a 와 같은 계산): %d건" % (file_of("worker", 1), file_of("worker", 2), len(wrk_events))]
          + ["%s: %s" % (event_src(STEP_B, e[0]), {"ADDED": "추가", "CHANGED": "변경", "REMOVED": "삭제"}[e[1]]) for e in wrk_events]
          + ["피드는 일부만 담은 변경 묶음이다 (D2 AD-467). 서명은 제품이 검증만 하고 공개 열쇠는 설치 설정에 둔다 (D2 AD-472)",
             "피드의 파일의 모양과 서명의 방식은 이 정답이 정하지 않는다: 카드 C-19 와 B-32 가 정한다"],
          seam="ingest-feed", input={"inputSource": "worker", "before": file_of("worker", 1), "after": file_of("worker", 2), "signature": "VALID"},
          expect={"accepted": True, "eventCount": len(wrk_events)}),
    check("3-3-b", "서명이 훼손된 변동 피드는 거부하고 변동 이벤트가 생기지 않는다", "seam",
          ["3-3-a 와 같은 피드의 내용을 한 글자 고친 것 (서명은 그대로): 서명이 맞지 않는다",
           "정답: 거부하고 변동 이벤트는 0건이다 (기준의 글 그대로)"],
          seam="ingest-feed", input={"inputSource": "worker", "before": file_of("worker", 1), "after": file_of("worker", 2), "signature": "TAMPERED"},
          expect={"accepted": False, "eventCount": 0}),
])

# 3-4
changed_rows = []
for e in EVENTS[STEP_A]:
    for entity, prop, before, after in CHANGED_VALUES[(STEP_A, e[0])]:
        changed_rows.append("%s 의 %s: %s → %s (%s, 앞의 값은 %s %d행)" % (event_src(STEP_A, e[0]), prop, before, after,
                            {"ADDED": "추가", "CHANGED": "변경", "REMOVED": "삭제"}[e[1]], file_of("safety-sheet", 1),
                            row_of("safety-sheet", 1, lambda row, cols, key=e[0]: row[0] == key)))
feature("3-4", "버전 비교", "변경 항목(항목 번호, 변경 전후)이 정답과 100% 일치 (3-2 와 한 줄)", [
    check("3-4-a", "물질안전자료의 두 판에서 바뀐 항목과 값의 앞뒤가 정답과 같다", "questions",
          ["%s 와 %s 를 항목의 키로 짝지어 칸마다 견줬다 (질문 Q-06, 전수 대조 %s)" % (file_of("safety-sheet", 1), file_of("safety-sheet", 2), XC[STEP_A])] + changed_rows
          + ["기준의 입력은 JSON 문서다. 이 확인의 입력은 CSV 두 판이다: JSON 두 판은 3-4-b 가 본다"], ids=["Q-06", XC[STEP_A]]),
    check("3-4-b", "같은 두 판을 JSON 으로 올려도 바뀐 항목과 값의 앞뒤가 같은 정답과 같다", "questions",
          JSON_SOURCES[:3] + ["정답은 3-4-a 와 같다 (질문 Q-06, 전수 대조 %s): 같은 행을 JSON 으로 적었을 뿐이다" % XC[STEP_A]] + changed_rows,
          variant=JSON_VARIANT, ids=["Q-06", XC[STEP_A]]),
])

# 3-5
edge_rows = []
for o, (depth, path, start, used) in EV_TARGETS:
    for p in path:
        t = rel_text(live_rel(p[0], p[1], p[2], used))
        if t not in edge_rows: edge_rows.append(t)
feature("3-5", "영향 범위 산출", "누락·과잉 0건, 전파 경로 (3-6 과 한 줄)", [
    check("3-5-a", "불산 자료가 바뀐 변동의 영향 대상 전부와 대상마다의 경로가 정답과 같다", "questions",
          ["%s 의 변동. 변동 대상에서 적용일 %s 과 그 전날 %s 에 유효한 관계를 Pack 의 영향 방향대로 깊이 %d 까지 따라갔다 (질문 Q-09, 전수 대조 %s)"
           % (event_src(STEP_A, SDS_KEY), EV_DAY, EV_PREV, MAX_DEPTH, XI[(STEP_A, SDS_KEY)]),
           "영향 대상 %d개. 정답의 대상을 모두 견준다: 하나라도 빠지거나 남으면 실패다. 경로가 거친 관계가 나온 행 (%d개):" % (len(EV_TARGETS), len(edge_rows))]
          + edge_rows, ids=["Q-09", XI[(STEP_A, SDS_KEY)]]),
])

# 3-6
all_events = [(s, e) for s in sorted(EVENTS) for e in EVENTS[s]]
feature("3-6", "영향 목록·이력", "이력 조회 가능 (3-5 와 한 줄)", [
    check("3-6-a", "변동 이벤트의 목록에 모든 변동이 있고 변동마다 영향 대상의 수가 정답과 같으며 그 영향 범위를 읽을 수 있다", "impact-history",
          ["시나리오의 둘째 판부터의 파일을 앞 판과 항목의 키로 견줘 나온 변동: %d건" % len(all_events),
           "변동마다의 영향 대상의 수는 전수 대조 X-I 의 계산이다. 변동이 나온 행:"]
          + ["%s: 영향 대상 %d개" % (event_src(s, e[0]), len(IMPACTS[(s, e[0])][0])) for s, e in all_events],
          expect={"total": len(all_events),
                  "changes": [{"step": s, "itemKey": e[0].split("|"), "targets": len(IMPACTS[(s, e[0])][0])} for s, e in all_events]}),
])

# 4-1
# 기준의 글은 GS 사전상담 자료에 없다: 우리가 적은 초안이다 (D2 AD-557). 1-5-a 가 Pack 을 고쳐 버전을 한 번 올린 뒤에 돈다.
_rules_text = open(os.path.join(OUT, "rules", "rules.ttl"), encoding="utf-8").read()
_rule_label_lines = [l for l in _rules_text.split("\n") if l.strip().startswith("rdfs:label ")]
_rule_label_line = _rule_label_lines[0]
assert _rules_text.count(_rule_label_line) == 1, "rules.ttl 의 첫 규칙의 이름표의 줄이 하나여야 한다"
_rule_label = _rule_label_line.split('"')[1]
_rule_no_first = [l for l in _rules_text.split("\n") if l.strip().startswith("tabnit:ruleNo ")][0].split('"')[1]
assert _rules_text.index("tabnit:ruleNo \"%s\"" % _rule_no_first) < _rules_text.index(_rule_label_line) < _rules_text.index("tabnit:ruleNo", _rules_text.index("tabnit:ruleNo \"%s\"" % _rule_no_first) + 1), "첫 이름표의 줄이 첫 규칙의 것이어야 한다"
third_version = "%s.%s.%d" % (major, minor, int(patch) + 2)
_version_after_15 = version_line[0].replace(old_version, new_version)
feature("4-1", "규칙 팩 관리", "규칙을 고쳐 버전을 올려 적재하면 바뀐 것이 이력에 남고, 앞의 적재로 되돌리면 그 버전의 규칙이 된다", [
    check("4-1-a", "규칙 하나의 이름표를 고쳐 버전을 올려 적재하면 앞뒤의 버전과 바뀐 규칙이 이력에 남는다", "load-history",
          ["rules/rules.ttl 의 규칙 %s 의 rdfs:label 줄: 이 확인이 이름표의 끝에 글자를 더한다" % _rule_no_first,
           "pack.ttl 의 tabnit:packVersion 줄: %s 을 %s 로 올린다 (1-5-a 가 %s 에서 %s 로 올린 뒤다)" % (new_version, third_version, old_version, new_version),
           "정답은 이 확인이 고친 것 그대로다: 바뀐 것은 규칙 하나다"],
          edits=[{"file": "rules/rules.ttl", "find": _rule_label_line, "replace": _rule_label_line.replace(_rule_label, _rule_label + " (고쳐 적재)")},
                 {"file": "pack.ttl", "find": _version_after_15, "replace": _version_after_15.replace(new_version, third_version)}],
          expect={"packVersion": third_version, "previousVersion": new_version, "changes": [{"kind": "RULE", "change": "CHANGED"}]}),
    check("4-1-b", "바로 앞의 적재로 되돌리면 버전과 그 규칙의 이름표가 고치기 전의 것이 되고 이력에 되돌리기로 남는다", "load-rollback",
          ["4-1-a 가 고쳐 적재한 것을 바로 앞의 적재 (버전 %s)로 되돌린다. 되돌리기는 적재할 때 보관한 정의로 한다 (폴더를 보지 않는다)" % new_version,
           "정답: 버전은 %s, 규칙 %s 의 이름표는 rules/rules.ttl 에 적힌 그대로다" % (new_version, _rule_no_first)],
          ruleNo=_rule_no_first, expect={"packVersion": new_version, "ruleLabel": _rule_label}),
], note="기준의 글은 GS 사전상담 자료 11쪽에 없다 (5쪽: 등록, 수정, 활성화, 버전): 우리가 적은 초안이다 (D2 AD-557)")

# 4-2, 4-3
def entity_src(entity, day=EV_DAY):
    """그 개체의 행. 그 날짜까지 들어온 판 가운데 가장 뒤의 것에서 찾는다 (조건이 본 값이 그 행의 값이다)."""
    for source in ORDER:
        if MAPPING[source][1][0] != type_of(entity): continue
        for n_ed in range(len(SOURCES[source]), 0, -1):
            _, date, cols, rows = SOURCES[source][n_ed - 1]
            if date > day: continue
            for i, r in enumerate(rows):
                if row_facts(source, r, cols)[0] == entity: return "%s %d행" % (file_of(source, n_ed), i + 2)
    return "다른 행이 가리킨 개체"
action_rows = ["규칙 %s (우선순위 %d) → 대상 %s (%s), 기한 %s, 담당자 %s" % (no, priority, target.split("|", 1)[1], entity_src(target), due, who or "미배정")
               for due, priority, no, target, prim, source, edition_no, who in EV_ACTIONS]
rules_used = sorted({a[2] for a in EV_ACTIONS})
feature("4-2", "규칙 평가·조치 생성", "기대 조치(근거 조항, 기한, 우선순위)와 일치 (4-3 과 한 줄)", [
    check("4-2-a", "불산 자료가 바뀐 변동의 조치 전부가 규칙, 우선순위, 대상, 기한, 근거까지 정답과 같다", "questions",
          ["%s 의 변동에 rules/rules.ttl 의 규칙 %s 을(를) 걸었다 (질문 Q-12, 전수 대조 %s). 조치 %d건" % (event_src(STEP_A, SDS_KEY), ", ".join(rules_used), XA[(STEP_A, SDS_KEY)], len(EV_ACTIONS)),
           "근거 조항: 변동이 생긴 개체 %s 와 그 판 (입력 자료 safety-sheet 의 %d판). 기한: 적용일 %s 에 규칙의 일수를 더했다" % (SDS_KEY, EV[6], EV_DAY)]
          + action_rows, ids=["Q-12", XA[(STEP_A, SDS_KEY)]]),
])
feature("4-3", "담당자 배정", "기대 담당자와 일치 (4-2 와 한 줄)", [
    check("4-3-a", "불산 자료가 바뀐 변동의 조치마다 담당자가 정답과 같다", "questions",
          ["rules/rules.ttl 의 규칙마다의 tabnit:assigneeRole 과 assignments.ttl 의 배정 표로 정했다 (전수 대조 %s 가 조치마다 담당자를 견준다)" % XA[(STEP_A, SDS_KEY)]]
          + sorted({"규칙 %s → 역할 %s → %s" % (a[2], ROLE_OF.get(a[2], "없음"), a[7] or "미배정") for a in EV_ACTIONS}), ids=["Q-12", XA[(STEP_A, SDS_KEY)]]),
])

# 4-4
by_assignee = {}
for (s, k), acts in ACTIONS.items():
    for a in acts:
        if a[7]: by_assignee[a[7]] = by_assignee.get(a[7], 0) + 1
assignees = sorted(by_assignee)
notified = max(assignees, key=lambda who: (by_assignee[who], who))
feature("4-4", "알림", "관리 화면의 알림, 모의 메일 발송 기록 (4-5 와 한 줄)", [
    check("4-4-a", "담당자의 수신함에 그 사람에게 배정된 조치마다 알림이 하나씩 있다", "notifications",
          ["모든 변동의 조치 가운데 담당자가 %s 인 것을 셌다 (전수 대조 X-A 의 계산): %d건" % (notified, by_assignee[notified]),
           "담당자는 rules/rules.ttl 의 역할과 assignments.ttl 의 배정 표로 정해진다. 조치가 만들어져 배정될 때 알림이 하나 생긴다 (docs/D8-rule-execution-spec.md 5절)"]
          + ["%s: 그 담당자의 조치 %d건" % (event_src(s, e[0]), sum(1 for a in ACTIONS[(s, e[0])] if a[7] == notified))
             for s in sorted(EVENTS) for e in EVENTS[s] if any(a[7] == notified for a in ACTIONS[(s, e[0])])],
          user=notified, notificationKind="ASSIGNED", expect={"count": by_assignee[notified]}),
    check("4-4-b", "알림마다 메일을 보낸 기록이 있다", "notification-mail",
          ["기준의 '모의 메일 발송 기록': 알림마다 메일을 보낸 것으로 기록되어야 한다 (D2 AD-461 의 (5))",
           "보낸 기록의 값의 이름은 정하지 않는다: 규격의 '보내지 않았다' (NOT_SENT)가 아니어야 한다는 것만 요구한다",
           "실행기는 제품을 설치 설정 tabnit.mail.mock-delivery=true 로 띄운다 (D2 AD-508): 알림마다 '모의 발송됨'과 보낸 때가 남는다"],
          user=notified, expect={"mailStatusIsNot": "NOT_SENT"}),
], users=[{"loginId": a, "roles": ["FIELD_OFFICER"]} for a in assignees])

# 4-5
t_due, t_priority, t_no, t_target, _, _, _, _ = EV_ACTIONS[0]
feature("4-5", "확정·처리 상태 추적", "확정, 보류, 완료의 조작: 전이 순서와 이력(누가, 언제, 앞뒤) 일치 (4-4 와 한 줄)", [
    check("4-5-a", "조치 하나를 보류, 확정, 완료하면 이력에 그 차례대로 누가, 언제, 앞뒤가 남는다", "transitions",
          ["조치: %s 의 변동에서 규칙 %s 이(가) 대상 %s (%s)에 만든 것" % (event_src(STEP_A, SDS_KEY), t_no, t_target.split("|", 1)[1], entity_src(t_target)),
           "정답은 이 확인이 한 조작의 차례 그대로다: 대기 → 보류 → 확정 → 완료. 누가는 조작한 사용자, 언제는 있고 뒤로 가지 않는 것을 본다"],
          user=OFFICER, change={"step": STEP_A, "itemKey": SDS_KEY.split("|")}, ruleNo=t_no, target=kref(t_target),
          decisions=[{"decision": "HOLD", "note": "합격 기준의 시험: 보류한다"}, {"decision": "CONFIRM", "note": None}, {"decision": "COMPLETE", "note": None}],
          expect={"history": [{"from": "PENDING", "to": "ON_HOLD"}, {"from": "ON_HOLD", "to": "CONFIRMED"}, {"from": "CONFIRMED", "to": "DONE"}]}),
], users=[{"loginId": OFFICER, "roles": FORMER_OFFICER}])

# 4-6: 규칙 하나를 꺼 둔 Pack 의 사본으로 처음부터 넣는다.
off_rule = rules_used[-1]
rules_text = open(os.path.join(OUT, "rules", "rules.ttl"), encoding="utf-8").read()
rule_line = '    tabnit:ruleNo "%s" ;' % off_rule
assert rules_text.count(rule_line) == 1, "rules.ttl 에 그 규칙 번호의 줄이 하나여야 한다"
feature("4-6", "규칙 시뮬레이션", "비활성 규칙으로 쓰기 없이: 활성화 후 실제 결과와 동일", [
    check("4-6-a", "꺼 둔 규칙을 켠 것으로 돌려 본 조치가 정답과 같고, 그 정답은 켜 둔 Pack 이 실제로 만든 조치와 같다", "simulation",
          ["rules/rules.ttl 의 규칙 %s 에 tabnit:enabled false 를 더한 사본으로 시나리오를 처음부터 넣는다" % off_rule,
           "정답은 켜 둔 규칙으로 계산한 그 변동의 조치다 (전수 대조 %s, 4-2 와 같은 계산): %d건" % (XA[(STEP_A, SDS_KEY)], len(EV_ACTIONS)),
           "기준의 '활성화 후 실제 결과'는 고치지 않은 Pack 의 실행에서 저장된 조치다: 그것도 같은 정답과 견준다"] + action_rows,
          variant=[{"file": "rules/rules.ttl", "find": rule_line, "replace": rule_line + "\n    tabnit:enabled false ;"}],
          expectFrom=XA[(STEP_A, SDS_KEY)], ruleNo=off_rule),
])

# 4-7
# 기준의 글은 GS 사전상담 자료에 없다: 우리가 적은 초안이다 (D2 AD-557). 4-5-a 가 쓴 조치와 다른 조치를 쓴다.
_h_due, _h_priority, _h_no, _h_target, _, _, _, _ = EV_ACTIONS[1]
assert (_h_no, _h_target) != (t_no, t_target), "4-5-a 와 다른 조치여야 한다"
feature("4-7", "조치 이력·근거", "조치의 상태를 바꾼 이력 (누가, 무엇에서 무엇으로, 사유)과 근거 (조항, 판, 경로)가 정답과 일치", [
    check("4-7-a", "조치 하나를 보류했다가 반려하면 이력에 그 차례대로 누가, 언제, 앞뒤가 남는다", "transitions",
          ["조치: %s 의 변동에서 규칙 %s 이(가) 대상 %s (%s)에 만든 것 (4-5-a 가 쓴 조치와 다른 것이다)" % (event_src(STEP_A, SDS_KEY), _h_no, _h_target.split("|", 1)[1], entity_src(_h_target)),
           "정답은 이 확인이 한 조작의 차례 그대로다: 대기 → 보류 → 반려. 누가는 조작한 사용자, 언제는 있고 뒤로 가지 않는 것을 본다",
           "보류와 반려에는 사유를 적어 보낸다 (없으면 제품이 받지 않는다). 이력의 줄마다 그 사유가 보낸 글 그대로 남았는지도 견준다"],
          user=OFFICER, change={"step": STEP_A, "itemKey": SDS_KEY.split("|")}, ruleNo=_h_no, target=kref(_h_target),
          decisions=[{"decision": "HOLD", "note": "합격 기준의 시험: 보류한다"}, {"decision": "REJECT", "note": "합격 기준의 시험: 반려한다"}],
          expect={"history": [{"from": "PENDING", "to": "ON_HOLD", "note": "합격 기준의 시험: 보류한다"},
                              {"from": "ON_HOLD", "to": "REJECTED", "note": "합격 기준의 시험: 반려한다"}]}),
    check("4-7-b", "모든 변동의 조치마다 근거 (변동이 생긴 개체와 그 판, 대상에 닿은 경로)가 정답과 같다", "questions",
          ["변동마다의 조치를 전수 대조 X-A 가 규칙, 대상, 기한, 근거까지 견준다 (%d개). 확정된 질문 Q-12 도 함께 본다" % len(XA),
           "근거: 변동이 생긴 개체와 그 입력 자료의 판. 영향 대상에 건 조치는 변동 대상에서 그 대상까지의 경로"],
          ids=["Q-12"] + [XA[k] for k in sorted(XA)]),
], users=[{"loginId": OFFICER, "roles": FORMER_OFFICER}], note="기준의 글은 GS 사전상담 자료 11쪽에 없다: 우리가 적은 초안이다 (D2 AD-557)")

# 5-1: 정답은 Pack 의 값이 아니라 D7 의 역할의 규칙이다.
feature("5-1", "로그인·사용자·권한", "읽기만 하는 토큰의 쓰기 호출, 권한 밖 역할의 건강정보 조회: 역할별 허용 표와 일치, 가린 필드 미노출", [
    check("5-1-a", "지금의 두 역할이 부를 수 있는 API 가 허용 표와 같다", "role-table",
          ["docs/D7-api-contract.md 2절 '역할': 담당자와 관리자는 보는 것 모두, 관리자만 Pack 적재",
           "docs/D7-api-contract.md 3절 'API 목록'의 역할 칸: 감사 기록 보기, 사용자 관리, 다시 처리, 변동 이벤트의 철회는 관리자만",
           "허용은 '권한 때문에 막히지 않는다'다: 처리했거나 (200), 권한을 지난 뒤에 입력이나 상태 때문에 거부한 것 (400, 409, 422). 거부는 403 이다",
           "조치의 결정 (POST, 빈 본문)은 담당자도 허용이다: 담당자의 바꾸는 요청이 권한 말고 다른 까닭으로 막히는 것이 아님을 함께 본다"],
          usersByRole={"officer": OFFICER, "admin": ADMIN},
          rows=[{"method": "GET", "path": "/api/v1/packs", "officer": "allowed", "admin": "allowed"},
                {"method": "GET", "path": "/api/v1/actions?packId={packId}", "officer": "allowed", "admin": "allowed"},
                {"method": "GET", "path": "/api/v1/change-events?packId={packId}", "officer": "allowed", "admin": "allowed"},
                {"method": "POST", "path": "/api/v1/action-decisions", "body": "{}", "officer": "allowed", "admin": "allowed"},
                {"method": "POST", "path": "/api/v1/pack-loads", "body": "{\"packId\":\"{packId}\"}", "officer": "forbidden", "admin": "allowed"},
                {"method": "GET", "path": "/api/v1/audit-records", "officer": "forbidden", "admin": "allowed"},
                {"method": "GET", "path": "/api/v1/users", "officer": "forbidden", "admin": "allowed"},
                {"method": "POST", "path": "/api/v1/change-reprocessings", "body": "{\"packId\":\"{packId}\"}", "officer": "forbidden", "admin": "allowed"},
                {"method": "POST", "path": "/api/v1/change-event-withdrawals", "body": "{}", "officer": "forbidden", "admin": "allowed"}]),
    check("5-1-c", "네 역할이 부를 수 있는 API 가 허용 표와 같다", "role-table",
          ["docs/D7-api-contract.md 2절 '역할과 권한'의 두 표 (권한 여덟, 역할 넷과 그 권한). D2 AD-486",
           "역할 하나만 가진 사용자 넷으로 부른다: 보기는 넷 모두, 판 올리기는 데이터 관리자, Pack 관리는 규칙 관리자, 조치 결정은 현업 담당자, 변동 관리·사용자 관리·감사 보기는 시스템 운영자",
           "허용은 '권한 때문에 막히지 않는다'다: 처리했거나 (200), 권한을 지난 뒤에 입력이나 상태나 본문의 형식 때문에 거부한 것 (400, 409, 415, 422). 거부는 403 이다",
           "바꾸는 요청은 빈 본문으로 보낸다: 권한을 지나면 입력이 틀렸다고 거부하므로 저장된 것이 바뀌지 않는다. 판 올리기는 파일 없이 보내므로 권한을 지나면 본문의 형식 때문에 거부한다 (415)"],
          usersByRole={"data": ROLE_USERS["DATA_MANAGER"], "rule": ROLE_USERS["RULE_MANAGER"], "field": ROLE_USERS["FIELD_OFFICER"], "operator": ROLE_USERS["SYSTEM_OPERATOR"]},
          rows=[role_row("GET", "/api/v1/packs", None),
                role_row("GET", "/api/v1/actions?packId={packId}", None),
                role_row("GET", "/api/v1/change-events?packId={packId}", None),
                role_row("GET", "/api/v1/notifications", None),
                role_row("POST", "/api/v1/editions", "data"),
                role_row("POST", "/api/v1/mapping-tests", "data"),
                role_row("POST", "/api/v1/pack-loads", "rule"),
                role_row("GET", "/api/v1/pack-folders", "rule"),
                role_row("POST", "/api/v1/action-decisions", "field"),
                role_row("POST", "/api/v1/action-bulk-decisions", "field"),
                role_row("POST", "/api/v1/action-assignments", "field"),
                role_row("POST", "/api/v1/change-reprocessings", "operator"),
                role_row("POST", "/api/v1/change-event-withdrawals", "operator"),
                role_row("GET", "/api/v1/users", "operator"),
                role_row("POST", "/api/v1/users", "operator"),
                role_row("POST", "/api/v1/user-updates", "operator"),
                role_row("GET", "/api/v1/audit-records", "operator"),
                role_row("GET", "/api/v1/audit-chain-check", "operator")]),
    check("5-1-b", "읽기만 하는 토큰으로 쓰는 호출을 하면 거부한다", "seam", ["기준의 글 그대로: 읽기만 하는 토큰의 쓰기 호출은 403 이어야 한다",
           "보기 (READ)만 가진 토큰을 만들어 그 토큰으로 부른다. 토큰은 권한을 직접 갖는다 (docs/D7-api-contract.md 9절 '밖의 시스템이 쓰는 토큰', D2 AD-488, 카드 E-30)"],
          seam="read-only-token-write", input={"method": "POST", "path": "/api/v1/pack-loads"}, expect={"status": 403}),
    check("5-1-d", "가린 값 보기 권한이 없는 토큰에는 가릴 속성의 값이 가려지고, 권한이 있는 토큰에는 그대로 온다", "seam",
          ["ontology.ttl 의 속성 검진구분 (작업인원): tabnit:sensitive true 로 적은 가릴 속성이다 (지어낸 속성. docs/D6-pack-spec.md 5절 '가릴 속성')",
           "이 확인이 작업인원 하나 (사번 W-9001)를 검진구분의 값과 함께 등록하고, 보기만 가진 토큰과 보기와 가린 값 보기를 가진 토큰으로 그 개체의 속성 값을 읽는다",
           "역할 넷은 모두 가린 값 보기를 갖는다 (D2 AD-577): 권한 밖의 요청은 그 권한을 주지 않은 토큰의 것이다",
           "정답: 권한이 없으면 값의 자리는 null 이고 masked 가 true, 권한이 있으면 넣은 값 그대로이고 masked 가 false 다 (docs/D7-api-contract.md 2절 '속성의 가림')"],
          seam="masked-attribute-read",
          input={"entityType": "작업인원", "key": "W-9001", "attribute": "검진구분",
                 "values": {"인원이름": "지어낸 인원", "인원역할": "설비기술자", "교육이수일": "2026-01-15", "검진구분": "특수검진 대상"}},
          expect={"withoutPermission": {"masked": True, "value": None}, "withPermission": {"masked": False, "value": "특수검진 대상"}}),
], [],
    users=[{"loginId": OFFICER, "roles": FORMER_OFFICER}] + [{"loginId": ROLE_USERS[role], "roles": [role]} for role in sorted(ROLE_USERS)])

# 5-2
feature("5-2", "감사 로그", "감사 로그의 조회 결과: 감사 로그 100% 기록 (5-3 과 한 줄)", [
    check("5-2-a", "보낸 요청이 하나도 빠지지 않고 감사 기록의 조회 결과에 있다", "audit-complete",
          ["정답은 이 확인이 보낸 요청의 목록이다: 성공 (200) 둘, 틀린 입력 (개체를 적지 않은 조회: 400) 하나, 담당자가 못 하는 일 (403) 둘",
           "결과의 줄과 거부의 줄에 적힌 응답의 상태가 보낸 요청이 받은 응답과 하나씩 짝이 맞아야 한다",
           "요청 하나는 시작과 결과의 두 줄이거나, 권한이 없어 거부된 한 줄이다 (docs/D7-api-contract.md 9절)"],
          user=AUDITEE,
          requests=[{"method": "GET", "path": "/api/v1/packs", "status": 200},
                    {"method": "GET", "path": "/api/v1/relations", "status": 400},
                    {"method": "GET", "path": "/api/v1/actions?packId={packId}", "status": 200},
                    {"method": "POST", "path": "/api/v1/pack-loads", "body": "{\"packId\":\"없는-Pack\"}", "status": 403},
                    {"method": "GET", "path": "/api/v1/audit-records", "status": 403}]),
], users=[{"loginId": AUDITEE, "roles": FORMER_OFFICER}])

# 5-3
# 설치한 제품으로만 돌릴 수 있다: 야간에 스크립트가 돌려 결과 파일을 남기고, 실행기는 그것을 읽는다 (D2 AD-510, AD-520).
# 이 확인은 Pack 의 값에 기대지 않는다 (스크립트는 시험용 Pack 으로 조작한다): 정답은 "같다"는 것 하나다.
feature("5-3", "백업·복원", "조작 → 백업 → 변경 → 복원: 복원 상태 = 백업 시점 (5-2 와 한 줄)", [
    check("5-3-a", "설치한 제품에서 조작, 백업, 변경, 복원을 한 뒤의 상태가 백업한 때와 같다", "nightly-result",
          ["tools/backup-restore-check.sh 가 배포 폴더를 설치해 조작 → 백업 → 변경 → 복원을 하고 표마다 견준 결과 (verify/build/backup-restore-result.json)",
           "정답: 감사 기록을 뺀 모든 표의 행의 수와 내용의 해시가 백업한 때와 같고 (행의 수는 백업 파일의 곁의 .summary 와도 같다), 감사 기록은 백업을 시작한 줄까지가 그대로이며 그 뒤의 줄은 복원의 줄뿐이다 (docs/D4-verification-questions.md 3절 '야간의 확인')",
           "백업한 뒤에 바꾼 것 (판 둘, 조치의 확정 하나, 사용자 하나)이 실제로 표를 바꿨어야 한다: 바꾼 것이 없으면 통과가 아니다"],
          status="nightly", reason="백업과 복원은 설치 스크립트의 명령이고 설치한 컨테이너에서만 돈다. 배포 폴더를 만들어 설치하는 데 십여 분이 걸려 PR 마다 돌리지 않는다 (D2 AD-510): 야간 실행에서 확인한다",
          result="backup-restore", expect={"result": "pass"}),
])

# 5-4
feature("5-4", "설정 관리 (Pack 설치·검증)", "정상, 호환 버전 불일치, 서명 훼손의 세 Pack: 불일치·훼손 Pack 은 거부, 정상 Pack 만 적용", [
    check("5-4-a", "정상인 Pack 은 적재되고 적은 버전으로 읽힌다", "pack-loaded", ["pack.ttl 의 tabnit:packVersion 줄: %s" % old_version],
          expect={"packVersion": old_version}),
    check("5-4-b", "형식의 버전이 맞지 않는 Pack 은 거부하고 적재된 Pack 은 그대로다", "load-rejected",
          ["pack.ttl 의 tabnit:formatVersion 줄: 이 확인이 제품이 읽지 못하는 값으로 고친다", "정답: 거부 (422)이고 적재된 Pack 의 버전이 고치기 전과 같다 (docs/D6-pack-spec.md 의 형식의 버전)"],
          edits=[{"file": "pack.ttl", "find": format_line[0], "replace": format_line[0].replace(" 1 ", " 99 ")}], expect={"status": 422}),
    check("5-4-c", "서명이 훼손된 Pack 은 거부하고 적재된 Pack 은 그대로다", "seam",
          ["서명한 Pack 의 사본에서 정의 파일 (pack.ttl)의 한 글자를 고친 것 (서명은 그대로): 서명이 맞지 않는다",
           "정답: 거부하고 적재된 Pack 의 버전이 그대로다 (%s). 서명은 제품이 검증만 하고 공개 열쇠는 설치 설정에 둔다 (D2 AD-472)" % old_version,
           "서명의 방식과 서명을 담는 자리는 이 정답이 정하지 않는다: 카드 B-32 가 정했다 (D6 9절 '서명', D2 AD-490)"],
          seam="load-signed-pack", input={"signature": "TAMPERED"}, expect={"loaded": False, "packVersion": old_version}),
])

HEAD_ACC = """# 제조 안전 Pack 의 합격 기준의 정답: 기능 %s. 형식은 D4 3절 "합격 기준의 정답"이다 (D2 AD-461, 카드 T-11).
#
# 손으로 고치지 않는다: tools/packs/manufacturing-safety-build.py 가 만든다.
# 정답은 예시 입력 파일에서 문서의 규칙을 엔진과 따로 구현한 계산으로 만든 값이다. 제품이 낸 답을 옮겨 적은 것이 아니다.
# 확인마다 sources 에 어느 입력 파일의 어느 행에서 어떻게 나왔는지 적었다. 모든 이름과 값은 지어낸 것이다.
# status: pass 는 통과해야 하는 확인, not-yet 은 아직 통과하지 않는 확인이다 (통과하게 되면 pass 로 고쳐야 실행이 통과한다).
# confirmed 가 있는 확인은 대표가 그 날 입력과 정답을 확정한 것이다. 없는 확인은 초안이다 (D4 4절: 정답은 대표가 정한다).
"""
for no, title, criterion, checks_, unwritten_, users_, note in ACC_FILES:
    doc = {"feature": no, "title": title, "criterion": criterion, "scenario": "S-01"}
    if note: doc["note"] = note
    doc["users"], doc["checks"], doc["unwritten"] = users_, checks_, unwritten_
    open(os.path.join(ACC, no + ".yaml"), "w", encoding="utf-8").write(HEAD_ACC % no + json.dumps(doc, ensure_ascii=False, indent=2) + "\n")
print("합격 기준의 정답: 기능", len(ACC_FILES), "개, 확인", sum(len(f[3]) for f in ACC_FILES), "개, 쓰지 못한 것", sum(len(f[4]) for f in ACC_FILES), "건")
