package com.altumlab.tabnit.document;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.TreeSet;

import org.apache.jena.rdf.model.Model;
import org.apache.jena.rdf.model.ModelFactory;
import org.apache.jena.rdf.model.Property;
import org.apache.jena.rdf.model.RDFNode;
import org.apache.jena.rdf.model.Resource;
import org.apache.jena.rdf.model.Statement;
import org.apache.jena.riot.Lang;
import org.apache.jena.riot.RDFParser;
import org.apache.jena.riot.RiotException;
import org.apache.jena.riot.system.ErrorHandlerFactory;
import org.apache.jena.vocabulary.RDF;

/**
 * Pack 의 문서 통합의 선언 (D6 9-1절 {@code documents.ttl})을 읽는다. 엔진은 이 파일을 읽지 않는다 (D2 AD-599).
 *
 * <p>모양만 본다 (있어야 하는 항목, 하나여야 하는 항목, 그 Pack 의 주소인가). 적은 이름이 Pack 의 정의에 있는지는 부르는
 * 쪽이 본다. 틀린 곳은 모두 모아 알린다. 같은 글이면 같은 결과다: 선언은 문서 유형의 글자 코드 순으로 돌려준다.
 */
public final class BindingReader {

    /** 문서 통합의 어휘의 주소. 엔진의 어휘 (tabnit:)와 따로다. */
    static final String VOCAB = "urn:tabnit:documents#";

    /** Pack 의 정의의 주소의 앞머리. 뒤에 Pack 의 식별자와 쌍점이 온다 (D6 3절). */
    private static final String PACK_ADDRESS = "urn:tabnit:pack:";

    /** 선언에 쓸 수 있는 속성. 글자 코드 순. */
    private static final TreeSet<String> KNOWN = new TreeSet<>(List.of("documentType", "entityType", "identifier", "inputSource", "name",
            "relationType", "revisionProperty", "target", "titleProperty"));

    private BindingReader() {
    }

    /**
     * @param turtle 선언의 글 (Turtle)
     * @param packId 그 Pack 의 식별자. 선언이 가리키는 것은 모두 이 Pack 의 주소여야 한다
     * @return 선언들. 문서 유형의 글자 코드 순. 선언이 하나도 없으면 비어 있다
     * @throws BindingInvalidException 문법이 틀렸거나 항목이 틀렸을 때
     */
    public static List<DocumentBinding> read(String turtle, String packId) {
        Model model = ModelFactory.createDefaultModel();
        try {
            RDFParser.fromString(turtle, Lang.TURTLE).errorHandler(ErrorHandlerFactory.errorHandlerStrictNoLogging).parse(model);
        }
        catch (StackOverflowError e) {
            throw new BindingInvalidException(List.of(new BindingInvalidException.Problem("documents.ttl",
                    "묶음이 너무 깊게 겹쳐 있어 읽지 못했습니다. [ … ] 안에 [ … ] 를 겹쳐 적지 마세요.")));
        }
        catch (RiotException e) {
            // 문구에는 줄과 칸이 있다 (올린 글의 조각은 싣지 않는다: 그 글은 Pack 을 쓰는 사람의 것이다).
            throw new BindingInvalidException(List.of(new BindingInvalidException.Problem("documents.ttl",
                    "Turtle 문법이 틀렸습니다: " + e.getMessage() + ". 그 줄을 고치세요.")));
        }
        String prefix = PACK_ADDRESS + packId + ":";
        List<BindingInvalidException.Problem> problems = new ArrayList<>();
        List<DocumentBinding> bindings = new ArrayList<>();
        List<Resource> subjects = model.listSubjectsWithProperty(RDF.type, model.createResource(VOCAB + "Binding")).toList();
        subjects.sort(Comparator.comparing(resource -> resource.isURIResource() ? resource.getURI() : ""));
        for (Resource subject : subjects) {
            String item = subject.isURIResource() && subject.getURI().startsWith(prefix) ? subject.getURI().substring(prefix.length())
                    : "(이름 없는 선언)";
            String documentType = name(model, subject, "documentType", prefix, item, true, problems);
            String titleProperty = name(model, subject, "titleProperty", prefix, item, true, problems);
            String revisionProperty = name(model, subject, "revisionProperty", prefix, item, false, problems);
            String inputSource = literal(model, subject, "inputSource", item, problems);
            List<DocumentBinding.Target> targets = new ArrayList<>();
            for (Statement statement : subject.listProperties(property(model, "target")).toList()) {
                if (!statement.getObject().isResource()) {
                    problems.add(new BindingInvalidException.Problem(item, "doc:target 은 [ … ] 의 묶음이어야 합니다."));
                    continue;
                }
                Resource target = statement.getObject().asResource();
                String entityType = name(model, target, "entityType", prefix, item, true, problems);
                String relationType = name(model, target, "relationType", prefix, item, true, problems);
                TreeSet<String> identifiers = new TreeSet<>();
                for (Statement one : target.listProperties(property(model, "identifier")).toList()) {
                    RDFNode value = one.getObject();
                    if (value.isURIResource() && value.asResource().getURI().equals(VOCAB + "entityKey")) {
                        identifiers.add(DocumentBinding.ENTITY_KEY);
                    }
                    else {
                        String attribute = local(value, prefix, item, "doc:identifier", problems);
                        if (attribute != null) {
                            identifiers.add(attribute);
                        }
                    }
                }
                TreeSet<String> names = new TreeSet<>();
                for (Statement one : target.listProperties(property(model, "name")).toList()) {
                    String attribute = local(one.getObject(), prefix, item, "doc:name", problems);
                    if (attribute != null) {
                        names.add(attribute);
                    }
                }
                if (identifiers.isEmpty()) {
                    problems.add(new BindingInvalidException.Problem(item, "doc:target 에 doc:identifier 가 없습니다. 글에서 개체를 찾을"
                            + " 것을 하나 이상 적으세요 (개체의 키는 doc:entityKey)."));
                }
                if (entityType != null && relationType != null) {
                    targets.add(new DocumentBinding.Target(entityType, relationType, List.copyOf(identifiers), List.copyOf(names)));
                }
            }
            if (targets.isEmpty()) {
                problems.add(new BindingInvalidException.Problem(item, "doc:target 이 없습니다. 가리킬 개체의 유형을 하나 이상 적으세요."));
            }
            targets.sort(Comparator.comparing(DocumentBinding.Target::entityType).thenComparing(DocumentBinding.Target::relationType));
            for (int i = 1; i < targets.size(); i++) {
                if (targets.get(i).entityType().equals(targets.get(i - 1).entityType())) {
                    problems.add(new BindingInvalidException.Problem(item, "가리킬 개체의 유형 " + targets.get(i).entityType()
                            + " 을(를) 두 번 적었습니다. 유형마다 doc:target 을 하나만 적으세요."));
                }
            }
            if (documentType != null && titleProperty != null && inputSource != null) {
                bindings.add(new DocumentBinding(documentType, inputSource, titleProperty, revisionProperty, targets));
            }
        }
        bindings.sort(Comparator.comparing(DocumentBinding::documentType));
        for (int i = 1; i < bindings.size(); i++) {
            if (bindings.get(i).documentType().equals(bindings.get(i - 1).documentType())) {
                problems.add(new BindingInvalidException.Problem(bindings.get(i).documentType(), "문서 유형 " + bindings.get(i).documentType()
                        + " 의 선언이 둘입니다. 문서 유형마다 doc:Binding 을 하나만 적으세요."));
            }
        }
        // 모르는 doc: 의 속성은 오타다: 조용히 지나가면 적은 것이 쓰이지 않는다.
        TreeSet<String> unknown = new TreeSet<>();
        for (Statement statement : model.listStatements().toList()) {
            String uri = statement.getPredicate().getURI();
            if (uri.startsWith(VOCAB) && !KNOWN.contains(uri.substring(VOCAB.length()))) {
                unknown.add(uri.substring(VOCAB.length()));
            }
        }
        for (String name : unknown) {
            problems.add(new BindingInvalidException.Problem("documents.ttl", "doc:" + name + " 은(는) 없는 속성입니다. 쓸 수 있는 것: "
                    + String.join(", ", KNOWN.stream().map(one -> "doc:" + one).toList()) + "."));
        }
        if (!problems.isEmpty()) {
            // 이름 없는 묶음의 차례는 읽을 때마다 다를 수 있다: 문제의 차례를 글자로 정한다.
            problems.sort(Comparator.comparing(BindingInvalidException.Problem::item).thenComparing(BindingInvalidException.Problem::message));
            throw new BindingInvalidException(problems.stream().distinct().toList());
        }
        return List.copyOf(bindings);
    }

    private static Property property(Model model, String name) {
        return model.createProperty(VOCAB + name);
    }

    /** 그 항목이 가리키는 이 Pack 의 정의의 이름. 하나여야 한다. */
    private static String name(Model model, Resource subject, String property, String prefix, String item, boolean required,
            List<BindingInvalidException.Problem> problems) {
        List<Statement> found = subject.listProperties(property(model, property)).toList();
        if (found.isEmpty()) {
            if (required) {
                problems.add(new BindingInvalidException.Problem(item, "doc:" + property + " 이(가) 없습니다. 반드시 적으세요."));
            }
            return null;
        }
        if (found.size() > 1) {
            problems.add(new BindingInvalidException.Problem(item, "doc:" + property + " 을(를) 두 번 적었습니다. 하나만 적으세요."));
            return null;
        }
        return local(found.get(0).getObject(), prefix, item, "doc:" + property, problems);
    }

    /** 그 값이 이 Pack 의 주소이면 앞머리를 뗀 이름. 아니면 문제로 적고 null. */
    private static String local(RDFNode value, String prefix, String item, String what, List<BindingInvalidException.Problem> problems) {
        if (!value.isURIResource() || !value.asResource().getURI().startsWith(prefix) || value.asResource().getURI().length() == prefix.length()) {
            problems.add(new BindingInvalidException.Problem(item, what + " 의 값이 이 Pack 의 정의의 주소가 아닙니다 (" + prefix
                    + " 로 시작해야 합니다). 온톨로지에 적은 그 이름을 적으세요."));
            return null;
        }
        return value.asResource().getURI().substring(prefix.length());
    }

    private static String literal(Model model, Resource subject, String property, String item, List<BindingInvalidException.Problem> problems) {
        List<Statement> found = subject.listProperties(property(model, property)).toList();
        if (found.size() != 1 || !found.get(0).getObject().isLiteral() || found.get(0).getObject().asLiteral().getLexicalForm().isBlank()) {
            problems.add(new BindingInvalidException.Problem(item, "doc:" + property + " 은(는) 따옴표 안의 글자 하나여야 합니다 (입력 자료의"
                    + " 식별자). 하나만 적으세요."));
            return null;
        }
        return found.get(0).getObject().asLiteral().getLexicalForm();
    }
}
