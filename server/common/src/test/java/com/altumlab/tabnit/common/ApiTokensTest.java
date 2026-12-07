package com.altumlab.tabnit.common;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Instant;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * E-30 (common 쪽): 밖의 시스템이 쓰는 토큰 (D5 7절 api_token, D7 9절 "밖의 시스템이 쓰는 토큰", D2 AD-488).
 *
 * <p>토큰의 값은 해시로만 저장한다. 토큰은 역할이 아니라 권한의 이름을 직접 갖는다. 현재 시각을 읽지 않는다: 지금이
 * 언제인지와 토큰의 값은 밖에서 받는다. 이름과 값은 모두 시험용으로 지어낸 것이다.
 */
class ApiTokensTest {

    private static final Instant T0 = Instant.parse("2026-06-01T09:00:00Z");

    /** 시험용으로 지어낸 토큰의 값. 실제 토큰이 아니다. */
    private static final String SECRET = "tbn_지어낸-시험용-토큰-값-0000000000000000000000001";

    private final JdbcTemplate jdbc = new JdbcTemplate(CommonTestDatabase.dataSource());

    private final ApiTokens tokens = new ApiTokens(CommonTestDatabase.dataSource());

    private static String secret(String tail) {
        return "tbn_지어낸-시험용-토큰-값-00000000000000000000-" + tail;
    }

    // ── 만들기 ───────────────────────────────────────────────────

    @Test
    void 토큰을_만들면_값은_해시로만_저장되고_그_값으로_확인된다() {
        ApiToken issued = tokens.issue("t-basic", SECRET, Set.of(Permission.READ), "t-admin", T0, null);

        assertThat(issued.name()).isEqualTo("t-basic");
        assertThat(issued.permissions()).containsExactly(Permission.READ);
        assertThat(issued.createdBy()).isEqualTo("t-admin");
        assertThat(issued.createdAt()).isEqualTo(T0);
        assertThat(issued.expiresAt()).isNull();
        assertThat(issued.revokedAt()).isNull();
        String stored = jdbc.queryForObject("select token_hash from api_token where name = ?", String.class, "t-basic");
        assertThat(stored).doesNotContain(SECRET).hasSize(64);
        assertThat(tokens.authenticate(SECRET, T0.plusSeconds(60))).contains(issued);
        assertThat(tokens.find("t-basic")).contains(issued);
        // 값이 한 글자라도 다르면 확인되지 않는다. 빈 값과 없는 값도 그렇다.
        assertThat(tokens.authenticate(SECRET + "x", T0)).isEmpty();
        assertThat(tokens.authenticate("", T0)).isEmpty();
        assertThat(tokens.authenticate(null, T0)).isEmpty();
        // 이름으로는 확인되지 않는다.
        assertThat(tokens.authenticate("t-basic", T0)).isEmpty();
    }

    @Test
    void 권한은_여럿을_줄_수_있고_선언한_차례로_돌려준다() {
        ApiToken issued = tokens.issue("t-many", secret("many"),
                Set.of(Permission.AUDIT_READ, Permission.EDITION_WRITE, Permission.READ), null, T0, null);

        assertThat(issued.permissions()).containsExactly(Permission.READ, Permission.EDITION_WRITE, Permission.AUDIT_READ);
        assertThat(issued.createdBy()).isNull();
        assertThat(tokens.authenticate(secret("many"), T0).orElseThrow().permissions())
            .containsExactly(Permission.READ, Permission.EDITION_WRITE, Permission.AUDIT_READ);
    }

    @Test
    void 줄_수_있는_권한은_사용자_관리와_시스템을_뺀_일곱이다() {
        assertThat(ApiTokens.GRANTABLE).containsExactly(Permission.READ, Permission.EDITION_WRITE, Permission.ACTION_DECIDE,
                Permission.PACK_MANAGE, Permission.CHANGE_MANAGE, Permission.AUDIT_READ, Permission.SENSITIVE_READ);
        for (Permission refused : List.of(Permission.USER_MANAGE, Permission.SYSTEM)) {
            assertThatThrownBy(() -> tokens.issue("t-refused", secret("refused"), EnumSet.of(Permission.READ, refused), null,
                    T0, null))
                .isInstanceOf(ApiTokenRejectedException.class)
                .hasMessageContaining(refused.name());
        }
        assertThat(tokens.find("t-refused")).isEmpty();
    }

    @Test
    void 권한이_비었거나_이름이나_값이_규칙에_맞지_않으면_만들지_않는다() {
        assertThatThrownBy(() -> tokens.issue("t-empty", secret("empty"), Set.of(), null, T0, null))
            .isInstanceOf(ApiTokenRejectedException.class);
        for (String name : List.of("", "ab", "T-upper", "t 빈칸", "token:x", "-t", "t".repeat(51))) {
            assertThatThrownBy(() -> tokens.issue(name, secret("name"), Set.of(Permission.READ), null, T0, null))
                .as(name)
                .isInstanceOf(ApiTokenRejectedException.class);
        }
        // 짧은 값은 받지 않는다. 문구에 값을 담지 않는다.
        assertThatThrownBy(() -> tokens.issue("t-short", "짧은-값", Set.of(Permission.READ), null, T0, null))
            .isInstanceOf(ApiTokenRejectedException.class)
            .hasMessageNotContaining("짧은-값");
        assertThat(tokens.find("t-empty")).isEmpty();
        assertThat(tokens.find("t-short")).isEmpty();
        assertThat(jdbc.queryForObject("select count(*) from api_token_permission where name in ('t-empty', 't-short')",
                Integer.class))
            .isZero();
    }

    @Test
    void 이미_있는_이름으로는_만들지_않는다_폐기한_이름도_다시_쓰지_않는다() {
        tokens.issue("t-dup", secret("dup-1"), Set.of(Permission.READ), null, T0, null);

        assertThatThrownBy(() -> tokens.issue("t-dup", secret("dup-2"), Set.of(Permission.READ), null, T0, null))
            .isInstanceOf(ApiTokenRejectedException.class)
            .hasMessageContaining("t-dup");
        tokens.revoke("t-dup", T0.plusSeconds(10));
        assertThatThrownBy(() -> tokens.issue("t-dup", secret("dup-3"), Set.of(Permission.READ), null, T0, null))
            .isInstanceOf(ApiTokenRejectedException.class);
        assertThat(tokens.authenticate(secret("dup-2"), T0)).isEmpty();
        assertThat(tokens.authenticate(secret("dup-3"), T0)).isEmpty();
    }

    @Test
    void 같은_값으로_토큰을_둘_만들지_않는다() {
        tokens.issue("t-same-1", secret("same"), Set.of(Permission.READ), null, T0, null);

        assertThatThrownBy(() -> tokens.issue("t-same-2", secret("same"), Set.of(Permission.READ), null, T0, null))
            .isInstanceOf(ApiTokenRejectedException.class)
            .hasMessageNotContaining(secret("same"));
        assertThat(tokens.find("t-same-2")).isEmpty();
    }

    // ── 만료와 폐기 ─────────────────────────────────────────────

    @Test
    void 만료일이_있으면_그_때부터_확인되지_않는다_만료의_때는_제외다() {
        Instant expires = T0.plusSeconds(3600);
        ApiToken issued = tokens.issue("t-expiring", secret("expiring"), Set.of(Permission.READ), null, T0, expires);

        assertThat(issued.expiresAt()).isEqualTo(expires);
        assertThat(tokens.authenticate(secret("expiring"), expires.minusNanos(1_000))).isPresent();
        assertThat(tokens.authenticate(secret("expiring"), expires)).isEmpty();
        assertThat(tokens.authenticate(secret("expiring"), expires.plusSeconds(1))).isEmpty();
        // 만든 때보다 뒤가 아닌 만료일은 받지 않는다.
        assertThatThrownBy(() -> tokens.issue("t-expired", secret("expired"), Set.of(Permission.READ), null, T0, T0))
            .isInstanceOf(ApiTokenRejectedException.class);
        assertThat(tokens.find("t-expired")).isEmpty();
    }

    @Test
    void 폐기하면_바로_확인되지_않고_다시_폐기해도_처음_폐기한_때가_남는다() {
        tokens.issue("t-revoked", secret("revoked"), Set.of(Permission.READ), null, T0, null);
        Instant revoked = T0.plusSeconds(100);

        assertThat(tokens.revoke("t-revoked", revoked)).isTrue();

        assertThat(tokens.authenticate(secret("revoked"), revoked)).isEmpty();
        assertThat(tokens.authenticate(secret("revoked"), revoked.plusSeconds(1))).isEmpty();
        assertThat(tokens.find("t-revoked").orElseThrow().revokedAt()).isEqualTo(revoked);
        // 이미 폐기한 것은 바뀌지 않는다. 없는 이름도 그렇다.
        assertThat(tokens.revoke("t-revoked", revoked.plusSeconds(50))).isFalse();
        assertThat(tokens.find("t-revoked").orElseThrow().revokedAt()).isEqualTo(revoked);
        assertThat(tokens.revoke("t-없는-토큰", revoked)).isFalse();
        // 줄은 지우지 않는다.
        assertThat(jdbc.queryForObject("select count(*) from api_token where name = 't-revoked'", Integer.class)).isEqualTo(1);
    }

    // ── 목록 ─────────────────────────────────────────────────────

    @Test
    void 목록은_이름의_글자_코드_순이고_두_번_읽은_결과가_같다() {
        tokens.issue("t-list-b", secret("list-b"), Set.of(Permission.READ, Permission.PACK_MANAGE), null, T0, null);
        tokens.issue("t-list-a", secret("list-a"), Set.of(Permission.READ), "t-admin", T0, T0.plusSeconds(60));
        tokens.issue("t-list-0", secret("list-0"), Set.of(Permission.READ), null, T0, null);

        List<ApiToken> first = tokens.list();
        List<ApiToken> second = tokens.list();

        assertThat(first).isEqualTo(second);
        List<String> names = first.stream().map(ApiToken::name).filter(name -> name.startsWith("t-list-")).toList();
        assertThat(names).containsExactly("t-list-0", "t-list-a", "t-list-b");
        assertThat(first.stream().filter(one -> one.name().equals("t-list-b")).findFirst().orElseThrow().permissions())
            .containsExactly(Permission.READ, Permission.PACK_MANAGE);
    }
}
