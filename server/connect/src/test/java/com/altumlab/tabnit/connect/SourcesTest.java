package com.altumlab.tabnit.connect;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * C-23 수용 기준: 소스 (데이터베이스, REST API)를 등록한다. 접속 정보의 비밀 값은 저장하지 않는다: 이름만 적는다
 * (D2 AD-489, D5 "소스", D7 "소스").
 *
 * <p>Pack 과 무관한 일반 시험이다: 빈 목록, 경계, 틀린 입력. 모든 이름과 주소는 지어낸 것이다.
 */
class SourcesTest {

    private static final Instant AT = Instant.parse("2026-01-01T00:00:00Z");

    private final Sources sources = new Sources(ConnectTestDatabase.dataSource());

    private static SourceDefinition database(String packId, String name) {
        return SourceDefinition.database(packId, name, DatabaseKind.POSTGRESQL, "db.example.invalid", 5432, "erp", "public.items",
                "reader", "ERP_DB", "items");
    }

    private static SourceDefinition rest(String packId, String name) {
        return SourceDefinition.restApi(packId, name, "https://api.example.invalid/v1/items", "ERP_API", "items");
    }

    @Test
    void 소스가_없는_Pack_의_목록은_비어_있다() {
        assertThat(this.sources.list("src-empty")).isEmpty();
        assertThat(this.sources.find("999999999")).isEmpty();
        assertThat(this.sources.find("수가-아니다")).isEmpty();
        assertThat(this.sources.find("")).isEmpty();
        // 저장소가 받지 못하는 글자가 든 식별자: 오류가 아니라 없는 것이다.
        assertThat(this.sources.list("src\u0000empty")).isEmpty();
    }

    @Test
    void 등록한_소스를_적은_그대로_읽고_목록은_이름의_글자_코드_순이다() {
        Source b = this.sources.register(database("src-order", "b-database"), AT);
        Source a = this.sources.register(rest("src-order", "a-rest"), AT);
        Source upper = this.sources.register(rest("src-order", "Z-rest"), AT);

        assertThat(b.enabled()).isTrue();
        assertThat(b.version()).isZero();
        assertThat(b.createdAt()).isEqualTo(AT);
        assertThat(b.definition()).isEqualTo(database("src-order", "b-database"));
        assertThat(this.sources.find(a.id())).contains(a);
        // 식별자는 준 그대로의 글자다.
        assertThat(this.sources.find("0" + a.id())).isEmpty();
        assertThat(this.sources.find("+" + a.id())).isEmpty();
        // 글자 코드 순이다: 대문자가 소문자보다 앞이다. 두 번 읽어도 같다.
        List<String> names = this.sources.list("src-order").stream().map(one -> one.definition().name()).toList();
        assertThat(names).containsExactly("Z-rest", "a-rest", "b-database");
        assertThat(this.sources.list("src-order")).isEqualTo(this.sources.list("src-order"));
        assertThat(upper.id()).isNotEqualTo(a.id());
        // 다른 Pack 의 소스는 섞이지 않는다.
        assertThat(this.sources.list("src-order-다른-pack")).isEmpty();
    }

    @Test
    void 같은_Pack_에_같은_이름의_소스는_둘이_될_수_없다() {
        this.sources.register(rest("src-dup", "same"), AT);

        SourceRejectedException rejected = catchThrowableOfType(SourceRejectedException.class,
                () -> this.sources.register(database("src-dup", "same"), AT));

        assertThat(rejected.code()).isEqualTo("SOURCE_NAME_TAKEN");
        assertThat(rejected.field()).isEqualTo("name");
        // 다른 Pack 에서는 같은 이름을 쓸 수 있다.
        this.sources.register(rest("src-dup-2", "same"), AT);
        assertThat(this.sources.list("src-dup")).hasSize(1);
    }

    @Test
    void 고치면_버전이_오르고_본_버전이_다르면_거부한다() {
        Source first = this.sources.register(rest("src-update", "to-change"), AT);

        Source changed = this.sources.update(first.id(), rest("src-update", "changed"), false, first.version());

        assertThat(changed.version()).isEqualTo(1);
        assertThat(changed.enabled()).isFalse();
        assertThat(changed.definition().name()).isEqualTo("changed");
        assertThat(changed.createdAt()).isEqualTo(AT);
        // 그 사이 다른 사람이 고쳤다: 앞의 버전을 본 요청은 거부한다. 저장된 것은 그대로다.
        SourceRejectedException stale = catchThrowableOfType(SourceRejectedException.class,
                () -> this.sources.update(first.id(), rest("src-update", "again"), true, first.version()));
        assertThat(stale.code()).isEqualTo("SOURCE_CHANGED");
        assertThat(this.sources.find(first.id())).contains(changed);
        assertThat(changed.version()).isEqualTo(1);
        // 쓰지 않음으로만 바꾸는 길: 항목은 그대로이고 버전이 오른다. 본 버전이 낡았으면 거부한다.
        Source enabledAgain = this.sources.update(first.id(), rest("src-update", "changed"), true, 1);
        Source disabled = this.sources.disable(first.id(), enabledAgain.version());
        assertThat(disabled.enabled()).isFalse();
        assertThat(disabled.version()).isEqualTo(3);
        assertThat(disabled.definition()).isEqualTo(enabledAgain.definition());
        assertThat(catchThrowableOfType(SourceRejectedException.class, () -> this.sources.disable(first.id(), 0)).code())
            .isEqualTo("SOURCE_CHANGED");
        assertThat(catchThrowableOfType(SourceRejectedException.class, () -> this.sources.disable("999999995", 0)).code())
            .isEqualTo("SOURCE_NOT_FOUND");
        // 없는 소스.
        SourceRejectedException missing = catchThrowableOfType(SourceRejectedException.class,
                () -> this.sources.update("999999998", rest("src-update", "x"), true, 0));
        assertThat(missing.code()).isEqualTo("SOURCE_NOT_FOUND");
    }

    @Test
    void 소스의_종류와_Pack_은_고칠_때_바꾸지_못한다() {
        Source first = this.sources.register(rest("src-fixed", "fixed"), AT);

        assertThat(catchThrowableOfType(SourceRejectedException.class,
                () -> this.sources.update(first.id(), database("src-fixed", "fixed"), true, 0)).code()).isEqualTo("SOURCE_KIND_FIXED");
        assertThat(catchThrowableOfType(SourceRejectedException.class,
                () -> this.sources.update(first.id(), rest("src-fixed-다른", "fixed"), true, 0)).code()).isEqualTo("SOURCE_PACK_FIXED");
    }

    @Test
    void 틀린_항목은_어느_항목인지_알리며_거부하고_아무것도_저장하지_않는다() {
        String pack = "src-invalid";
        // 이름: 비었다, 앞뒤에 빈칸, 너무 길다.
        rejected(SourceDefinition.restApi(pack, "", "https://a.example.invalid/x", null, "in"), "name");
        rejected(SourceDefinition.restApi(pack, " 앞에-빈칸", "https://a.example.invalid/x", null, "in"), "name");
        rejected(SourceDefinition.restApi(pack, "가".repeat(101), "https://a.example.invalid/x", null, "in"), "name");
        rejected(SourceDefinition.restApi("", "n", "https://a.example.invalid/x", null, "in"), "packId");
        rejected(SourceDefinition.restApi("p\u0000k", "n", "https://a.example.invalid/x", null, "in"), "packId");
        rejected(SourceDefinition.restApi(pack, "n", "https://a.example.invalid/x", null, "i\u0000n"), "inputSourceId");
        rejected(SourceDefinition.restApi(pack, "n", "https://a.example.invalid/x", null, ""), "inputSourceId");
        // 주소: http 와 https 만, 주소에 아이디와 비밀번호를 적지 않는다, 호스트가 있어야 한다.
        rejected(SourceDefinition.restApi(pack, "n", "ftp://a.example.invalid/x", null, "in"), "url");
        rejected(SourceDefinition.restApi(pack, "n", "file:///etc/hosts", null, "in"), "url");
        rejected(SourceDefinition.restApi(pack, "n", "https://user:secret@a.example.invalid/x", null, "in"), "url");
        rejected(SourceDefinition.restApi(pack, "n", "https:///x", null, "in"), "url");
        rejected(SourceDefinition.restApi(pack, "n", "https://a.example.invalid:99999/x", null, "in"), "url");
        rejected(SourceDefinition.restApi(pack, "n", "https://a.example.invalid:0/x", null, "in"), "url");
        rejected(SourceDefinition.restApi(pack, "n", "주소가 아니다", null, "in"), "url");
        rejected(SourceDefinition.restApi(pack, "n", null, null, "in"), "url");
        // 비밀 값의 이름: 대문자, 숫자, 밑줄만.
        rejected(SourceDefinition.restApi(pack, "n", "https://a.example.invalid/x", "lower_case", "in"), "secretName");
        rejected(SourceDefinition.restApi(pack, "n", "https://a.example.invalid/x", "PATH; rm", "in"), "secretName");
        // _TARGET 으로 끝나는 이름은 다른 비밀 값을 보낼 곳을 적는 설정과 헷갈린다.
        rejected(SourceDefinition.restApi(pack, "n", "https://a.example.invalid/x", "ERP_DB_TARGET", "in"), "secretName");
        // 물음표 뒤를 받지 않는다 (거기에 키를 적으면 저장되어 보인다).
        rejected(SourceDefinition.restApi(pack, "n", "https://a.example.invalid/x?apikey=made-up-23", null, "in"), "url");
        rejected(SourceDefinition.restApi(pack, "n", "https://a.example.invalid/x?", null, "in"), "url");
        // 데이터베이스: 호스트, 포트의 경계, 데이터베이스와 표의 이름.
        rejected(SourceDefinition.database(pack, "n", DatabaseKind.POSTGRESQL, "", 5432, "erp", "items", null, null, "in"), "host");
        rejected(SourceDefinition.database(pack, "n", DatabaseKind.POSTGRESQL, "h/../x", 5432, "erp", "items", null, null, "in"), "host");
        // 주소의 호스트로 읽히지 않는 이름: 받으면 비밀 값을 묶을 수 없다.
        rejected(SourceDefinition.database(pack, "n", DatabaseKind.POSTGRESQL, "db1.10", 5432, "erp", "items", null, null, "in"), "host");
        rejected(SourceDefinition.database(pack, "n", DatabaseKind.POSTGRESQL, "10.0.0", 5432, "erp", "items", null, null, "in"), "host");
        rejected(SourceDefinition.database(pack, "n", DatabaseKind.POSTGRESQL, "h", 0, "erp", "items", null, null, "in"), "port");
        rejected(SourceDefinition.database(pack, "n", DatabaseKind.POSTGRESQL, "h", 65536, "erp", "items", null, null, "in"), "port");
        rejected(SourceDefinition.database(pack, "n", DatabaseKind.POSTGRESQL, "h", null, "erp", "items", null, null, "in"), "port");
        rejected(SourceDefinition.database(pack, "n", DatabaseKind.POSTGRESQL, "h", 5432, "erp?ssl=false", "items", null, null, "in"),
                "database");
        rejected(SourceDefinition.database(pack, "n", DatabaseKind.POSTGRESQL, "h", 5432, "erp", "items; drop table x", null, null, "in"),
                "table");
        rejected(SourceDefinition.database(pack, "n", DatabaseKind.POSTGRESQL, "h", 5432, "erp", "a.b.c", null, null, "in"), "table");
        rejected(SourceDefinition.database(pack, "n", null, "h", 5432, "erp", "items", null, null, "in"), "databaseKind");
        // 경계의 안쪽은 받는다.
        this.sources.register(SourceDefinition.database(pack, "가".repeat(100), DatabaseKind.POSTGRESQL, "h", 1, "erp", "items", null,
                null, "in"), AT);
        this.sources.register(SourceDefinition.database(pack, "max-port", DatabaseKind.POSTGRESQL, "10.0.0.1", 65535, "erp",
                "s_1.t_1", "reader", "A", "in"), AT);

        assertThat(this.sources.list(pack)).hasSize(2);
    }

    private void rejected(SourceDefinition definition, String field) {
        assertThatThrownBy(() -> this.sources.register(definition, AT)).as(field)
            .isInstanceOfSatisfying(SourceRejectedException.class, e -> {
                assertThat(e.code()).isEqualTo("INVALID_SOURCE");
                assertThat(e.field()).isEqualTo(field);
                // 사용자에게 보이는 문구다: 한국어로, 무엇을 하면 되는지까지.
                assertThat(e.getMessage()).isNotBlank();
            });
    }
}
