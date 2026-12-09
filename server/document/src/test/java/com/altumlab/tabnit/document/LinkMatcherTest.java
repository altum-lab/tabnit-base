package com.altumlab.tabnit.document;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;

import org.junit.jupiter.api.Test;

/** 조각의 글에서 식별자와 이름의 일치로 개체를 찾는 것 (기능 6-4). 저장소 없이 본다. 값은 모두 지어낸 것이다. */
class LinkMatcherTest {

    private static DocumentFragment fragment(int seq, String text) {
        return new DocumentFragment(seq, DocumentFragment.Kind.TEXT, null, "줄 " + seq, text);
    }

    private static LinkMatcher.Candidate key(String entityId, String value) {
        return new LinkMatcher.Candidate(entityId, LinkMatcher.Method.IDENTIFIER, DocumentBinding.ENTITY_KEY, value);
    }

    private static LinkMatcher.Candidate name(String entityId, String value) {
        return new LinkMatcher.Candidate(entityId, LinkMatcher.Method.NAME, "이름", value);
    }

    @Test
    void 글에_식별자나_이름이_그대로_나오면_찾고_근거_위치가_그_글자를_가리킨다() {
        List<DocumentFragment> fragments = List.of(fragment(1, "지어낸 절차서"), fragment(2, "사업 P-01을 매월 점검한다. 감염병 대응 교육은 따로 본다."));

        List<LinkMatcher.Match> found = LinkMatcher.match(fragments,
                List.of(key("e|사업|P-01", "P-01"), key("e|사업|P-02", "P-02"), name("e|사업|P-01", "방문 건강 관리"), name("e|사업|P-02", "감염병 대응 교육")));

        assertThat(found).hasSize(2);
        LinkMatcher.Match byKey = found.get(0);
        assertThat(byKey.entityId()).isEqualTo("e|사업|P-01");
        assertThat(byKey.method()).isEqualTo(LinkMatcher.Method.IDENTIFIER);
        assertThat(byKey.attribute()).isEqualTo(DocumentBinding.ENTITY_KEY);
        assertThat(byKey.fragmentSeq()).isEqualTo(2);
        assertThat(fragments.get(1).text().substring(byKey.start(), byKey.end())).isEqualTo("P-01").isEqualTo(byKey.matchedText());
        LinkMatcher.Match byName = found.get(1);
        assertThat(byName.entityId()).isEqualTo("e|사업|P-02");
        assertThat(byName.method()).isEqualTo(LinkMatcher.Method.NAME);
        assertThat(fragments.get(1).text().substring(byName.start(), byName.end())).isEqualTo("감염병 대응 교육");
        // 후보의 차례를 바꿔도, 두 번 찾아도 같다.
        assertThat(LinkMatcher.match(fragments,
                List.of(name("e|사업|P-02", "감염병 대응 교육"), name("e|사업|P-01", "방문 건강 관리"), key("e|사업|P-02", "P-02"), key("e|사업|P-01", "P-01"))))
            .isEqualTo(found);
    }

    @Test
    void 영문자나_숫자와_붙은_것은_일치가_아니고_한글과_붙은_것은_일치다() {
        List<LinkMatcher.Candidate> candidates = List.of(key("e|사업|P-01", "P-01"));
        assertThat(LinkMatcher.match(List.of(fragment(1, "P-010 과 XP-01 과 P-01A 는 다른 것이다")), candidates)).isEmpty();
        assertThat(LinkMatcher.match(List.of(fragment(1, "(P-01)")), candidates)).hasSize(1);
        assertThat(LinkMatcher.match(List.of(fragment(1, "사업P-01은")), candidates)).hasSize(1);
        // 앞의 것이 붙어 있어도 뒤의 것에서 찾는다.
        List<LinkMatcher.Match> later = LinkMatcher.match(List.of(fragment(1, "P-010, P-01")), candidates);
        assertThat(later).hasSize(1);
        assertThat(later.get(0).start()).isEqualTo(7);
    }

    @Test
    void 한_개체는_처음_찾은_곳_하나만_두고_식별자가_이름보다_먼저다() {
        List<DocumentFragment> fragments = List.of(fragment(1, "방문 건강 관리 사업"), fragment(2, "P-01 과 또 P-01"));

        List<LinkMatcher.Match> found = LinkMatcher.match(fragments, List.of(key("e|사업|P-01", "P-01"), name("e|사업|P-01", "방문 건강 관리")));

        assertThat(found).hasSize(1);
        assertThat(found.get(0).method()).isEqualTo(LinkMatcher.Method.IDENTIFIER);
        assertThat(found.get(0).fragmentSeq()).isEqualTo(2);
        assertThat(found.get(0).start()).isZero();
    }

    @Test
    void 같은_값을_가진_개체가_둘이면_정하지_않고_후보를_모두_든다() {
        List<DocumentFragment> fragments = List.of(fragment(1, "건강 교육 사업을 점검한다"));

        List<LinkMatcher.Match> found = LinkMatcher.match(fragments, List.of(name("e|사업|P-08", "건강 교육"), name("e|사업|P-03", "건강 교육")));

        assertThat(found).hasSize(1);
        assertThat(found.get(0).entityId()).isNull();
        assertThat(found.get(0).candidates()).containsExactly("e|사업|P-03", "e|사업|P-08");
        assertThat(found.get(0).matchedText()).isEqualTo("건강 교육");
    }

    @Test
    void 한_자리에서는_가장_긴_값만_일치이고_따로_나온_짧은_값은_거기서_찾는다() {
        List<LinkMatcher.Candidate> candidates = List.of(key("e|P-01", "P-01"), key("e|P-01-A", "P-01-A"), name("e|N", "01-A"));

        // 긴 키만 적힌 글: 짧은 키와, 그 안에 든 값은 찾지 않는다.
        List<LinkMatcher.Match> onlyLong = LinkMatcher.match(List.of(fragment(1, "사업 P-01-A 를 본다")), candidates);
        assertThat(onlyLong).extracting(LinkMatcher.Match::entityId).containsExactly("e|P-01-A");

        // 짧은 키가 다른 자리에 따로 나오면 거기서 찾는다.
        List<LinkMatcher.Match> both = LinkMatcher.match(List.of(fragment(1, "사업 P-01-A 와 P-01 을 본다")), candidates);
        assertThat(both).extracting(LinkMatcher.Match::entityId).containsExactly("e|P-01-A", "e|P-01");
        assertThat(both.get(1).start()).isEqualTo(12);
    }

    @Test
    void 한_개체의_식별자가_다른_개체의_이름과_같으면_정하지_않는다() {
        List<DocumentFragment> fragments = List.of(fragment(1, "ABC-1 을 점검한다"));

        List<LinkMatcher.Match> found = LinkMatcher.match(fragments, List.of(name("e|다른것", "ABC-1"), key("e|ABC-1", "ABC-1")));

        assertThat(found).hasSize(1);
        assertThat(found.get(0).entityId()).isNull();
        assertThat(found.get(0).candidates()).containsExactly("e|ABC-1", "e|다른것");
        assertThat(found.get(0).method()).isEqualTo(LinkMatcher.Method.IDENTIFIER);
        // 한 개체의 키와 이름이 같은 것은 그 개체 하나다.
        assertThat(LinkMatcher.match(fragments, List.of(name("e|ABC-1", "ABC-1"), key("e|ABC-1", "ABC-1"))))
            .extracting(LinkMatcher.Match::entityId).containsExactly("e|ABC-1");
        // 식별자로 정한 개체는 겹치는 이름의 후보에 남아도 다시 정하지 않는다. 앞뒤 빈칸만 다른 값은 같은 값이다.
        assertThat(LinkMatcher.match(List.of(fragment(1, "P-01 건강 교육")), List.of(key("e|P-01", "P-01"), name("e|P-01", " 건강 교육 "),
                name("e|P-02", "건강 교육")))).extracting(LinkMatcher.Match::entityId).containsExactly("e|P-01", null);
    }

    @Test
    void 풀어_쓴_한글의_값도_모아_쓴_글에서_찾는다() {
        String decomposed = java.text.Normalizer.normalize("건강 교육", java.text.Normalizer.Form.NFD);
        assertThat(decomposed).isNotEqualTo("건강 교육");
        assertThat(LinkMatcher.match(List.of(fragment(1, "건강 교육 사업")), List.of(name("e|P-03", decomposed))))
            .extracting(LinkMatcher.Match::entityId).containsExactly("e|P-03");
    }

    @Test
    void 빈_것과_짧은_값과_없는_값은_찾지_않는다() {
        assertThat(LinkMatcher.match(List.of(), List.of(key("e|사업|P-01", "P-01")))).isEmpty();
        assertThat(LinkMatcher.match(List.of(fragment(1, "P-01")), List.of())).isEmpty();
        assertThat(LinkMatcher.match(List.of(fragment(1, "가 A 1")), List.of(key("e|x|가", "가"), key("e|x|A", "A"), key("e|x|빈", " "),
                new LinkMatcher.Candidate("e|x|없", LinkMatcher.Method.NAME, "이름", null)))).isEmpty();
        assertThat(LinkMatcher.match(List.of(fragment(1, "다른 글")), List.of(key("e|사업|P-01", "P-01")))).isEmpty();
    }
}
