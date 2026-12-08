package com.altumlab.tabnit.document;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;

import org.junit.jupiter.api.Test;

/** Pack 의 문서 통합의 선언 (documents.ttl)을 읽는 것 (D6 9-1절). 저장소 없이 본다. 이름은 모두 지어낸 것이다. */
class BindingReaderTest {

    private static final String HEAD = """
            @prefix doc: <urn:tabnit:documents#> .
            @prefix ex:  <urn:tabnit:pack:made-up:> .
            """;

    private static final String GOOD = HEAD + """
            ex:절차서묶음 a doc:Binding ;
                doc:documentType ex:절차서 ;
                doc:inputSource "procedure-links" ;
                doc:titleProperty ex:절차서제목 ;
                doc:revisionProperty ex:개정번호 ;
                doc:target [ doc:entityType ex:사업 ; doc:relationType ex:절차서가다룸 ; doc:identifier doc:entityKey ; doc:name ex:사업명 ] ;
                doc:target [ doc:entityType ex:기관 ; doc:relationType ex:절차서가기관을다룸 ; doc:identifier ex:기관부호 , doc:entityKey ] .
            """;

    @Test
    void 선언을_읽으면_이름은_주소의_앞머리를_뗀_것이고_차례가_정해져_있다() {
        List<DocumentBinding> bindings = BindingReader.read(GOOD, "made-up");

        assertThat(bindings).hasSize(1);
        DocumentBinding binding = bindings.get(0);
        assertThat(binding.documentType()).isEqualTo("절차서");
        assertThat(binding.inputSource()).isEqualTo("procedure-links");
        assertThat(binding.titleProperty()).isEqualTo("절차서제목");
        assertThat(binding.revisionProperty()).isEqualTo("개정번호");
        // 가리킬 유형은 이름의 글자 코드 순이다.
        assertThat(binding.targets()).extracting(DocumentBinding.Target::entityType).containsExactly("기관", "사업");
        assertThat(binding.targets().get(0).identifiers()).containsExactly(DocumentBinding.ENTITY_KEY, "기관부호");
        assertThat(binding.targets().get(0).names()).isEmpty();
        assertThat(binding.targets().get(1).relationType()).isEqualTo("절차서가다룸");
        assertThat(binding.targets().get(1).names()).containsExactly("사업명");
        // 두 번 읽어도 같다. 선언이 없는 글은 비어 있다.
        assertThat(BindingReader.read(GOOD, "made-up")).isEqualTo(bindings);
        assertThat(BindingReader.read(HEAD, "made-up")).isEmpty();
    }

    @Test
    void 틀린_선언은_어느_항목이_왜_틀렸는지를_모두_알린다() {
        // 문법이 틀렸다.
        assertThatThrownBy(() -> BindingReader.read(HEAD + "ex:묶음 a doc:Binding ; doc:documentType", "made-up"))
            .isInstanceOfSatisfying(BindingInvalidException.class, e -> assertThat(e.problems().get(0).message()).contains("Turtle"));
        // 빠진 항목 여럿: 한꺼번에 알린다.
        assertThatThrownBy(() -> BindingReader.read(HEAD + "ex:묶음 a doc:Binding .", "made-up"))
            .isInstanceOfSatisfying(BindingInvalidException.class, e -> {
                assertThat(e.problems()).extracting(BindingInvalidException.Problem::item).containsOnly("묶음");
                assertThat(e.problems()).extracting(BindingInvalidException.Problem::message)
                    .anyMatch(message -> message.contains("doc:documentType")).anyMatch(message -> message.contains("doc:titleProperty"))
                    .anyMatch(message -> message.contains("doc:inputSource")).anyMatch(message -> message.contains("doc:target"));
            });
        // 다른 Pack 의 주소, 식별자가 없는 가리킬 유형, 같은 유형 둘.
        assertThatThrownBy(() -> BindingReader.read(GOOD, "other-pack")).isInstanceOfSatisfying(BindingInvalidException.class,
                e -> assertThat(e.problems()).extracting(BindingInvalidException.Problem::message)
                    .anyMatch(message -> message.contains("doc:documentType") && message.contains("주소"))
                    .anyMatch(message -> message.contains("doc:relationType") && message.contains("urn:tabnit:pack:other-pack:")));
        assertThatThrownBy(() -> BindingReader.read(HEAD + """
                ex:묶음 a doc:Binding ; doc:documentType ex:절차서 ; doc:inputSource "x" ; doc:titleProperty ex:제목 ;
                    doc:target [ doc:entityType ex:사업 ; doc:relationType ex:다룸 ] ;
                    doc:target [ doc:entityType ex:사업 ; doc:relationType ex:또다룸 ; doc:identifier doc:entityKey ] .
                """, "made-up")).isInstanceOfSatisfying(BindingInvalidException.class,
                        e -> assertThat(e.problems()).extracting(BindingInvalidException.Problem::message)
                            .anyMatch(message -> message.contains("doc:identifier")).anyMatch(message -> message.contains("두 번")));
        // 모르는 속성 (오타)은 조용히 지나가지 않는다.
        assertThatThrownBy(() -> BindingReader.read(GOOD.replace("doc:name ex:사업명", "doc:nmae ex:사업명"), "made-up"))
            .isInstanceOfSatisfying(BindingInvalidException.class, e -> assertThat(e.problems()).extracting(BindingInvalidException.Problem::message)
                .anyMatch(message -> message.contains("doc:nmae")));
        // 같은 문서 유형의 선언 둘.
        assertThatThrownBy(() -> BindingReader.read(GOOD + """
                ex:또묶음 a doc:Binding ; doc:documentType ex:절차서 ; doc:inputSource "y" ; doc:titleProperty ex:제목 ;
                    doc:target [ doc:entityType ex:사업 ; doc:relationType ex:다룸 ; doc:identifier doc:entityKey ] .
                """, "made-up")).isInstanceOfSatisfying(BindingInvalidException.class,
                        e -> assertThat(e.problems()).extracting(BindingInvalidException.Problem::message).anyMatch(message -> message.contains("둘")));
    }
}
