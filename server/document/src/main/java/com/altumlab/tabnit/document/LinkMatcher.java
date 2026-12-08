package com.altumlab.tabnit.document;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.TreeSet;

/**
 * 조각의 글에서 개체를 찾는다: 식별자와 이름의 일치 (기능 6-4, D3 8-1절, D2 AD-596).
 *
 * <p>찾는 것은 부르는 쪽이 준 후보의 값이다 (그 개정의 유효 시작일에 유효한 개체의 키와 속성 값). 값이 글에 글자 그대로
 * 나오면 일치다. 모델을 쓰지 않는다: 같은 조각과 같은 후보면 같은 제안이 같은 차례로 나온다.
 *
 * <p>일치의 규칙:
 * <ul>
 * <li>값의 앞뒤가 영문자나 숫자와 붙어 있으면 일치가 아니다 ("P-01" 은 "P-010" 이나 "XP-01" 안에서 찾지 않는다). 한글과
 * 붙는 것은 일치다 ("P-01을").
 * <li>두 글자가 안 되는 값은 찾지 않는다 (너무 흔하다).
 * <li>한 개체를 여러 곳에서 찾으면 처음 찾은 곳 하나만 제안으로 둔다. 식별자의 일치가 이름의 일치보다 먼저다.
 * <li><b>같은 값을 가진 개체가 둘 이상이면 정하지 않는다</b>: 후보를 모두 든 제안 하나로 두고 사람이 고른다.
 * </ul>
 */
public final class LinkMatcher {

    /** 찾을 값의 길이의 아래 한도 (코드 포인트). */
    static final int MIN_VALUE_LENGTH = 2;

    private LinkMatcher() {
    }

    /**
     * 찾을 후보 하나: 어느 개체의 어느 값인가.
     *
     * @param method 식별자인가 이름인가
     * @param attribute 그 값의 속성의 이름. 개체의 키면 {@link DocumentBinding#ENTITY_KEY}
     */
    public record Candidate(String entityId, Method method, String attribute, String value) {
    }

    /** 찾은 방법. */
    public enum Method {
        IDENTIFIER, NAME
    }

    /**
     * 찾은 것 하나.
     *
     * @param entityId 가리킨다고 본 개체. 같은 값의 개체가 여럿이라 정하지 못했으면 null
     * @param candidates 정하지 못했을 때의 후보의 개체들. 식별자의 글자 코드 순. 정했으면 비어 있다
     * @param fragmentSeq 근거 위치: 조각의 차례
     * @param start 그 조각의 글에서 값이 시작하는 자리 (0 부터)
     * @param end 끝나는 자리 (제외)
     */
    public record Match(String entityId, List<String> candidates, Method method, String attribute, String matchedText, int fragmentSeq,
            int start, int end) {

        public Match {
            candidates = List.copyOf(candidates);
        }
    }

    /**
     * @return 찾은 것들. 조각의 차례, 그 안의 자리, 개체의 식별자의 순이다
     */
    public static List<Match> match(List<DocumentFragment> fragments, List<Candidate> candidates) {
        // 값마다 그 값을 가진 개체들을 모은다 (방법과 속성마다 따로). 차례를 정해 둔다.
        Map<String, TreeSet<String>> byValue = new TreeMap<>();
        Map<String, Candidate> sample = new TreeMap<>();
        for (Candidate candidate : candidates) {
            if (candidate.value() == null || candidate.value().strip().codePointCount(0, candidate.value().strip().length()) < MIN_VALUE_LENGTH) {
                continue;
            }
            String value = candidate.value().strip();
            // 식별자가 이름보다 먼저 오게 열쇠를 짓는다.
            String key = (candidate.method() == Method.IDENTIFIER ? "0" : "1") + "\u0000" + value;
            byValue.computeIfAbsent(key, ignored -> new TreeSet<>()).add(candidate.entityId());
            sample.putIfAbsent(key, new Candidate(candidate.entityId(), candidate.method(), candidate.attribute(), value));
        }
        TreeSet<String> values = new TreeSet<>();
        for (Candidate candidate : sample.values()) {
            values.add(candidate.value());
        }
        Map<String, Match> firsts = firsts(fragments, values);
        List<Match> found = new ArrayList<>();
        TreeSet<String> settled = new TreeSet<>();
        TreeSet<String> unsettled = new TreeSet<>();
        // 식별자를 모두 본 뒤에 이름을 본다: 열쇠의 차례가 그렇다.
        for (Map.Entry<String, TreeSet<String>> entry : byValue.entrySet()) {
            Candidate candidate = sample.get(entry.getKey());
            TreeSet<String> entities = entry.getValue();
            // 이미 정한 개체만 가진 값은 다시 찾지 않는다.
            if (settled.containsAll(entities)) {
                continue;
            }
            Match first = firsts.get(candidate.value());
            if (first == null) {
                continue;
            }
            if (entities.size() == 1) {
                String entityId = entities.first();
                settled.add(entityId);
                found.add(new Match(entityId, List.of(), candidate.method(), candidate.attribute(), candidate.value(), first.fragmentSeq(),
                        first.start(), first.end()));
            }
            else if (unsettled.add(String.join("\n", entities))) {
                found.add(new Match(null, List.copyOf(entities), candidate.method(), candidate.attribute(), candidate.value(),
                        first.fragmentSeq(), first.start(), first.end()));
            }
        }
        // 후보 가운데 이미 다른 길로 정한 개체만 남은 "정하지 못한 것"은 그대로 둔다: 사람이 본다.
        found.sort(Comparator.comparingInt(Match::fragmentSeq).thenComparingInt(Match::start)
            .thenComparing(match -> match.entityId() == null ? String.join("\n", match.candidates()) : match.entityId()));
        return List.copyOf(found);
    }

    /**
     * 값마다 처음 나오는 곳. 글을 한 번만 훑는다: 값을 앞의 두 글자로 묶어 두고, 글의 자리마다 그 묶음의 값만 견준다 (값이
     * 많은 Pack 에서 값마다 글을 다시 훑지 않는다). 나오지 않는 값은 없다.
     */
    private static Map<String, Match> firsts(List<DocumentFragment> fragments, TreeSet<String> values) {
        Map<String, List<String>> byHead = new TreeMap<>();
        for (String value : values) {
            byHead.computeIfAbsent(value.substring(0, 2), ignored -> new ArrayList<>()).add(value);
        }
        Map<String, Match> firsts = new TreeMap<>();
        for (DocumentFragment fragment : fragments) {
            String text = fragment.text();
            for (int at = 0; at + 2 <= text.length() && firsts.size() < values.size(); at++) {
                List<String> bucket = byHead.get(text.substring(at, at + 2));
                if (bucket == null || joined(text, at - 1)) {
                    continue;
                }
                for (String value : bucket) {
                    int end = at + value.length();
                    if (!firsts.containsKey(value) && text.startsWith(value, at) && !joined(text, end)) {
                        firsts.put(value, new Match(null, List.of(), Method.IDENTIFIER, null, value, fragment.seq(), at, end));
                    }
                }
            }
        }
        return firsts;
    }

    /** 그 자리의 글자가 영문자나 숫자인가: 값과 붙어 다른 낱말을 이룬다. */
    private static boolean joined(String text, int index) {
        if (index < 0 || index >= text.length()) {
            return false;
        }
        char c = text.charAt(index);
        return (c >= 'A' && c <= 'Z') || (c >= 'a' && c <= 'z') || (c >= '0' && c <= '9');
    }
}
