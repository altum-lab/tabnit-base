package com.altumlab.tabnit.verify;

import com.altumlab.tabnit.core.ImpactDirection;
import com.altumlab.tabnit.core.ImpactQuery;
import com.altumlab.tabnit.core.ImpactRequest;
import com.altumlab.tabnit.core.ImpactScope;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.function.Supplier;
import javax.sql.DataSource;

/**
 * 성능 점검 (보드 A-07, D2 AD-351). 큰 시험 자료를 넣은 제품에서 영향 범위 계산과 그 앞뒤의 한 줄기를 잰다.
 *
 * <p>{@link LargePackRun} 이 넣고 수를 견준 뒤에 부른다. 재는 것:
 * <ul>
 * <li>영향 범위 계산만: core 의 공개 API({@link ImpactQuery})를 변동 대상마다 바로 부른다. 저장과 규칙 실행이 들지 않는다.
 * <li>조회: 영향 범위(첫 쪽, 마지막 쪽, 가장 큰 쪽, 대상 하나, 끝까지), 조치, 관계. HTTP 로 묻는다 (화면이 묻는 길이다).
 * <li>저장소: 테이블의 크기와, 시간을 많이 쓴 질의. 오래 걸린 질의의 실행 계획은 파일로 남긴다.
 * </ul>
 *
 * <p>되풀이해 재어 가운데 값과 가장 큰 값을 적는다. 값은 돌리는 곳마다 다르다: 목표와 견주는 일은 사람이 한다
 * (D2 AD-72). 걸린 시간은 여기(엔진 밖)에서 잰다. 제품의 결과에는 닿지 않는다.
 */
final class LargeMeasure {

    /**
     * 영향 범위 계산 하나의 성능 목표 (D2 AD-355, D5 1절). 영향 대상 1,000개쯤에서 0.1초, 10,000개쯤에서 1초이고
     * 그 사이와 너머는 비례로 본다 (하나에 0.1 ms). 0.1초보다 작게 잡지는 않는다. 가운데 값과 견준다.
     *
     * @param impactTargets 영향 대상의 수
     * @return 목표 (밀리초)
     */
    static double targetMillis(long impactTargets) {
        return Math.max(100.0, impactTargets * 0.1);
    }

    /** 동시에 돌리는 수 (카드 A-16, D5 1절, D2 AD-427). */
    static final int CONCURRENT = 10;

    /** 동시에 열을 돌렸을 때의 영향 범위 계산 하나의 p95 의 목표 (밀리초. D5 1절, D2 AD-427). */
    static final double CONCURRENT_TARGET_MILLIS = 2_000.0;

    /**
     * p95: 작은 것부터 늘어놓아 백에 아흔다섯째의 자리의 값이다. 가장 가까운 자리로 잡는다 (사이를 채워 셈하지 않는다).
     *
     * @param micros 잰 값. 하나 이상
     */
    static long percentile95(List<Long> micros) {
        long[] sorted = micros.stream().mapToLong(Long::longValue).sorted().toArray();
        return sorted[(int) Math.ceil(sorted.length * 0.95) - 1];
    }

    /** 오래 걸린 질의로 보는 기준 (실행 계획을 남긴다). */
    private static final int SLOW_MILLIS = 50;

    private static final int PAGE = 50;

    private static final int LARGEST_PAGE = 200;

    private final LargePack.Spec spec;

    private final int rounds;

    private final Path slowLog;

    /**
     * @param rounds 변동마다 되풀이해 재는 횟수. 1 이상
     * @param slowLog 오래 걸린 질의의 실행 계획(저장소의 기록)을 남길 파일
     */
    LargeMeasure(LargePack.Spec spec, int rounds, Path slowLog) {
        if (rounds < 1) {
            throw new IllegalArgumentException("되풀이해 재는 횟수는 1 이상이어야 합니다. 받은 값: " + rounds + ".");
        }
        this.spec = spec;
        this.rounds = rounds;
        this.slowLog = slowLog;
    }

    /**
     * 재는 동안의 저장소 설정. 질의마다의 시간을 모으고(pg_stat_statements), 오래 걸린 질의의 실행 계획을 기록에 남긴다
     * (auto_explain). 실행 계획은 어림값만 남긴다: 질의마다 실제 값을 재게 하면 재는 일이 시간을 바꾼다.
     */
    static String[] databaseCommand() {
        return new String[] { "postgres", "-c", "shared_preload_libraries=pg_stat_statements,auto_explain", "-c",
                "pg_stat_statements.track=all", "-c", "auto_explain.log_min_duration=" + SLOW_MILLIS + "ms", "-c",
                "auto_explain.log_analyze=off" };
    }

    /**
     * 잰 것을 보고에 더한다.
     *
     * @param eventByKey 변동이 난 행의 키마다 그 변동 이벤트의 id
     * @return 재지 못했거나 계산한 수가 셈한 수와 다른가
     */
    boolean after(List<String> lines, LargePack.Expected expected, Map<String, String> eventByKey, HttpProduct http,
            HttpProduct assignee, DataSource dataSource, String jdbcUrl, String user, String password) {
        lines.add("── 재기 (변동 " + expected.changes().size() + "개 x " + this.rounds + "번) ──");
        if (expected.changes().isEmpty()) {
            lines.add("  변동이 없어 영향 범위를 재지 않았습니다. 변동의 수를 1 이상으로 주세요.");
            return false;
        }
        boolean failed = false;
        Map<String, List<Long>> samples = new LinkedHashMap<>();
        ImpactQuery impact = new ImpactQuery(dataSource);
        long computed = -1;
        boolean sameCount = true;
        // 영향 대상의 수마다 계산에 걸린 시간 (마이크로초). 목표가 영향 대상의 수에 달려 있다.
        Map<Long, List<Long>> calculations = new TreeMap<>();
        // 동시에 돌려 잴 계산들. 변동마다 한 번씩 모은다 (첫 바퀴에서).
        List<ImpactRequest> requests = new ArrayList<>();
        for (int round = 0; round < this.rounds; round++) {
            for (LargePack.ExpectedChange change : expected.changes()) {
                String scopePath = "/api/v1/impact-scopes?changeEventId=" + HttpProduct.encoded(eventByKey.get(change.itemKey()));
                // 끝까지 받는다. 그 안에서 출발 개체, 기준 날짜, 관계 유형을 얻는다.
                Product.Reply whole = timed(samples, "영향 범위 조회: 끝까지 (한 쪽 " + LARGEST_PAGE + "개씩)",
                        () -> http.impactScope(eventByKey.get(change.itemKey())));
                if (whole.status() != 200 || !(whole.body() instanceof Map<?, ?> scope)
                        || !(scope.get("targets") instanceof List<?> targets)) {
                    lines.add("  실패  영향 범위를 받지 못했습니다: " + change.itemKey() + " HTTP " + whole.status());
                    return true;
                }
                if (targets.isEmpty()) {
                    continue;
                }
                Map<?, ?> first = (Map<?, ?>) targets.get(0);
                Map<?, ?> last = (Map<?, ?>) targets.get(targets.size() - 1);
                String start = String.valueOf(((Map<?, ?>) first.get("path")).get("startEntityId"));
                Map<String, ImpactDirection> directions = new TreeMap<>();
                for (Object target : targets) {
                    for (Object step : (List<?>) ((Map<?, ?>) ((Map<?, ?>) target).get("path")).get("steps")) {
                        // 생성기가 만든 관계 유형은 모두 출발에서 도착으로 퍼진다.
                        directions.put(String.valueOf(((Map<?, ?>) step).get("relationType")), ImpactDirection.SOURCE_TO_TARGET);
                    }
                }
                ImpactRequest request = new ImpactRequest(List.of(start),
                        List.of(LocalDate.parse(String.valueOf(scope.get("asOfPrevious"))),
                                LocalDate.parse(String.valueOf(scope.get("asOfEffective")))),
                        directions, ((Number) scope.get("maxDepth")).intValue());
                if (round == 0) {
                    requests.add(request);
                }
                String calculation = "영향 범위 계산 (core): 영향 대상 " + change.impactTargets() + "개";
                ImpactScope calculated = timed(samples, calculation, () -> impact.impactScope(request));
                List<Long> taken = samples.get(calculation);
                calculations.computeIfAbsent((long) change.impactTargets(), key -> new ArrayList<>())
                    .add(taken.get(taken.size() - 1));
                computed = calculated.targets().size();
                if (computed != change.impactTargets()) {
                    sameCount = false;
                    lines.add("  실패  영향 범위 계산 (core) 의 영향 대상의 수: " + change.itemKey() + " 셈한 수 "
                            + change.impactTargets() + ", 계산한 수 " + computed);
                }
                long total = change.impactTargets();
                failed |= get(samples, lines, http, "영향 범위 조회: 첫 쪽 " + PAGE + "개", scopePath + "&offset=0&limit=" + PAGE);
                failed |= get(samples, lines, http, "영향 범위 조회: 마지막 쪽 " + PAGE + "개",
                        scopePath + "&offset=" + Math.max(0, total - PAGE) + "&limit=" + PAGE);
                failed |= get(samples, lines, http, "영향 범위 조회: 한 쪽 " + LARGEST_PAGE + "개",
                        scopePath + "&offset=0&limit=" + LARGEST_PAGE);
                failed |= get(samples, lines, http, "영향 범위 조회: 대상 하나",
                        scopePath + "&entityId=" + HttpProduct.encoded(String.valueOf(last.get("entityId"))) + "&offset=0&limit="
                                + PAGE);
                String actionsPath = "/api/v1/actions?packId=" + HttpProduct.encoded(expected.packId()) + "&changeEventId="
                        + HttpProduct.encoded(eventByKey.get(change.itemKey()));
                failed |= get(samples, lines, http, "조치 조회: 첫 쪽 " + PAGE + "개", actionsPath + "&offset=0&limit=" + PAGE);
                failed |= get(samples, lines, http, "조치 조회: 한 쪽 " + LARGEST_PAGE + "개",
                        actionsPath + "&offset=0&limit=" + LARGEST_PAGE);
                String relations = "/api/v1/relations?asOf=" + LargePack.CHANGED_DATE + "&offset=0&limit=" + PAGE + "&entityId=";
                failed |= get(samples, lines, http, "관계 조회: 변동 대상 (첫 쪽 " + PAGE + "개)", relations + HttpProduct.encoded(start));
                // 관계 지도 (A-06): 변동 대상을 가운데 두고 깊이마다. 방향을 보지 않으므로 깊이 3 은 위층으로도 퍼진다.
                for (int depth = 1; depth <= 3; depth++) {
                    failed |= get(samples, lines, http, "관계 지도: 변동 대상을 가운데로 깊이 " + depth,
                            "/api/v1/relation-map?asOf=" + LargePack.CHANGED_DATE + "&depth=" + depth + "&entityId="
                                    + HttpProduct.encoded(start));
                }
                // Pack 의 전체 지도 (A-20): 가운데 개체가 없다. 유효한 관계를 모두 세므로 자료의 크기만큼 걸린다.
                failed |= get(samples, lines, http, "Pack 의 전체 지도",
                        "/api/v1/pack-relation-map?asOf=" + LargePack.CHANGED_DATE + "&packId="
                                + HttpProduct.encoded(expected.packId()));
                // 깊이 1 의 대상: 들어오는 관계와 나가는 관계가 모두 있다.
                failed |= get(samples, lines, http, "관계 조회: 가운데 층의 개체 (첫 쪽 " + PAGE + "개)",
                        relations + HttpProduct.encoded(String.valueOf(first.get("entityId"))));
            }
        }
        if (sameCount && computed >= 0) {
            lines.add("  같음  영향 범위 계산 (core) 의 영향 대상의 수: " + computed);
        }
        failed |= comparison(samples, lines, http, expected.packId());
        failed |= actionsAndInbox(samples, lines, http, assignee, expected.packId());
        samples.forEach((what, taken) -> lines.add(summary(what, taken)));
        // 목표와 견준다. 넘어도 실패로 끝내지는 않는다: 걸린 시간은 기계와 그날의 사정에 따라 흔들린다 (D2 AD-355).
        for (Map.Entry<Long, List<Long>> entry : calculations.entrySet()) {
            double median = median(entry.getValue()) / 1000.0;
            double target = targetMillis(entry.getKey());
            lines.add(String.format("  %s  영향 범위 계산 (core) 의 가운데 값 %.1f ms, 목표 %.1f ms (영향 대상 %d개)",
                    median <= target ? "목표 안" : "목표 넘음", median, target, entry.getKey()));
        }
        failed |= concurrent(lines, impact, requests);
        failed |= !sameCount;
        failed |= storage(lines, jdbcUrl, user, password);
        return failed;
    }

    /**
     * 조치를 Pack 전체에서, 담당자로 걸러, 묶어서 보는 것과 담당자의 수신함, 한 번에 바꾸기, 적재 이력을 잰다
     * (카드 T-09. D2 AD-450, AD-455, AD-457, AD-458). 한 번에 바꾸기는 저장된 것을 바꾸므로 맨 뒤에 한 번만 한다.
     */
    private boolean actionsAndInbox(Map<String, List<Long>> samples, List<String> lines, HttpProduct http,
            HttpProduct assignee, String packId) {
        boolean failed = false;
        String pack = "packId=" + HttpProduct.encoded(packId);
        Product.Reply all = http.get("/api/v1/actions?" + pack + "&limit=1");
        long actions = all.status() == 200 && all.body() instanceof Map<?, ?> body ? ((Number) body.get("total")).longValue() : -1;
        Product.Reply count = assignee.get("/api/v1/notification-count");
        long unread = count.status() == 200 && count.body() instanceof Map<?, ?> body ? ((Number) body.get("unread")).longValue() : -1;
        lines.add("  조치 " + actions + "개, 담당자의 안 읽은 알림 " + unread + "개에서 잰다");
        for (int round = 0; round < this.rounds; round++) {
            failed |= get(samples, lines, http, "조치 조회: Pack 전체 (첫 쪽 " + PAGE + "개)", "/api/v1/actions?" + pack + "&limit=" + PAGE);
            failed |= get(samples, lines, http, "조치 조회: Pack 전체 (마지막 쪽 " + PAGE + "개)",
                    "/api/v1/actions?" + pack + "&limit=" + PAGE + "&offset=" + Math.max(0, actions - PAGE));
            failed |= get(samples, lines, http, "조치 조회: 담당자로 거름 (첫 쪽 " + PAGE + "개)",
                    "/api/v1/actions?" + pack + "&limit=" + PAGE + "&assignee=" + LargePack.ASSIGNEE);
            failed |= get(samples, lines, http, "조치 조회: 미배정 (첫 쪽 " + PAGE + "개)",
                    "/api/v1/actions?" + pack + "&limit=" + PAGE + "&unassigned=true");
            failed |= get(samples, lines, http, "조치 조회: 대기만 (첫 쪽 " + PAGE + "개)",
                    "/api/v1/actions?" + pack + "&limit=" + PAGE + "&status=PENDING");
            failed |= get(samples, lines, http, "조치의 묶음: Pack 전체 (첫 쪽 " + PAGE + "개)",
                    "/api/v1/action-groups?" + pack + "&limit=" + PAGE);
            failed |= get(samples, lines, http, "조치의 묶음: 담당자로 거름", "/api/v1/action-groups?" + pack + "&limit=" + PAGE
                    + "&assignee=" + LargePack.ASSIGNEE);
            failed |= get(samples, lines, assignee, "수신함: 첫 쪽 " + PAGE + "개", "/api/v1/notifications?limit=" + PAGE);
            failed |= get(samples, lines, assignee, "수신함: 안 읽은 것만 (첫 쪽 " + PAGE + "개)",
                    "/api/v1/notifications?unreadOnly=true&limit=" + PAGE);
            failed |= get(samples, lines, assignee, "수신함: 안 읽은 수", "/api/v1/notification-count");
            failed |= get(samples, lines, http, "Pack 의 적재 이력", "/api/v1/pack-loads?" + pack);
        }
        // 한 번에 확정: 담당자가 있는 대기인 조치를 가장 많이 (500 개까지) 모아 한 번에 보낸다. 조치마다 이력과 알림이 남는다.
        List<String> items = new ArrayList<>();
        for (int offset = 0; items.size() < BULK && offset < BULK; offset += LARGEST_PAGE) {
            Product.Reply page = http.get("/api/v1/actions?" + pack + "&status=PENDING&assignee=" + LargePack.ASSIGNEE
                    + "&limit=" + LARGEST_PAGE + "&offset=" + offset);
            if (page.status() != 200 || !(page.body() instanceof Map<?, ?> body) || !(body.get("actions") instanceof List<?> found)
                    || found.isEmpty()) {
                break;
            }
            for (Object item : found) {
                if (items.size() < BULK) {
                    Map<?, ?> action = (Map<?, ?>) item;
                    items.add("{\"actionId\":" + HttpProduct.quoted(String.valueOf(action.get("id"))) + ",\"expectedRevision\":"
                            + action.get("revision") + "}");
                }
            }
        }
        if (items.isEmpty()) {
            lines.add("  한 번에 확정: 담당자가 있는 대기인 조치가 없어 재지 않았습니다.");
            return failed;
        }
        String what = "한 번에 확정: 조치 " + items.size() + "개 (이력과 알림이 조치마다 남는다)";
        Product.Reply changed = timed(samples, what,
                () -> http.postJson("/api/v1/action-bulk-decisions", "{\"decision\":\"CONFIRM\",\"items\":[" + String.join(",", items) + "]}"));
        if (changed.status() != 200) {
            lines.add("  실패  " + what + ": HTTP " + changed.status() + " " + changed.body());
            return true;
        }
        failed |= get(samples, lines, assignee, "수신함: 안 읽은 수 (한 번에 확정한 뒤)", "/api/v1/notification-count");
        failed |= changeWithdrawal(samples, lines, http, pack);
        return failed;
    }

    /**
     * 변동 이벤트 하나를 철회하고 되돌리는 것을 잰다 (카드 T-10, D2 AD-460). 조치마다 이력과 알림이 남는다: 그 변동의
     * 대기와 보류인 조치의 수만큼 걸린다. 저장된 것을 바꾸므로 한 번씩만 하고, 되돌려 처음의 상태로 둔다.
     */
    private boolean changeWithdrawal(Map<String, List<Long>> samples, List<String> lines, HttpProduct http, String pack) {
        // 가장 최근의 변동 가운데 대기인 조치가 가장 많은 것을 고른다 (앞에서 한 번에 확정한 변동이 아닌 것).
        Product.Reply events = http.get("/api/v1/change-events?" + pack + "&status=PROCESSED&limit=" + PAGE);
        if (events.status() != 200 || !(events.body() instanceof Map<?, ?> body) || !(body.get("changes") instanceof List<?> changes)
                || changes.isEmpty()) {
            lines.add("  변동의 철회: 처리된 변동이 없어 재지 않았습니다.");
            return false;
        }
        String chosen = null;
        long most = -1;
        for (Object item : changes) {
            String id = String.valueOf(((Map<?, ?>) item).get("changeEventId"));
            Product.Reply pending = http.get("/api/v1/actions?" + pack + "&status=PENDING&limit=1&changeEventId=" + HttpProduct.encoded(id));
            long count = pending.status() == 200 && pending.body() instanceof Map<?, ?> found ? ((Number) found.get("total")).longValue() : -1;
            if (count > most) {
                most = count;
                chosen = id;
            }
        }
        String id = chosen;
        String withdrawing = "변동의 철회: 대기인 조치 " + most + "개 (이력과 알림이 조치마다 남는다)";
        Product.Reply withdrawn = timed(samples, withdrawing, () -> http.postJson("/api/v1/change-event-withdrawals",
                "{\"changeEventId\":" + HttpProduct.quoted(id) + ",\"change\":\"WITHDRAW\",\"note\":\"재려고 철회한다\"}"));
        if (withdrawn.status() != 200) {
            lines.add("  실패  " + withdrawing + ": HTTP " + withdrawn.status() + " " + withdrawn.body());
            return true;
        }
        String restoring = "변동의 철회를 되돌리기: 조치 " + most + "개";
        Product.Reply restored = timed(samples, restoring, () -> http.postJson("/api/v1/change-event-withdrawals",
                "{\"changeEventId\":" + HttpProduct.quoted(id) + ",\"change\":\"RESTORE\",\"note\":\"재고 되돌린다\"}"));
        if (restored.status() != 200) {
            lines.add("  실패  " + restoring + ": HTTP " + restored.status() + " " + restored.body());
            return true;
        }
        // 되돌린 뒤의 수가 처음과 같은가.
        Product.Reply after = http.get("/api/v1/actions?" + pack + "&status=PENDING&limit=1&changeEventId=" + HttpProduct.encoded(id));
        long back = after.status() == 200 && after.body() instanceof Map<?, ?> found ? ((Number) found.get("total")).longValue() : -1;
        if (back != most) {
            lines.add("  실패  변동의 철회를 되돌린 뒤 대기인 조치의 수: 처음 " + most + ", 지금 " + back);
            return true;
        }
        lines.add("  같음  변동의 철회를 되돌린 뒤 대기인 조치의 수: " + back);
        return false;
    }

    /** 한 번에 바꾸는 조치의 수. 제품이 받는 가장 큰 값이다 (D7 7절 "묶어 보기"). */
    private static final int BULK = 500;

    /**
     * 두 판의 비교를 잰다 (카드 A-16). 같은 입력 자료의 판이 둘 이상이면 가장 앞의 둘을 견준다 (HTTP).
     * 판이 둘이 안 되면 재지 않고 그렇다고 적는다.
     */
    private boolean comparison(Map<String, List<Long>> samples, List<String> lines, HttpProduct http, String packId) {
        Product.Reply listed = http.get("/api/v1/editions?limit=" + LARGEST_PAGE + "&packId=" + HttpProduct.encoded(packId));
        if (listed.status() != 200 || !(listed.body() instanceof Map<?, ?> body) || !(body.get("editions") instanceof List<?> editions)) {
            lines.add("  실패  판의 목록을 받지 못했습니다: HTTP " + listed.status());
            return true;
        }
        // 입력 자료마다 판 번호의 차례로 모은다.
        Map<String, Map<Integer, String>> bySource = new TreeMap<>();
        for (Object item : editions) {
            Map<?, ?> edition = (Map<?, ?>) item;
            bySource.computeIfAbsent(String.valueOf(edition.get("inputSourceId")), key -> new TreeMap<>())
                .put(((Number) edition.get("editionNo")).intValue(), String.valueOf(edition.get("editionId")));
        }
        for (Map<Integer, String> numbered : bySource.values()) {
            if (numbered.size() >= 2) {
                List<String> ids = new ArrayList<>(numbered.values());
                String path = "/api/v1/edition-comparison?fromEditionId=" + HttpProduct.encoded(ids.get(0)) + "&toEditionId="
                        + HttpProduct.encoded(ids.get(1));
                boolean failed = false;
                for (int round = 0; round < this.rounds; round++) {
                    failed |= get(samples, lines, http, "두 판의 비교 (행 " + this.spec.entities() / this.spec.layers() + "개쯤)", path);
                }
                return failed;
            }
        }
        lines.add("  두 판의 비교: 같은 입력 자료의 판이 둘이 안 되어 재지 않았습니다.");
        return false;
    }

    /**
     * 영향 범위 계산을 동시에 열을 돌려 잰다 (카드 A-16, D2 AD-427). 열이 저마다 모아 둔 계산을 차례로 되풀이한다:
     * 계산 하나마다 걸린 시간을 재어 p95 를 목표와 견준다. 넘어도 실패로 끝내지 않는다 (걸린 시간은 기계마다 다르다).
     * 계산은 core 를 바로 부른다 (저장과 규칙 실행이 들지 않는다. AD-355 의 목표와 같은 것을 잰다).
     *
     * @return 재다가 오류가 났는가
     */
    private boolean concurrent(List<String> lines, ImpactQuery impact, List<ImpactRequest> requests) {
        if (requests.isEmpty()) {
            lines.add("  영향 범위 계산 (core) 동시 " + CONCURRENT + ": 영향 대상이 있는 변동이 없어 재지 않았습니다.");
            return false;
        }
        List<Long> micros = java.util.Collections.synchronizedList(new ArrayList<>());
        java.util.concurrent.ExecutorService pool = java.util.concurrent.Executors.newFixedThreadPool(CONCURRENT);
        java.util.concurrent.CountDownLatch start = new java.util.concurrent.CountDownLatch(1);
        List<java.util.concurrent.Future<?>> running = new ArrayList<>();
        for (int worker = 0; worker < CONCURRENT; worker++) {
            running.add(pool.submit(() -> {
                start.await();
                for (int round = 0; round < this.rounds; round++) {
                    for (ImpactRequest request : requests) {
                        long started = System.nanoTime();
                        impact.impactScope(request);
                        micros.add((System.nanoTime() - started) / 1_000);
                    }
                }
                return null;
            }));
        }
        start.countDown();
        try {
            for (java.util.concurrent.Future<?> one : running) {
                one.get();
            }
        }
        catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            lines.add("  실패  영향 범위 계산 (core) 동시 " + CONCURRENT + ": 재다가 멈췄습니다.");
            return true;
        }
        catch (java.util.concurrent.ExecutionException e) {
            lines.add("  실패  영향 범위 계산 (core) 동시 " + CONCURRENT + ": " + e.getCause());
            return true;
        }
        finally {
            pool.shutdownNow();
        }
        double p95 = percentile95(micros) / 1000.0;
        long[] sorted = micros.stream().mapToLong(Long::longValue).sorted().toArray();
        lines.add(String.format("  %s  영향 범위 계산 (core) 동시 %d: p95 %.1f ms, 목표 %.1f ms (계산 %d번, 가운데 %.1f ms, 가장 큼 %.1f ms)",
                p95 < CONCURRENT_TARGET_MILLIS ? "목표 안" : "목표 넘음", CONCURRENT, p95, CONCURRENT_TARGET_MILLIS,
                sorted.length, median(micros) / 1000.0, sorted[sorted.length - 1] / 1000.0));
        return false;
    }

    /** 저장소의 기록(오래 걸린 질의의 실행 계획이 들어 있다)을 파일로 남긴다. */
    void keepSlowStatements(String databaseLogs) {
        try {
            Files.writeString(this.slowLog, databaseLogs, StandardCharsets.UTF_8);
        }
        catch (IOException e) {
            throw new UncheckedIOException("저장소의 기록을 남기지 못했습니다: " + this.slowLog, e);
        }
    }

    private static boolean get(Map<String, List<Long>> samples, List<String> lines, HttpProduct http, String what, String path) {
        Product.Reply reply = timed(samples, what, () -> http.get(path));
        if (reply.status() != 200) {
            lines.add("  실패  " + what + ": HTTP " + reply.status() + " " + reply.body());
            return true;
        }
        return false;
    }

    private static <T> T timed(Map<String, List<Long>> samples, String what, Supplier<T> work) {
        long started = System.nanoTime();
        T result = work.get();
        samples.computeIfAbsent(what, key -> new ArrayList<>()).add((System.nanoTime() - started) / 1_000);
        return result;
    }

    /** 가운데 값과 가장 큰 값 (마이크로초로 재어 밀리초로 적는다). 잰 횟수가 짝수이면 가운데 둘 가운데 큰 쪽을 적는다. */
    private static String summary(String what, List<Long> micros) {
        long[] sorted = micros.stream().mapToLong(Long::longValue).sorted().toArray();
        return String.format("  %-42s 가운데 %8.1f ms   가장 큼 %8.1f ms   (%d번)", what, median(micros) / 1000.0,
                sorted[sorted.length - 1] / 1000.0, sorted.length);
    }

    /** 가운데 값 (마이크로초). 잰 횟수가 짝수이면 가운데 둘 가운데 큰 쪽이다. */
    private static long median(List<Long> micros) {
        long[] sorted = micros.stream().mapToLong(Long::longValue).sorted().toArray();
        return sorted[sorted.length / 2];
    }

    /** 테이블의 크기와, 시간을 많이 쓴 질의. 이 실행이 띄운 저장소의 통계만 읽는다. */
    private boolean storage(List<String> lines, String jdbcUrl, String user, String password) {
        try (Connection connection = DriverManager.getConnection(jdbcUrl, user, password);
                Statement statement = connection.createStatement()) {
            try (ResultSet size = statement.executeQuery("select pg_database_size(current_database())")) {
                size.next();
                lines.add(String.format("── 저장소의 크기: %.1f MB ──", size.getLong(1) / 1_048_576.0));
            }
            // 행의 수는 저장소의 통계에서 읽는다 (어림값이다). 통계를 먼저 새로 고친다: 재기가 모두 끝난 뒤다.
            statement.execute("analyze");
            try (ResultSet tables = statement.executeQuery("""
                    select c.relname, c.reltuples::bigint, pg_total_relation_size(c.oid), pg_indexes_size(c.oid)
                    from pg_class c join pg_namespace n on n.oid = c.relnamespace
                    where c.relkind = 'r' and n.nspname = 'public' order by 3 desc, 1 limit 8""")) {
                while (tables.next()) {
                    lines.add(String.format("  %-28s 행 약 %,10d   크기 %8.1f MB (그 가운데 색인 %.1f MB)", tables.getString(1),
                            tables.getLong(2), tables.getLong(3) / 1_048_576.0, tables.getLong(4) / 1_048_576.0));
                }
            }
            statement.execute("create extension if not exists pg_stat_statements");
            lines.add("── 시간을 많이 쓴 질의 (넣기부터 재기까지 모두. 오래 걸린 질의의 실행 계획: " + this.slowLog.getFileName() + ") ──");
            try (ResultSet top = statement.executeQuery("""
                    select calls, total_exec_time, mean_exec_time, max_exec_time, rows, query
                    from pg_stat_statements
                    where query not ilike '%pg_stat%' and query not ilike 'create %' and query not ilike 'analyze%'
                    order by total_exec_time desc, query limit 25""")) {
                while (top.next()) {
                    String query = top.getString(6).replaceAll("\\s+", " ").strip();
                    lines.add(String.format("  모두 %9.0f ms   %,9d번   평균 %8.2f ms   가장 큼 %8.1f ms   행 %,d", top.getDouble(2),
                            top.getLong(1), top.getDouble(3), top.getDouble(4), top.getLong(5)));
                    lines.add("      " + (query.length() > 230 ? query.substring(0, 230) + " …" : query));
                }
            }
            return false;
        }
        catch (SQLException e) {
            lines.add("  실패  저장소의 통계를 읽지 못했습니다: " + e.getMessage());
            return true;
        }
    }

    @Override
    public String toString() {
        return "LargeMeasure" + Arrays.asList(this.spec, this.rounds, this.slowLog);
    }
}
