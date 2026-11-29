package com.altumlab.tabnit.common;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;
import javax.sql.DataSource;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.security.crypto.factory.PasswordEncoderFactories;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 사용자 계정과 로그인의 판단 (D5 7절 app_user).
 *
 * <p>비밀번호는 해시로만 저장한다. 해시는 bcrypt 이고, 저장된 값의 앞에 방식의 이름을 함께 적는다: 뒤에 방식을 바꿔도
 * 옛 비밀번호가 그대로 확인된다 (D2 AD-264). 비밀번호와 그 해시를 예외의 문구나 기록에 담지 않는다.
 *
 * <p>잇달아 여러 번 틀리면 잠시 막는다 (D2 AD-265). 막힌 동안에는 맞는 비밀번호도 받지 않는다. 시간이 지나면 풀린다.
 *
 * <p>현재 시각을 읽지 않는다. 지금이 언제인지는 밖에서 받는다. 세션과 HTTP 는 이 클래스가 모른다 (api 가 맡는다).
 */
public class UserAccounts {

    /** 계정이 가진 역할을 이름의 글자 코드 순으로 쉼표로 이어 읽는 열. app_user 를 읽는 질의에 넣는다. */
    private static final String ROLES = "(select string_agg(r.role, ',' order by r.role) from app_user_role r"
            + " where r.login_id = app_user.login_id) as roles";

    /** 아이디: 영어 소문자나 숫자로 시작하고 영어 소문자, 숫자, 점, 밑줄, 붙임표만. 3자에서 50자. */
    private static final Pattern LOGIN_ID = Pattern.compile("[a-z0-9][a-z0-9._-]{2,49}");

    /** 비밀번호의 가장 짧은 길이. 글자(코드 포인트)의 수다. */
    static final int MIN_PASSWORD_LENGTH = 12;

    /** bcrypt 는 72바이트까지만 본다. 그보다 긴 비밀번호는 뒤가 버려지므로 받지 않는다. */
    static final int MAX_PASSWORD_BYTES = 72;

    private final JdbcTemplate jdbc;

    private final TransactionTemplate transaction;

    private final PasswordEncoder encoder;

    /** 없는 아이디일 때 견줄 해시. 계정이 있을 때와 같은 일을 해, 걸린 시간으로 계정이 있는지를 알 수 없게 한다. */
    private final String absentHash;

    private final int maxFailures;

    private final Duration lockDuration;

    /**
     * @param maxFailures 잇달아 이만큼 틀리면 막는다. 1 이상
     * @param lockDuration 막는 시간. 0 보다 길어야 한다
     */
    public UserAccounts(DataSource dataSource, int maxFailures, Duration lockDuration) {
        this(dataSource, maxFailures, lockDuration, PasswordEncoderFactories.createDelegatingPasswordEncoder());
    }

    /** 시험이 해시를 견주는 횟수를 세려고 쓴다. */
    UserAccounts(DataSource dataSource, int maxFailures, Duration lockDuration, PasswordEncoder encoder) {
        Objects.requireNonNull(encoder, "해시 방식은 반드시 있어야 합니다");
        Objects.requireNonNull(dataSource, "데이터 원본은 반드시 있어야 합니다");
        Objects.requireNonNull(lockDuration, "막는 시간은 반드시 있어야 합니다");
        if (maxFailures < 1) {
            throw new IllegalArgumentException("막기까지 틀려도 되는 횟수는 1 이상입니다: " + maxFailures + ". 설정을 확인하세요.");
        }
        if (lockDuration.isZero() || lockDuration.isNegative()) {
            throw new IllegalArgumentException("막는 시간은 0 보다 길어야 합니다: " + lockDuration + ". 설정을 확인하세요.");
        }
        this.jdbc = new JdbcTemplate(dataSource);
        this.transaction = new TransactionTemplate(new DataSourceTransactionManager(dataSource));
        this.maxFailures = maxFailures;
        this.lockDuration = lockDuration;
        this.encoder = encoder;
        this.absentHash = encoder.encode("-");
    }

    /**
     * 계정을 만든다.
     *
     * @param password 비밀번호. 12자 이상, 72바이트 이하. 해시로만 저장한다
     * @param createdAt 만든 때. 밖에서 받는다
     * @throws UserAccountRejectedException 아이디나 비밀번호가 규칙에 맞지 않거나 이미 있는 아이디일 때
     */
    public UserAccount create(String loginId, String password, Set<Role> roles, Instant createdAt) {
        return create(loginId, password, roles, createdAt, false);
    }

    /**
     * 관리자가 화면에서 계정을 만든다 (D2 AD-459). 비밀번호는 관리자가 정해 알려 주는 임시 비밀번호다: 그 사람은 처음
     * 로그인한 뒤 비밀번호를 바꿔야 한다.
     */
    public UserAccount createByAdmin(String loginId, String temporaryPassword, Set<Role> roles, Instant createdAt) {
        return create(loginId, temporaryPassword, roles, createdAt, true);
    }

    private UserAccount create(String loginId, String password, Set<Role> given, Instant createdAt, boolean mustChangePassword) {
        Objects.requireNonNull(loginId, "아이디는 반드시 있어야 합니다");
        Objects.requireNonNull(password, "비밀번호는 반드시 있어야 합니다");
        Objects.requireNonNull(given, "역할은 반드시 있어야 합니다");
        Objects.requireNonNull(createdAt, "만든 때는 반드시 있어야 합니다");
        Set<Role> roles = Role.canonical(given);
        if (!LOGIN_ID.matcher(loginId).matches()) {
            throw new UserAccountRejectedException("아이디를 쓸 수 없습니다. 영어 소문자나 숫자로 시작하고 영어 소문자, 숫자, 점(.), 밑줄(_), 붙임표(-)만 써서"
                    + " 3자에서 50자로 정하세요.");
        }
        requireStorablePassword(password);
        String hash = encoder.encode(password);
        try {
            // 계정과 그 역할을 함께 넣는다: 역할이 없는 계정이 남지 않는다.
            transaction.executeWithoutResult(status -> {
                jdbc.update("""
                        insert into app_user (login_id, password_hash, failed_count, locked_until, created_at,
                                              must_change_password)
                        values (?, ?, 0, null, ?, ?)
                        """, loginId, hash,
                        OffsetDateTime.ofInstant(createdAt.truncatedTo(ChronoUnit.MICROS), ZoneOffset.UTC), mustChangePassword);
                for (Role role : roles) {
                    jdbc.update("insert into app_user_role (login_id, role) values (?, ?)", loginId, role.name());
                }
            });
        }
        catch (DuplicateKeyException e) {
            throw new UserAccountRejectedException("아이디 " + loginId + " 은(는) 이미 있습니다. 다른 아이디로 정하세요.");
        }
        return new UserAccount(loginId, roles);
    }

    /** 비밀번호의 규칙: 12자 이상, 72바이트 이하, NUL 글자 없음. 만들 때와 바꿀 때가 같다. 문구에 비밀번호를 담지 않는다. */
    private static void requireStorablePassword(String password) {
        if (password.codePointCount(0, password.length()) < MIN_PASSWORD_LENGTH) {
            throw new UserAccountRejectedException("비밀번호가 너무 짧습니다. " + MIN_PASSWORD_LENGTH + "자 이상으로 정하세요.");
        }
        if (password.getBytes(StandardCharsets.UTF_8).length > MAX_PASSWORD_BYTES) {
            throw new UserAccountRejectedException("비밀번호가 너무 깁니다. " + MAX_PASSWORD_BYTES
                    + "바이트까지 받습니다 (한글은 한 글자가 3바이트입니다). 줄여서 정하세요.");
        }
        if (password.indexOf('\u0000') >= 0) {
            throw new UserAccountRejectedException("비밀번호에 쓸 수 없는 글자가 있습니다. 다른 비밀번호로 정하세요.");
        }
    }

    /**
     * 로그인 막힘을 푼다. 틀린 횟수도 처음으로 돌린다. 막혀 있지 않은 계정을 풀어도 된다 (D2 AD-320).
     * 비밀번호와 역할은 바꾸지 않는다.
     *
     * @throws UserAccountRejectedException 그런 아이디의 계정이 없을 때
     */
    public void unlock(String loginId) {
        Objects.requireNonNull(loginId, "아이디는 반드시 있어야 합니다");
        int changed = LOGIN_ID.matcher(loginId).matches()
                ? jdbc.update("update app_user set failed_count = 0, locked_until = null where login_id = ?", loginId)
                : 0;
        if (changed == 0) {
            throw noSuchAccount(loginId);
        }
    }

    /**
     * 비밀번호를 바꾼다 (서버의 명령으로). 막힘도 함께 풀어 바로 로그인할 수 있게 한다 (D2 AD-320, AD-346). 역할은
     * 바꾸지 않는다. 로그인의 세대를 올린다: 그 전에 열린 로그인은 끝난다 (D2 AD-459). 바꾸라고 하던 것도 푼다.
     *
     * @param password 새 비밀번호. 만들 때와 같은 규칙이다. 해시로만 저장한다
     * @throws UserAccountRejectedException 그런 아이디의 계정이 없거나 비밀번호가 규칙에 맞지 않을 때
     */
    public void changePassword(String loginId, String password) {
        Objects.requireNonNull(loginId, "아이디는 반드시 있어야 합니다");
        Objects.requireNonNull(password, "비밀번호는 반드시 있어야 합니다");
        if (!LOGIN_ID.matcher(loginId).matches()) {
            throw noSuchAccount(loginId);
        }
        requireStorablePassword(password);
        int changed = jdbc.update(
                "update app_user set password_hash = ?, failed_count = 0, locked_until = null, must_change_password = false,"
                        + " session_epoch = session_epoch + 1 where login_id = ?",
                encoder.encode(password), loginId);
        if (changed == 0) {
            throw noSuchAccount(loginId);
        }
    }

    /**
     * 관리자가 남의 비밀번호를 다시 정한다 (D2 AD-459). 임시 비밀번호다: 그 사람은 다음에 로그인한 뒤 바꿔야 한다.
     * 막힘을 풀고, 그 전에 열린 로그인을 끝낸다.
     *
     * @throws UserAccountRejectedException 그런 아이디의 계정이 없거나 비밀번호가 규칙에 맞지 않을 때
     */
    public void resetPassword(String loginId, String temporaryPassword) {
        Objects.requireNonNull(loginId, "아이디는 반드시 있어야 합니다");
        Objects.requireNonNull(temporaryPassword, "비밀번호는 반드시 있어야 합니다");
        if (!LOGIN_ID.matcher(loginId).matches()) {
            throw noSuchAccount(loginId);
        }
        requireStorablePassword(temporaryPassword);
        int changed = jdbc.update(
                "update app_user set password_hash = ?, failed_count = 0, locked_until = null, must_change_password = true,"
                        + " session_epoch = session_epoch + 1 where login_id = ?",
                encoder.encode(temporaryPassword), loginId);
        if (changed == 0) {
            throw noSuchAccount(loginId);
        }
    }

    /**
     * 자기 비밀번호를 스스로 바꾼다 (D2 AD-459). 지금의 비밀번호를 확인한다: 틀리면 로그인을 틀린 것과 같이 세고, 여러 번
     * 틀리면 막힌다. 바꾸면 바꾸라고 하던 것이 풀리고, 그 전에 열린 로그인은 끝난다 (바꾼 그 로그인을 이어 가는 것은
     * 부르는 쪽이 한다).
     *
     * @param now 지금. 밖에서 받는다
     * @return 바꾼 뒤의 로그인의 세대. 바꾼 것과 함께 읽은 값이다: 바꾼 그 로그인을 이어 갈 때 이 값을 적는다
     * @throws UserAccountRejectedException 지금의 비밀번호가 맞지 않거나 막혀 있거나 쓰지 않는 계정일 때, 새 비밀번호가
     *         지금 것과 같거나 규칙에 맞지 않을 때. 문구에 비밀번호를 담지 않는다
     */
    public int changeOwnPassword(String loginId, String currentPassword, String newPassword, Instant now) {
        Objects.requireNonNull(currentPassword, "지금의 비밀번호는 반드시 있어야 합니다");
        Objects.requireNonNull(newPassword, "새 비밀번호는 반드시 있어야 합니다");
        // 확인과 갱신을 한 트랜잭션에서 한다. 확인할 때 그 계정의 행을 잠그므로 (authenticate), 그 사이에 관리자가
        // 비밀번호를 다시 정한 것을 덮어쓰지 못한다. 거부는 트랜잭션 밖에서 던진다: 틀린 횟수는 남아야 한다.
        Object outcome = transaction.execute(status -> {
            if (authenticate(loginId, currentPassword, now).outcome() != LoginAttempt.Outcome.SUCCEEDED) {
                return new UserAccountRejectedException("지금의 비밀번호가 맞지 않습니다. 다시 확인하세요. 여러 번 틀리면 잠시 막힙니다.");
            }
            if (newPassword.equals(currentPassword)) {
                return new UserAccountRejectedException("새 비밀번호가 지금의 비밀번호와 같습니다. 다른 비밀번호로 정하세요.");
            }
            try {
                requireStorablePassword(newPassword);
            }
            catch (UserAccountRejectedException e) {
                return e;
            }
            return jdbc.queryForObject("update app_user set password_hash = ?, must_change_password = false,"
                    + " session_epoch = session_epoch + 1 where login_id = ? returning session_epoch", Integer.class,
                    encoder.encode(newPassword), loginId);
        });
        if (outcome instanceof UserAccountRejectedException rejected) {
            throw rejected;
        }
        return (Integer) outcome;
    }

    /**
     * 가진 역할을 바꾼다 (D2 AD-459, AD-486). 준 역할들이 그 사람의 역할 전부가 된다. 그 전에 열린 로그인은 끝난다.
     * 사용자를 관리할 수 있는 쓰는 계정이 한 사람뿐이면 그 사람에게서 그 권한을 빼지 못한다.
     *
     * @return 바꿨는가. 이미 그 역할들이면 아무것도 바꾸지 않고 거짓
     * @throws UserAccountRejectedException 그런 아이디의 계정이 없거나, 사용자를 관리할 마지막 사람에게서 그 권한을 빼려 할 때
     */
    public boolean changeRoles(String loginId, Set<Role> given) {
        Objects.requireNonNull(loginId, "아이디는 반드시 있어야 합니다");
        Objects.requireNonNull(given, "역할은 반드시 있어야 합니다");
        Set<Role> roles = Role.canonical(given);
        return Boolean.TRUE.equals(transaction.execute(status -> {
            UserAccountState now = lockedState(loginId);
            if (now.roles().equals(roles)) {
                return false;
            }
            if (managesUsers(now.roles()) && !managesUsers(roles) && now.active()) {
                requireAnotherUserManager(loginId, "사용자를 관리하는 역할을 뺄");
            }
            jdbc.update("delete from app_user_role where login_id = ?", loginId);
            for (Role role : roles) {
                jdbc.update("insert into app_user_role (login_id, role) values (?, ?)", loginId, role.name());
            }
            jdbc.update("update app_user set session_epoch = session_epoch + 1 where login_id = ?", loginId);
            return true;
        }));
    }

    /**
     * 계정을 쓰지 않음으로, 또는 다시 씀으로 바꾼다 (D2 AD-459). 쓰지 않는 계정은 로그인하지 못하고 그 전에 열린 로그인은
     * 끝난다. 계정은 지우지 않는다: 이력과 감사 기록의 아이디가 가리킨다. 사용자를 관리할 수 있는 쓰는 계정이 한 사람뿐이면
     * 그 사람을 쓰지 않음으로 바꾸지 못한다.
     *
     * @return 바꿨는가. 이미 그 상태면 거짓
     */
    public boolean setActive(String loginId, boolean active) {
        Objects.requireNonNull(loginId, "아이디는 반드시 있어야 합니다");
        return Boolean.TRUE.equals(transaction.execute(status -> {
            UserAccountState now = lockedState(loginId);
            if (now.active() == active) {
                return false;
            }
            if (!active && managesUsers(now.roles())) {
                requireAnotherUserManager(loginId, "쓰지 않음으로 바꿀");
            }
            jdbc.update("update app_user set active = ?, session_epoch = session_epoch + 1 where login_id = ?", active,
                    loginId);
            return true;
        }));
    }

    /** 사용자의 역할과 쓰는지를 바꾸는 일을 하나씩 하게 잠근 뒤 그 계정을 읽는다. 트랜잭션 안에서 부른다. */
    private UserAccountState lockedState(String loginId) {
        // 사용자를 관리하는 두 사람이 서로의 역할을 함께 빼서 관리할 사람이 하나도 남지 않는 일을 막는다.
        jdbc.query("select pg_advisory_xact_lock(hashtext('tabnit-app-user-admins'))", rs -> {
        });
        return state(loginId).orElseThrow(() -> noSuchAccount(loginId));
    }

    private static boolean managesUsers(Set<Role> roles) {
        return Role.permissionsOf(roles).contains(Permission.USER_MANAGE);
    }

    private void requireAnotherUserManager(String loginId, String what) {
        // 사용자를 관리하는 권한을 가진 역할. 역할을 선언한 차례다.
        List<String> managing = Role.holding(Permission.USER_MANAGE).stream().map(Role::name).toList();
        String marks = String.join(", ", java.util.Collections.nCopies(managing.size(), "?"));
        List<Object> arguments = new java.util.ArrayList<>(managing);
        arguments.add(loginId);
        Integer others = jdbc.queryForObject("select count(*) from app_user u where u.active and u.login_id <> ? and exists"
                + " (select 1 from app_user_role r where r.login_id = u.login_id and r.role in (" + marks + "))", Integer.class,
                reordered(arguments));
        if (others == null || others == 0) {
            throw new UserAccountRejectedException("아이디 " + loginId + " 은(는) 사용자를 관리할 수 있는 쓰는 계정 가운데 마지막 사람이라 "
                    + what + " 수 없습니다. 먼저 다른 사람에게 그 역할을 주세요.");
        }
    }

    /** 아이디를 맨 앞으로 옮긴다 (질의의 물음표의 차례). */
    private static Object[] reordered(List<Object> rolesThenLoginId) {
        List<Object> ordered = new java.util.ArrayList<>();
        ordered.add(rolesThenLoginId.get(rolesThenLoginId.size() - 1));
        ordered.addAll(rolesThenLoginId.subList(0, rolesThenLoginId.size() - 1));
        return ordered.toArray();
    }

    /** 저장된 역할의 글 (쉼표로 이은 이름)을 읽는다. 역할이 없는 계정은 없다. */
    private static Set<Role> roles(String loginId, String stored) {
        if (stored == null || stored.isEmpty()) {
            throw new IllegalStateException("아이디 " + loginId + " 의 계정에 역할이 하나도 없습니다. 저장소를 확인하세요.");
        }
        java.util.EnumSet<Role> roles = java.util.EnumSet.noneOf(Role.class);
        for (String name : stored.split(",")) {
            roles.add(Role.valueOf(name));
        }
        return roles;
    }

    /** 계정의 지금 상태. 없으면 비어 있다. */
    public Optional<UserAccountState> state(String loginId) {
        Objects.requireNonNull(loginId, "아이디는 반드시 있어야 합니다");
        if (!LOGIN_ID.matcher(loginId).matches()) {
            return Optional.empty();
        }
        return jdbc.query(
                "select login_id, " + ROLES + ", active, must_change_password, session_epoch from app_user where login_id = ?",
                (rs, row) -> new UserAccountState(rs.getString("login_id"), roles(rs.getString("login_id"), rs.getString("roles")),
                        rs.getBoolean("active"), rs.getBoolean("must_change_password"), rs.getInt("session_epoch")),
                loginId)
            .stream()
            .findFirst();
    }

    /** 모든 계정. 아이디의 글자 코드 순이다. 관리자가 본다 (D2 AD-459). 비밀번호에 관한 것은 주지 않는다. */
    public List<UserAccountDetail> list() {
        return jdbc.query("""
                select login_id, %s, active, must_change_password, locked_until, created_at
                  from app_user
                 order by login_id
                """.formatted(ROLES), (rs, row) -> {
            OffsetDateTime locked = rs.getObject("locked_until", OffsetDateTime.class);
            return new UserAccountDetail(rs.getString("login_id"), roles(rs.getString("login_id"), rs.getString("roles")),
                    rs.getBoolean("active"),
                    rs.getBoolean("must_change_password"), locked == null ? null : locked.toInstant(),
                    rs.getObject("created_at", OffsetDateTime.class).toInstant());
        });
    }

    private static UserAccountRejectedException noSuchAccount(String loginId) {
        // 규칙에 맞지 않는 아이디는 그대로 되돌려 적지 않는다: 어떤 글자든 들어올 수 있다.
        String shown = LOGIN_ID.matcher(loginId).matches() ? "아이디 " + loginId + " 의 계정이" : "그런 아이디의 계정이";
        return new UserAccountRejectedException(shown + " 없습니다. 아이디를 확인하세요.");
    }

    /**
     * 쓰는 계정의 아이디. 글자 코드 순이다 (D2 AD-451). 조치의 담당자로 고를 사람의 목록에 쓴다: 아이디만 준다.
     * 역할, 막힘, 비밀번호에 관한 것은 주지 않는다. 쓰지 않음으로 바꾼 계정은 없다 (D2 AD-459).
     */
    public List<String> loginIds() {
        return jdbc.queryForList("select login_id from app_user where active order by login_id", String.class);
    }

    /** 아이디로 계정을 읽는다. 없으면 비어 있다. */
    public Optional<UserAccount> find(String loginId) {
        Objects.requireNonNull(loginId, "아이디는 반드시 있어야 합니다");
        if (!LOGIN_ID.matcher(loginId).matches()) {
            return Optional.empty();
        }
        return jdbc.query("select login_id, " + ROLES + " from app_user where login_id = ?",
                (rs, row) -> new UserAccount(rs.getString("login_id"), roles(rs.getString("login_id"), rs.getString("roles"))),
                loginId)
            .stream()
            .findFirst();
    }

    /**
     * 로그인을 한 번 시도한다. 틀린 횟수와 막힘을 함께 고친다.
     *
     * <p>아이디가 없는 것과 비밀번호가 틀린 것은 같은 결과다 (계정이 있는지를 알려 주지 않는다).
     * 어떤 글자가 들어와도 예외를 던지지 않는다: 규칙에 맞지 않는 아이디는 없는 아이디다.
     *
     * @param now 지금. 밖에서 받는다
     */
    public LoginAttempt authenticate(String loginId, String password, Instant now) {
        Objects.requireNonNull(loginId, "아이디는 반드시 있어야 합니다");
        Objects.requireNonNull(password, "비밀번호는 반드시 있어야 합니다");
        Objects.requireNonNull(now, "지금이 언제인지는 반드시 있어야 합니다");
        // 저장할 수 있는 비밀번호만 해시와 견준다. 그 밖의 것은 어느 계정의 비밀번호도 아니다.
        boolean plausible = password.getBytes(StandardCharsets.UTF_8).length <= MAX_PASSWORD_BYTES
                && password.indexOf('\u0000') < 0;
        if (!LOGIN_ID.matcher(loginId).matches()) {
            // 없는 아이디다. 계정이 있을 때와 같은 일을 한다.
            encoder.matches(plausible ? password : "-", absentHash);
            return failed();
        }
        return transaction.execute(status -> {
            // 그 계정의 행을 잠근다. 함께 온 시도가 틀린 횟수를 빠뜨리지 않는다.
            List<Stored> rows = jdbc.query(
                    "select password_hash, " + ROLES + ", failed_count, locked_until, active, session_epoch from app_user"
                            + " where login_id = ? for update",
                    (rs, row) -> new Stored(rs.getString("password_hash"), roles(loginId, rs.getString("roles")),
                            rs.getInt("failed_count"), rs.getObject("locked_until", OffsetDateTime.class),
                            rs.getBoolean("active"), rs.getInt("session_epoch")),
                    loginId);
            if (rows.isEmpty()) {
                encoder.matches(plausible ? password : "-", absentHash);
                return failed();
            }
            Stored stored = rows.get(0);
            // 어떤 경우에도 해시를 꼭 한 번 견준다: 걸린 시간으로 계정이 있는지, 막혀 있는지를 알 수 없게 한다.
            // 저장할 수 없는 비밀번호는 견주기만 하고 맞는 것으로 치지 않는다.
            boolean matched = encoder.matches(plausible ? password : "-", stored.passwordHash()) && plausible;
            if (!stored.active()) {
                // 쓰지 않는 계정이다. 없는 아이디와 같은 결과다: 계정이 있는지, 쓰지 않는지를 알려 주지 않는다 (D2 AD-459).
                // 틀린 횟수는 세지 않는다.
                return failed();
            }
            if (stored.lockedUntil() != null && now.isBefore(stored.lockedUntil().toInstant())) {
                // 막혀 있다. 비밀번호가 맞아도 받지 않고, 막힌 시간도 늘리지 않는다.
                return new LoginAttempt(LoginAttempt.Outcome.LOCKED, null, stored.lockedUntil().toInstant(), null);
            }
            // 막힘이 풀렸으면 처음부터 다시 센다.
            int failures = stored.lockedUntil() != null ? 0 : stored.failedCount();
            if (matched) {
                jdbc.update("update app_user set failed_count = 0, locked_until = null where login_id = ?", loginId);
                // 역할은 행을 잠근 뒤에 새 문장으로 다시 읽는다. 위의 문장이 역할을 바꾸는 일의 끝을 기다렸다면 세대는 바뀐
                // 행의 것이지만 그 문장의 하위 질의는 기다리기 전의 역할을 봤을 수 있다. 다시 읽으면 역할과 세대가 같은
                // 때의 것이다 (역할을 바꾸는 일은 이 행을 고치므로 잠금이 풀릴 때까지 끼어들지 못한다).
                Set<Role> roles = jdbc.query("select " + ROLES + " from app_user where login_id = ?",
                        (rs, row) -> roles(loginId, rs.getString("roles")), loginId).get(0);
                return new LoginAttempt(LoginAttempt.Outcome.SUCCEEDED, new UserAccount(loginId, roles), null,
                        stored.sessionEpoch());
            }
            if (failures + 1 >= maxFailures) {
                jdbc.update("update app_user set failed_count = 0, locked_until = ? where login_id = ?",
                        OffsetDateTime.ofInstant(now.plus(lockDuration).truncatedTo(ChronoUnit.MICROS), ZoneOffset.UTC),
                        loginId);
            }
            else {
                jdbc.update("update app_user set failed_count = ?, locked_until = null where login_id = ?", failures + 1,
                        loginId);
            }
            return failed();
        });
    }

    private static LoginAttempt failed() {
        return new LoginAttempt(LoginAttempt.Outcome.FAILED, null, null, null);
    }

    private record Stored(String passwordHash, Set<Role> roles, int failedCount, OffsetDateTime lockedUntil, boolean active,
            int sessionEpoch) {
    }
}
