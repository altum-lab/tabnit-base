package com.altumlab.tabnit.common;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import javax.sql.DataSource;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

/**
 * 카드 E-27 수용 기준: 감사 기록의 줄마다 앞 줄의 해시를 이은 값이 있다. 검증하면 깨진 곳이 어느 줄인지 알린다.
 * 데이터베이스에서 한 줄을 고치면 검증이 실패한다 (D5 7절, D2 AD-445).
 *
 * <p>줄을 고치고 지우는 시험이라 시험마다 빈 저장소를 따로 띄운다: 다른 시험의 감사 기록을 깨지 않는다.
 * 아이디와 값은 모두 지어낸 것이다.
 */
class AuditChainTest {

    private static final String MIGRATIONS = "filesystem:../api/src/main/resources/db/migration";

    private static final Instant AT = Instant.parse("2026-07-01T01:02:03.123456Z");

    private static final String GENESIS = "0".repeat(64);

    // ── 잇기 ────────────────────────────────────────────────────

    @Test
    void 줄마다_앞_줄의_해시를_잇고_검증하면_모두_맞다() {
        DataSource dataSource = fresh(null);
        AuditLog audit = new AuditLog(dataSource);
        JdbcTemplate jdbc = new JdbcTemplate(dataSource);
        // 빈 저장소도 검증된다.
        AuditChainCheck empty = audit.verify();
        assertThat(empty.intact()).isTrue();
        assertThat(empty.checkedCount()).isZero();
        assertThat(empty.lastId()).isNull();
        assertThat(empty.lastHash()).isNull();

        long first = audit.record(entry("가", "getRelationsAsOf", AuditOutcome.STARTED, null, null));
        long second = audit.record(entry("가", "getRelationsAsOf", AuditOutcome.SUCCESS, 200, first));
        long third = audit.record(entry(null, "login", AuditOutcome.DENIED, 401, null));

        List<Map<String, Object>> rows = jdbc.queryForList("select id, prev_hash, hash from audit_log order by id");
        assertThat(rows).extracting(row -> row.get("id")).containsExactly(first, second, third);
        // 첫 줄은 정해 둔 처음 값에서 시작하고, 그 뒤로는 앞 줄의 해시를 잇는다.
        assertThat(rows.get(0).get("prev_hash")).isEqualTo(GENESIS);
        assertThat(rows.get(1).get("prev_hash")).isEqualTo(rows.get(0).get("hash"));
        assertThat(rows.get(2).get("prev_hash")).isEqualTo(rows.get(1).get("hash"));
        assertThat(rows).allSatisfy(row -> assertThat((String) row.get("hash")).matches("[0-9a-f]{64}"));
        assertThat(rows).extracting(row -> row.get("hash")).doesNotHaveDuplicates();

        AuditChainCheck check = audit.verify();
        assertThat(check.intact()).isTrue();
        assertThat(check.checkedCount()).isEqualTo(3);
        assertThat(check.brokenId()).isNull();
        assertThat(check.brokenReason()).isNull();
        // 마지막 줄의 번호와 해시를 준다: 밖에 적어 두면 끝의 줄을 지운 것도 알 수 있다.
        assertThat(check.lastId()).isEqualTo(third);
        assertThat(check.lastHash()).isEqualTo(rows.get(2).get("hash"));
        // 두 번 검증해도 같다.
        assertThat(audit.verify()).isEqualTo(check);
    }

    @Test
    void 여럿이_함께_적어도_한_줄로_이어진다() throws Exception {
        DataSource dataSource = fresh(null);
        AuditLog audit = new AuditLog(dataSource);
        int threads = 8;
        int each = 25;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        try {
            List<Future<?>> running = new ArrayList<>();
            for (int t = 0; t < threads; t++) {
                int who = t;
                running.add(pool.submit(() -> {
                    for (int i = 0; i < each; i++) {
                        audit.record(entry("사람-" + who, "listActions", AuditOutcome.SUCCESS, 200, null));
                    }
                }));
            }
            for (Future<?> one : running) {
                one.get();
            }
        }
        finally {
            pool.shutdownNow();
        }

        AuditChainCheck check = audit.verify();

        assertThat(check.intact()).isTrue();
        assertThat(check.checkedCount()).isEqualTo((long) threads * each);
        // 갈라진 곳이 없다: 같은 앞 줄을 가리키는 줄이 둘이 아니다.
        assertThat(new JdbcTemplate(dataSource).queryForObject("select count(distinct prev_hash) from audit_log", Long.class))
            .isEqualTo((long) threads * each);
    }

    @Test
    void 달력이_바뀐_때의_날짜가_기준_날짜여도_남긴_줄이_그대로_검증된다() {
        DataSource dataSource = fresh(null);
        AuditLog audit = new AuditLog(dataSource);
        // 1582-10-05 부터 14 까지는 옛 달력과 지금 달력 사이에 빈 날이다. 저장소와 자바가 다르게 읽으면 해시가 어긋난다.
        for (String date : List.of("1582-10-04", "1582-10-10", "1582-10-15", "0001-01-01", "9999-12-31")) {
            audit.record(new AuditEntry(AT, "가", "getRelationsAsOf", "entityId=x", LocalDate.parse(date),
                    AuditOutcome.SUCCESS, 200, null, null));
        }

        AuditChainCheck check = audit.verify();

        assertThat(check.intact()).isTrue();
        assertThat(check.checkedCount()).isEqualTo(5);
    }

    // ── 수용 기준: 고치면 어느 줄에서 깨졌는지 알린다 ───────────────────────────

    @Test
    void 한_줄의_내용을_고치면_그_줄에서_어긋났다고_알린다() {
        DataSource dataSource = fresh(null);
        AuditLog audit = new AuditLog(dataSource);
        JdbcTemplate jdbc = new JdbcTemplate(dataSource);
        List<Long> ids = new ArrayList<>();
        for (int i = 0; i < 6; i++) {
            ids.add(audit.record(entry("가", "decideAction", AuditOutcome.SUCCESS, 200, null)));
        }
        // 항목마다 하나씩 고쳐 본다: 어느 것을 고쳐도 잡는다.
        String[] changes = { "actor = '나'", "action = 'loadPack'", "target = 'packId=other'", "outcome = 'FAILED'",
                "http_status = 500", "detail = '고친 내용'", "as_of = date '2026-01-01'",
                "occurred_at = occurred_at + interval '1 microsecond'", "started_id = " + ids.get(0),
                // 마이크로초로 셀 수 없는 시각으로 고쳐도 오류로 끝나지 않고 그 줄을 알린다.
                "occurred_at = 'infinity'" };
        for (String change : changes) {
            long victim = ids.get(3);
            Map<String, Object> original = jdbc.queryForMap("select * from audit_log where id = ?", victim);
            tamper(jdbc, "update audit_log set " + change + " where id = " + victim);

            AuditChainCheck check = audit.verify();

            assertThat(check.intact()).as(change).isFalse();
            assertThat(check.brokenId()).as(change).isEqualTo(victim);
            assertThat(check.brokenReason()).as(change).isEqualTo(AuditChainBreak.CONTENT_MISMATCH);
            // 어긋난 줄의 앞까지는 확인됐다.
            assertThat(check.checkedCount()).as(change).isEqualTo(3);
            // 되돌리면 다시 맞다.
            tamper(jdbc, "update audit_log set actor = ?, action = ?, target = ?, outcome = ?, http_status = ?, detail = ?,"
                    + " as_of = ?, occurred_at = ?, started_id = ? where id = ?", original.get("actor"),
                    original.get("action"), original.get("target"), original.get("outcome"), original.get("http_status"),
                    original.get("detail"), original.get("as_of"), original.get("occurred_at"), original.get("started_id"),
                    victim);
            assertThat(audit.verify().intact()).as("되돌린 뒤 (%s)", change).isTrue();
        }
    }

    @Test
    void 해시를_고치거나_다시_계산해_넣거나_가운데_줄을_지우면_어긋난_줄을_알린다() {
        DataSource dataSource = fresh(null);
        AuditLog audit = new AuditLog(dataSource);
        JdbcTemplate jdbc = new JdbcTemplate(dataSource);
        List<Long> ids = new ArrayList<>();
        for (int i = 0; i < 5; i++) {
            ids.add(audit.record(entry("가", "submitEdition", AuditOutcome.SUCCESS, 200, null)));
        }
        String bogus = "f".repeat(64);

        // 줄의 해시를 고쳤다: 그 줄의 내용으로 다시 계산한 것과 다르다.
        String kept = jdbc.queryForObject("select hash from audit_log where id = ?", String.class, ids.get(1));
        tamper(jdbc, "update audit_log set hash = ? where id = ?", bogus, ids.get(1));
        AuditChainCheck rehashed = audit.verify();
        assertThat(rehashed.intact()).isFalse();
        assertThat(rehashed.brokenId()).isEqualTo(ids.get(1));
        assertThat(rehashed.brokenReason()).isEqualTo(AuditChainBreak.CONTENT_MISMATCH);
        tamper(jdbc, "update audit_log set hash = ? where id = ?", kept, ids.get(1));
        assertThat(audit.verify().intact()).isTrue();

        // 줄이 적어 둔 앞 줄의 해시를 고쳤다: 앞 줄과 이어지지 않는다.
        String keptPrevious = jdbc.queryForObject("select prev_hash from audit_log where id = ?", String.class, ids.get(1));
        tamper(jdbc, "update audit_log set prev_hash = ? where id = ?", bogus, ids.get(1));
        AuditChainCheck relinked = audit.verify();
        assertThat(relinked.brokenId()).isEqualTo(ids.get(1));
        assertThat(relinked.brokenReason()).isEqualTo(AuditChainBreak.PREVIOUS_MISMATCH);
        tamper(jdbc, "update audit_log set prev_hash = ? where id = ?", keptPrevious, ids.get(1));
        assertThat(audit.verify().intact()).isTrue();

        // 줄의 내용을 고치고 그 줄의 해시도 맞게 다시 계산해 넣었다: 그 줄은 맞아 보이지만 다음 줄이 이어지지 않는다.
        String recomputed = AuditChain.hash(keptPrevious, ids.get(1), AT, "다른 사람", "submitEdition",
                "packId=지어낸-pack; note=3:a;N;", LocalDate.parse("2026-06-30"), "SUCCESS", 200,
                "그 밖의 내용 'x' \uD83D\uDE00", null);
        tamper(jdbc, "update audit_log set actor = '다른 사람', hash = ? where id = ?", recomputed, ids.get(1));
        AuditChainCheck forged = audit.verify();
        assertThat(forged.intact()).isFalse();
        assertThat(forged.brokenId()).isEqualTo(ids.get(2));
        assertThat(forged.brokenReason()).isEqualTo(AuditChainBreak.PREVIOUS_MISMATCH);
        assertThat(forged.checkedCount()).isEqualTo(2);
        tamper(jdbc, "update audit_log set actor = '가', hash = ? where id = ?", kept, ids.get(1));
        assertThat(audit.verify().intact()).isTrue();

        // 가운데 줄을 지웠다: 그 다음 줄이 앞 줄과 이어지지 않는다.
        tamper(jdbc, "delete from audit_log where id = ?", ids.get(2));
        AuditChainCheck deleted = audit.verify();
        assertThat(deleted.intact()).isFalse();
        assertThat(deleted.brokenId()).isEqualTo(ids.get(3));
        assertThat(deleted.brokenReason()).isEqualTo(AuditChainBreak.PREVIOUS_MISMATCH);
        assertThat(deleted.checkedCount()).isEqualTo(2);
    }

    @Test
    void 맨_끝의_줄을_지운_것은_체인만으로는_모르고_적어_둔_마지막_해시와_견줘야_안다() {
        DataSource dataSource = fresh(null);
        AuditLog audit = new AuditLog(dataSource);
        JdbcTemplate jdbc = new JdbcTemplate(dataSource);
        audit.record(entry("가", "listPacks", AuditOutcome.SUCCESS, 200, null));
        long last = audit.record(entry("가", "listPacks", AuditOutcome.SUCCESS, 200, null));
        AuditChainCheck noted = audit.verify();

        tamper(jdbc, "delete from audit_log where id = ?", last);
        AuditChainCheck after = audit.verify();

        // 막지 못하는 것이다 (D2 AD-445). 남은 줄은 서로 이어져 있다.
        assertThat(after.intact()).isTrue();
        // 밖에 적어 둔 마지막 줄과 다르다는 것으로 안다.
        assertThat(after.lastId()).isNotEqualTo(noted.lastId());
        assertThat(after.lastHash()).isNotEqualTo(noted.lastHash());
    }

    @Test
    void 해시_없이는_줄을_넣을_수_없다() {
        DataSource dataSource = fresh(null);
        JdbcTemplate jdbc = new JdbcTemplate(dataSource);

        // 제품을 거치지 않고 데이터베이스에 직접 넣으려 해도 해시가 없으면 받지 않는다.
        assertThatThrownBy(() -> jdbc.update("insert into audit_log (occurred_at, action, outcome)"
                + " values (timestamptz '2026-07-01 00:00:00+00', 'listPacks', 'SUCCESS')"))
            .isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class);
        // 모양이 틀린 해시도 받지 않는다.
        assertThatThrownBy(() -> jdbc.update("insert into audit_log (occurred_at, action, outcome, prev_hash, hash)"
                + " values (timestamptz '2026-07-01 00:00:00+00', 'listPacks', 'SUCCESS', ?, 'abc')", GENESIS))
            .isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class);

        // 그럴듯한 해시를 지어내 끼워 넣으면 들어가지만 검증이 그 줄에서 잡는다.
        AuditLog audit = new AuditLog(dataSource);
        audit.record(entry("가", "listPacks", AuditOutcome.SUCCESS, 200, null));
        jdbc.update("insert into audit_log (occurred_at, action, outcome, prev_hash, hash)"
                + " values (timestamptz '2026-07-01 00:00:00+00', 'loadPack', 'SUCCESS', ?, ?)", "a".repeat(64), "b".repeat(64));
        long inserted = jdbc.queryForObject("select max(id) from audit_log", Long.class);

        AuditChainCheck check = audit.verify();

        assertThat(check.intact()).isFalse();
        assertThat(check.brokenId()).isEqualTo(inserted);
        assertThat(check.brokenReason()).isEqualTo(AuditChainBreak.PREVIOUS_MISMATCH);
    }

    // ── 옛 줄: 스키마를 올릴 때 이어 붙인다 ────────────────────────────────

    @Test
    void 이_버전_전에_적힌_줄도_스키마를_올리면_번호_순으로_이어지고_제품이_계산한_것과_같다() {
        // 체인이 생기기 전의 스키마까지만 올린다.
        Started started = start("23");
        JdbcTemplate jdbc = new JdbcTemplate(started.dataSource());
        // 옛 줄: 한글, 그림 글자, 작은따옴표와 구분 글자, 빈 값, 아주 긴 값, 이른 날짜, 시작의 줄을 가리키는 줄.
        jdbc.update("insert into audit_log (occurred_at, actor, action, target, as_of, outcome, http_status, detail, started_id)"
                + " values (timestamptz '2026-01-02 03:04:05.678901+09', '관리자-1', 'loadPack', 'packId=제조 안전', null,"
                + " 'STARTED', null, 'via=command', null)");
        long first = jdbc.queryForObject("select max(id) from audit_log", Long.class);
        jdbc.update("insert into audit_log (occurred_at, actor, action, target, as_of, outcome, http_status, detail, started_id)"
                + " values (timestamptz '2026-01-02 03:04:06+00', null, 'getRelationsAsOf', ?, date '0001-01-01',"
                + " 'SUCCESS', 200, ?, ?)", "entityId=p|유형|K-1; 3:a;N;", "값 'O''Brien' 😀 ; N; 12:", first);
        jdbc.update("insert into audit_log (occurred_at, actor, action, target, as_of, outcome, http_status, detail, started_id)"
                + " values (timestamptz '1969-12-31 23:59:59.999999+00', '가', 'login', '', date '9999-12-31', 'DENIED', 401,"
                + " ?, null)", "가".repeat(4000));
        jdbc.update("insert into audit_log (occurred_at, action, outcome) values (timestamptz '2026-03-01 00:00:00+00',"
                + " 'logout', 'FAILED')");
        jdbc.update("insert into audit_log (occurred_at, action, as_of, outcome) values (timestamptz '2026-03-01 00:00:01+00',"
                + " 'getRelationsAsOf', date '1582-10-10', 'SUCCESS')");

        // 이 버전의 스키마로 올린다.
        migrate(started, null);

        AuditLog audit = new AuditLog(started.dataSource());
        AuditChainCheck check = audit.verify();
        // 스키마 파일이 SQL 로 채운 해시가, 제품이 다시 계산한 것과 같다.
        assertThat(check.intact()).isTrue();
        assertThat(check.checkedCount()).isEqualTo(5);
        assertThat(jdbc.queryForObject("select prev_hash from audit_log order by id limit 1", String.class)).isEqualTo(GENESIS);
        // 그 뒤에 제품이 적는 줄이 옛 줄에 이어진다.
        long next = audit.record(entry("가", "listPacks", AuditOutcome.SUCCESS, 200, null));
        AuditChainCheck after = audit.verify();
        assertThat(after.intact()).isTrue();
        assertThat(after.checkedCount()).isEqualTo(6);
        assertThat(after.lastId()).isEqualTo(next);
        assertThat(jdbc.queryForObject("select prev_hash from audit_log where id = ?", String.class, next))
            .isEqualTo(check.lastHash());
        // 고치기와 지우기를 막는 장치는 올린 뒤에도 그대로 있다.
        assertThatThrownBy(() -> jdbc.update("update audit_log set detail = 'x' where id = ?", first))
            .hasMessageContaining("고치거나 지울 수 없습니다");
        assertThatThrownBy(() -> jdbc.update("delete from audit_log where id = ?", first))
            .hasMessageContaining("고치거나 지울 수 없습니다");
    }

    // ── 도우미 ────────────────────────────────────────────────────

    // ── 열쇠로 서명한 줄 (카드 E-39, D2 AD-575) ───────────────────────

    /** 지어낸 열쇠 둘. 시험에만 쓴다. */
    private static final byte[] KEY = "지어낸-감사-열쇠-0123456789-abcdefghij".getBytes(java.nio.charset.StandardCharsets.UTF_8);

    private static final byte[] OTHER_KEY = "다른-지어낸-열쇠-9876543210-zyxwvutsrq".getBytes(java.nio.charset.StandardCharsets.UTF_8);

    @Test
    void 열쇠가_있으면_새_줄을_서명하고_서명하지_않은_옛_줄에_이어_검증된다() {
        DataSource dataSource = fresh(null);
        AuditLog plain = new AuditLog(dataSource);
        AuditLog keyed = new AuditLog(dataSource, KEY);
        assertThat(plain.signs()).isFalse();
        assertThat(keyed.signs()).isTrue();
        // 열쇠를 넣기 전의 줄 둘 (서명하지 않은 줄), 넣은 뒤의 줄 셋.
        plain.record(entry("가", "listPacks", AuditOutcome.SUCCESS, 200, null));
        plain.record(entry("가", "listPacks", AuditOutcome.SUCCESS, 200, null));
        for (int i = 0; i < 3; i++) {
            keyed.record(entry("나", "submitEdition", AuditOutcome.SUCCESS, 200, null));
        }

        AuditChainCheck check = keyed.verify();

        assertThat(check.intact()).isTrue();
        assertThat(check.checkedCount()).isEqualTo(5);
        assertThat(check.signedCount()).isEqualTo(3);
        assertThat(check.lastSigned()).isTrue();
        long firstSigned = check.firstSignedId();
        assertThat(firstSigned).isEqualTo(check.lastId() - 2);
        assertThat(new JdbcTemplate(dataSource).queryForList("select hash_version from audit_log order by id", Integer.class))
            .containsExactly(1, 1, 2, 2, 2);
        // 같은 열쇠로 다른 저장소를 다루는 것도 서명한다.
        assertThat(keyed.on(dataSource).verify()).isEqualTo(check);
        // 서명하지 않은 줄만 있으면 마지막 줄은 서명한 줄이 아니다.
        AuditChainCheck unsigned = new AuditLog(fresh(null)).verify();
        assertThat(unsigned.signedCount()).isZero();
        assertThat(unsigned.lastSigned()).isFalse();
    }

    @Test
    void 줄을_고치고_열쇠_없는_해시를_처음부터_다시_계산해_넣어도_서명한_줄에서_걸린다() {
        DataSource dataSource = fresh(null);
        AuditLog keyed = new AuditLog(dataSource, KEY);
        JdbcTemplate jdbc = new JdbcTemplate(dataSource);
        new AuditLog(dataSource).record(entry("가", "listPacks", AuditOutcome.SUCCESS, 200, null));
        List<Long> ids = new ArrayList<>();
        for (int i = 0; i < 3; i++) {
            ids.add(keyed.record(entry("가", "submitEdition", AuditOutcome.SUCCESS, 200, null)));
        }
        assertThat(keyed.verify().intact()).isTrue();

        // 손댄 사람은 열쇠가 없다: 누가를 바꾸고 모든 줄의 해시를 열쇠 없는 법 (v1)으로 처음부터 다시 이어 넣는다.
        // 서명한 줄이라는 표시는 그대로 둔다.
        rehashWithoutKey(jdbc, "다른 사람");
        AuditChainCheck kept = keyed.verify();
        assertThat(kept.intact()).isFalse();
        assertThat(kept.brokenId()).isEqualTo(ids.get(0));
        assertThat(kept.brokenReason()).isEqualTo(AuditChainBreak.CONTENT_MISMATCH);
        assertThat(kept.checkedCount()).isEqualTo(1);

        // 표시까지 서명하지 않은 줄로 바꾸면 체인은 이어져 보인다: 서명한 줄이 하나도 없다는 것으로 안다 (복원이 이것을 본다).
        tamper(jdbc, "update audit_log set hash_version = 1");
        AuditChainCheck stripped = keyed.verify();
        assertThat(stripped.intact()).isTrue();
        assertThat(stripped.signedCount()).isZero();
        assertThat(stripped.lastSigned()).isFalse();
        assertThat(stripped.firstSignedId()).isNull();
        // 그 뒤에 앱이 줄을 이으면 서명한 첫 줄의 번호가 뒤로 밀린다: 밖에 적어 둔 번호와 견줘 안다.
        long appended = keyed.record(entry("가", "listPacks", AuditOutcome.SUCCESS, 200, null));
        assertThat(keyed.verify().firstSignedId()).isEqualTo(appended).isGreaterThan(ids.get(0));
    }

    @Test
    void 서명한_줄_뒤에_서명하지_않은_줄을_이으면_어긋난_줄로_알리고_열쇠_없이는_잇지_못한다() {
        DataSource dataSource = fresh(null);
        AuditLog keyed = new AuditLog(dataSource, KEY);
        AuditLog plain = new AuditLog(dataSource);
        JdbcTemplate jdbc = new JdbcTemplate(dataSource);
        long first = keyed.record(entry("가", "listPacks", AuditOutcome.SUCCESS, 200, null));
        long second = keyed.record(entry("가", "listPacks", AuditOutcome.SUCCESS, 200, null));

        // 열쇠를 잃은 설치는 줄을 남기지 못한다: 조용히 옛 법으로 돌아가지 않는다.
        assertThatThrownBy(() -> plain.record(entry("가", "listPacks", AuditOutcome.SUCCESS, 200, null)))
            .isInstanceOf(AuditLogException.class)
            .hasMessageContaining("TABNIT_AUDIT_KEY");
        assertThat(jdbc.queryForObject("select count(*) from audit_log", Long.class)).isEqualTo(2);
        // 열쇠 없이는 서명한 줄이 맞는지 볼 수 없다고 알린다.
        AuditChainCheck blind = plain.verify();
        assertThat(blind.intact()).isFalse();
        assertThat(blind.brokenId()).isEqualTo(first);
        assertThat(blind.brokenReason()).isEqualTo(AuditChainBreak.KEY_MISSING);
        // 다른 열쇠로는 맞지 않는다.
        AuditChainCheck wrong = new AuditLog(dataSource, OTHER_KEY).verify();
        assertThat(wrong.brokenId()).isEqualTo(first);
        assertThat(wrong.brokenReason()).isEqualTo(AuditChainBreak.CONTENT_MISMATCH);

        // 둘째 줄을 서명하지 않은 줄로 바꿔 넣었다 (해시도 열쇠 없는 법으로 맞췄다): 서명한 줄 뒤의 서명하지 않은 줄이다.
        String previous = jdbc.queryForObject("select hash from audit_log where id = ?", String.class, first);
        String forged = AuditChain.hash(previous, second, AT, "가", "listPacks", "packId=지어낸-pack; note=3:a;N;",
                LocalDate.parse("2026-06-30"), "SUCCESS", 200, "그 밖의 내용 'x' \uD83D\uDE00", null);
        tamper(jdbc, "update audit_log set hash = ?, hash_version = 1 where id = ?", forged, second);
        AuditChainCheck downgraded = keyed.verify();
        assertThat(downgraded.intact()).isFalse();
        assertThat(downgraded.brokenId()).isEqualTo(second);
        assertThat(downgraded.brokenReason()).isEqualTo(AuditChainBreak.UNSIGNED_AFTER_SIGNED);
        assertThat(downgraded.signedCount()).isEqualTo(1);
    }

    @Test
    void 너무_짧은_열쇠는_받지_않는다() {
        assertThatThrownBy(() -> new AuditLog(CommonTestDatabase.dataSource(), new byte[AuditLog.MIN_KEY_BYTES - 1]))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("열쇠");
    }

    /** 모든 줄의 누가를 바꾸고, 해시를 열쇠 없는 법으로 처음부터 다시 이어 넣는다. 서명의 표시는 그대로 둔다. */
    private static void rehashWithoutKey(JdbcTemplate jdbc, String actor) {
        String previous = GENESIS;
        for (Long id : jdbc.queryForList("select id from audit_log order by id", Long.class)) {
            String hash = AuditChain.hash(previous, id, AT, actor, jdbc.queryForObject(
                    "select action from audit_log where id = ?", String.class, id), "packId=지어낸-pack; note=3:a;N;",
                    LocalDate.parse("2026-06-30"), "SUCCESS", 200, "그 밖의 내용 'x' \uD83D\uDE00", null);
            tamper(jdbc, "update audit_log set actor = ?, prev_hash = ?, hash = ? where id = ?", actor, previous, hash, id);
            previous = hash;
        }
    }

    private static AuditEntry entry(String actor, String action, AuditOutcome outcome, Integer status, Long startedId) {
        return new AuditEntry(AT, actor, action, "packId=지어낸-pack; note=3:a;N;", LocalDate.parse("2026-06-30"), outcome,
                status, "그 밖의 내용 'x' 😀", startedId);
    }

    /** 고치기와 지우기를 막는 장치를 잠깐 끄고 줄을 바꾼다. 데이터베이스의 주인이 할 수 있는 일이다. */
    private static void tamper(JdbcTemplate jdbc, String sql, Object... arguments) {
        jdbc.execute("alter table audit_log disable trigger audit_log_no_update_delete");
        try {
            jdbc.update(sql, arguments);
        }
        finally {
            jdbc.execute("alter table audit_log enable trigger audit_log_no_update_delete");
        }
    }

    private record Started(String url, String user, String password, DataSource dataSource) {
    }

    /** 빈 저장소를 띄워 그 버전까지 올린다. target 이 null 이면 끝까지 올린다. */
    private static DataSource fresh(String target) {
        return start(target).dataSource();
    }

    private static Started start(String target) {
        PostgreSQLContainer container = new PostgreSQLContainer(com.altumlab.tabnit.common.testing.TestDatabaseImage.get());
        container.start();
        Started started = new Started(container.getJdbcUrl(), container.getUsername(), container.getPassword(),
                new DriverManagerDataSource(container.getJdbcUrl(), container.getUsername(), container.getPassword()));
        migrate(started, target);
        return started;
    }

    private static void migrate(Started started, String target) {
        var configuration = Flyway.configure().dataSource(started.url(), started.user(), started.password()).locations(MIGRATIONS);
        if (target != null) {
            configuration.target(target);
        }
        configuration.load().migrate();
    }
}
