package com.altumlab.tabnit.api;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.time.Instant;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import org.springframework.stereotype.Component;

/**
 * 견준 결과를 잠시 기억하는 곳 (D2 AD-641, 카드 N-19). AI 도우미가 "이 견준 결과"를 읽으려고 둔다.
 *
 * <p><b>데이터베이스에 넣지 않는다</b>: 앱의 메모리에만 있고 앱을 다시 띄우면 사라진다. 사람마다 마지막에 견준 것 하나이고,
 * {@link #KEPT} 이 지나면 읽지 못한다. 올린 규격의 파일은 두지 않는다: 판정과 바뀐 것과 영향의 목록만이다. 견준 사람만 읽는다.
 * 시각은 밖에서 받는다.
 */
@Component
class ApiContractComparisons {

    /** 기억하는 동안. 시작은 포함, 끝은 제외다. */
    static final Duration KEPT = Duration.ofMinutes(30);

    private record Kept(ApiContractController.Comparison comparison, Instant at) {
    }

    /** 로그인 이름마다 마지막에 견준 것. */
    private final Map<String, Kept> byLogin = new LinkedHashMap<>();

    /**
     * 견준 결과를 둔다. 그 사람의 앞의 것은 버린다.
     *
     * @return 그 결과의 번호. 같은 사람의 같은 결과에는 같은 번호다 (결과의 지문이다: 난수가 아니다)
     */
    synchronized String keep(String loginId, ApiContractController.Comparison comparison, Instant now) {
        this.byLogin.values().removeIf(kept -> expired(kept, now));
        String id = id(loginId, comparison);
        this.byLogin.put(loginId, new Kept(numbered(comparison, id), now));
        return id;
    }

    /** 그 사람이 견준 그 번호의 결과. 남의 것, 없는 것, 지난 것은 없다 (지난 것은 지운다). */
    synchronized Optional<ApiContractController.Comparison> find(String loginId, String id, Instant now) {
        Kept kept = loginId == null ? null : this.byLogin.get(loginId);
        if (kept == null) {
            return Optional.empty();
        }
        if (expired(kept, now)) {
            this.byLogin.remove(loginId);
            return Optional.empty();
        }
        return kept.comparison().comparisonId().equals(id) ? Optional.of(kept.comparison()) : Optional.empty();
    }

    /** 기억하고 있는 것의 수 (시험이 본다). */
    synchronized int size() {
        return this.byLogin.size();
    }

    private static boolean expired(Kept kept, Instant now) {
        return !now.isBefore(kept.at().plus(KEPT));
    }

    private static ApiContractController.Comparison numbered(ApiContractController.Comparison c, String id) {
        return new ApiContractController.Comparison(id, c.verdict(), c.comparedWith(), c.beforeVersion(), c.afterVersion(), c.changeCount(),
                c.breakingCount(), c.changes(), c.screens(), c.packs());
    }

    /** 사람과 결과의 지문 (SHA-256 의 앞 32 글자). 번호를 뺀 결과의 글로 만든다. */
    private static String id(String loginId, ApiContractController.Comparison comparison) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            digest.update(loginId.getBytes(StandardCharsets.UTF_8));
            digest.update((byte) 0);
            digest.update(numbered(comparison, null).toString().getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest.digest()).substring(0, 32);
        }
        catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 을 쓸 수 없습니다.", e);
        }
    }
}
