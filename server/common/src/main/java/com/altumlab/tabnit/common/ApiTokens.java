package com.altumlab.tabnit.common;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.Collection;
import java.util.Collections;
import java.util.EnumSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;
import javax.sql.DataSource;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 밖의 시스템이 쓰는 토큰 (D5 7절 api_token, D7 9절 "밖의 시스템이 쓰는 토큰", D2 AD-488).
 *
 * <p>토큰은 사람의 세션이 아닌 길이다. 역할이 아니라 권한의 이름을 직접 갖는다. 값은 해시(SHA-256)로만 저장한다: 값이
 * 길고 무작위이므로 비밀번호처럼 느린 해시를 쓰지 않는다. 값과 그 해시를 예외의 문구나 기록에 담지 않는다.
 *
 * <p>현재 시각을 읽지 않고 값을 스스로 만들지 않는다: 지금이 언제인지와 토큰의 값은 밖에서 받는다. HTTP 는 이 클래스가
 * 모른다 (api 가 맡는다). 토큰은 지우지 않는다: 폐기한 때를 넣는다.
 */
public class ApiTokens {

    /**
     * 토큰에 줄 수 있는 권한. 사용자 관리와 시스템은 주지 않는다: 토큰으로 사용자나 다른 토큰을 만들지 못한다.
     * 하나씩 밝혀 적는다: 권한이 새로 생겨도 토큰에 저절로 열리지 않는다 (스키마의 제약과 같아야 한다).
     */
    public static final Set<Permission> GRANTABLE = Collections.unmodifiableSet(EnumSet.of(Permission.READ,
            Permission.EDITION_WRITE, Permission.ACTION_DECIDE, Permission.PACK_MANAGE, Permission.CHANGE_MANAGE,
            Permission.AUDIT_READ, Permission.SENSITIVE_READ));

    /** 만료일로 받는 가장 늦은 때. 저장소가 담지 못하는 먼 해의 때를 받지 않는다. */
    public static final Instant MAX_EXPIRES_AT = Instant.parse("9999-12-31T23:59:59Z");

    /** 이름: 사용자의 아이디와 같은 규칙이다. 영어 소문자나 숫자로 시작하고 영어 소문자, 숫자, 점, 밑줄, 붙임표만. 3자에서 50자. */
    private static final Pattern NAME = Pattern.compile("[a-z0-9][a-z0-9._-]{2,49}");

    /** 값의 가장 짧은 길이 (글자의 수). 무작위 256비트를 적으면 이보다 길다. */
    static final int MIN_SECRET_LENGTH = 32;

    /** 값의 가장 긴 길이 (글자의 수). 머리글로 오는 값을 끝없이 해시하지 않는다. */
    static final int MAX_SECRET_LENGTH = 512;

    private static final String COLUMNS = "name, created_at, created_by, expires_at, revoked_at,"
            + " (select string_agg(p.permission, ',' order by p.permission) from api_token_permission p"
            + " where p.name = api_token.name) as permissions";

    private static final RowMapper<ApiToken> ROW = ApiTokens::row;

    private final JdbcTemplate jdbc;

    private final TransactionTemplate transaction;

    public ApiTokens(DataSource dataSource) {
        Objects.requireNonNull(dataSource, "데이터 원본은 반드시 있어야 합니다");
        this.jdbc = new JdbcTemplate(dataSource);
        this.transaction = new TransactionTemplate(new DataSourceTransactionManager(dataSource));
    }

    /**
     * 토큰을 만든다.
     *
     * @param secret 토큰의 값. 부르는 쪽이 무작위로 만들어 넘긴다. 32자에서 512자. 해시로만 저장한다
     * @param permissions 줄 권한. 하나 이상이고 {@link #GRANTABLE} 안의 것이어야 한다
     * @param createdBy 만든 사람의 아이디. 서버의 명령으로 만들면 null
     * @param createdAt 만든 때. 밖에서 받는다
     * @param expiresAt 만료일. 만든 때보다 뒤여야 한다. 없으면 null
     * @throws ApiTokenRejectedException 이름, 값, 권한, 만료일이 규칙에 맞지 않거나 이미 있는 이름일 때
     */
    public ApiToken issue(String name, String secret, Collection<Permission> permissions, String createdBy, Instant createdAt,
            Instant expiresAt) {
        Objects.requireNonNull(name, "이름은 반드시 있어야 합니다");
        Objects.requireNonNull(secret, "토큰의 값은 반드시 있어야 합니다");
        Objects.requireNonNull(permissions, "권한은 반드시 있어야 합니다");
        Objects.requireNonNull(createdAt, "만든 때는 반드시 있어야 합니다");
        if (!NAME.matcher(name).matches()) {
            throw new ApiTokenRejectedException("토큰의 이름을 쓸 수 없습니다. 영어 소문자나 숫자로 시작하고 영어 소문자, 숫자, 점(.), 밑줄(_),"
                    + " 붙임표(-)만 써서 3자에서 50자로 정하세요.");
        }
        if (permissions.isEmpty()) {
            throw new ApiTokenRejectedException("토큰에 줄 권한이 없습니다. 권한을 하나 이상 정하세요.");
        }
        Set<Permission> granted = Collections.unmodifiableSet(EnumSet.copyOf(permissions));
        for (Permission permission : granted) {
            if (!GRANTABLE.contains(permission)) {
                throw new ApiTokenRejectedException("토큰에 줄 수 없는 권한입니다: " + permission.name()
                        + ". 사용자 관리와 시스템은 토큰에 주지 않습니다. 그 권한을 빼고 다시 시도하세요.");
            }
        }
        int length = secret.codePointCount(0, secret.length());
        if (length < MIN_SECRET_LENGTH || length > MAX_SECRET_LENGTH || secret.indexOf('\0') >= 0) {
            throw new ApiTokenRejectedException("토큰의 값을 쓸 수 없습니다. " + MIN_SECRET_LENGTH + "자에서 " + MAX_SECRET_LENGTH
                    + "자의 무작위 값이어야 합니다.");
        }
        if (expiresAt != null && expiresAt.isAfter(MAX_EXPIRES_AT)) {
            throw new ApiTokenRejectedException("만료일이 너무 멉니다. 9999년까지의 때로 정하거나 만료일을 비우세요.");
        }
        Instant created = createdAt.truncatedTo(ChronoUnit.MICROS);
        Instant expires = expiresAt == null ? null : expiresAt.truncatedTo(ChronoUnit.MICROS);
        if (expires != null && !expires.isAfter(created)) {
            throw new ApiTokenRejectedException("만료일이 만든 때보다 뒤가 아닙니다. 앞으로의 때로 정하거나 만료일을 비우세요.");
        }
        String hash = hash(secret);
        try {
            // 토큰과 그 권한을 함께 넣는다: 권한이 없는 토큰이 남지 않는다.
            this.transaction.executeWithoutResult(status -> {
                this.jdbc.update("""
                        insert into api_token (name, token_hash, created_at, created_by, expires_at, revoked_at)
                        values (?, ?, ?, ?, ?, null)
                        """, name, hash, utc(created), createdBy, expires == null ? null : utc(expires));
                for (Permission permission : granted) {
                    this.jdbc.update("insert into api_token_permission (name, permission) values (?, ?)", name,
                            permission.name());
                }
            });
        }
        catch (DuplicateKeyException e) {
            if (find(name).isPresent()) {
                throw new ApiTokenRejectedException("이름 " + name + " 의 토큰이 이미 있습니다. 폐기한 토큰의 이름도 다시 쓰지 않습니다."
                        + " 다른 이름으로 정하세요.");
            }
            throw new ApiTokenRejectedException("그 값으로는 토큰을 만들 수 없습니다. 값을 새로 만들어 다시 시도하세요.");
        }
        return new ApiToken(name, granted, created, createdBy, expires, null);
    }

    /**
     * 값이 맞는 토큰을 돌려준다. 그 때에 쓸 수 있는 것만: 폐기했거나 만료된 것은 없는 것으로 답한다.
     *
     * @param secret 요청이 실어 온 값. 없거나 비었으면 없는 것으로 답한다
     * @param now 지금. 밖에서 받는다
     */
    public Optional<ApiToken> authenticate(String secret, Instant now) {
        Objects.requireNonNull(now, "지금이 언제인지는 반드시 있어야 합니다");
        if (secret == null || secret.isEmpty() || secret.length() > MAX_SECRET_LENGTH * 2 || secret.indexOf('\0') >= 0) {
            return Optional.empty();
        }
        // 해시가 같은 줄을 찾는다. 값이 길고 무작위이므로 해시로 찾아도 값을 한 글자씩 알아낼 수 없다.
        List<ApiToken> found = this.jdbc.query("select " + COLUMNS + " from api_token where token_hash = ?", ROW,
                hash(secret));
        return found.stream().filter(token -> token.usableAt(now)).findFirst();
    }

    /** 그 이름의 토큰. 폐기했거나 만료된 것도 준다. */
    public Optional<ApiToken> find(String name) {
        Objects.requireNonNull(name, "이름은 반드시 있어야 합니다");
        if (name.indexOf('\0') >= 0) {
            return Optional.empty();
        }
        return this.jdbc.query("select " + COLUMNS + " from api_token where name = ?", ROW, name).stream().findFirst();
    }

    /** 모든 토큰. 이름의 글자 코드 순이다. 폐기했거나 만료된 것도 있다. */
    public List<ApiToken> list() {
        return this.jdbc.query("select " + COLUMNS + " from api_token order by name", ROW);
    }

    /**
     * 토큰을 폐기한다. 그때부터 쓰지 못한다. 줄은 지우지 않는다.
     *
     * @param revokedAt 폐기한 때. 밖에서 받는다
     * @return 이 부름으로 폐기했으면 참. 이미 폐기했거나 없는 이름이면 거짓 (처음 폐기한 때가 남는다)
     */
    public boolean revoke(String name, Instant revokedAt) {
        Objects.requireNonNull(name, "이름은 반드시 있어야 합니다");
        Objects.requireNonNull(revokedAt, "폐기한 때는 반드시 있어야 합니다");
        if (name.indexOf('\0') >= 0) {
            return false;
        }
        return this.jdbc.update("update api_token set revoked_at = ? where name = ? and revoked_at is null",
                utc(revokedAt.truncatedTo(ChronoUnit.MICROS)), name) == 1;
    }

    private static ApiToken row(ResultSet row, int index) throws SQLException {
        EnumSet<Permission> permissions = EnumSet.noneOf(Permission.class);
        String names = row.getString("permissions");
        if (names != null) {
            for (String name : names.split(",")) {
                permissions.add(Permission.valueOf(name));
            }
        }
        // 토큰에 줄 수 없는 권한 (사용자 관리, 시스템)은 저장소에 적혀 있어도 주지 않는다: 손댄 백업을 복원해 토큰의 줄에
        // 그 권한을 적은 것이 통하지 않게 한다.
        permissions.retainAll(GRANTABLE);
        return new ApiToken(row.getString("name"), Collections.unmodifiableSet(permissions),
                row.getObject("created_at", OffsetDateTime.class).toInstant(), row.getString("created_by"),
                instant(row.getObject("expires_at", OffsetDateTime.class)),
                instant(row.getObject("revoked_at", OffsetDateTime.class)));
    }

    private static Instant instant(OffsetDateTime time) {
        return time == null ? null : time.toInstant();
    }

    private static OffsetDateTime utc(Instant instant) {
        return OffsetDateTime.ofInstant(instant, ZoneOffset.UTC);
    }

    /** 값의 SHA-256 해시를 16진수 64자로. */
    private static String hash(String secret) {
        try {
            return HexFormat.of()
                .formatHex(MessageDigest.getInstance("SHA-256").digest(secret.getBytes(StandardCharsets.UTF_8)));
        }
        catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("이 서버에 SHA-256 이 없습니다. Java 의 설치를 확인하세요.", e);
        }
    }
}
