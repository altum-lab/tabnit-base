package com.altumlab.tabnit.assist;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 모델의 글을 읽은 자료와 대조한다 (D2 AD-624, 설계 문서 3-4절 "대조의 규칙", 카드 N-04).
 *
 * <p>글에서 값 (날짜, 수, 식별자 꼴의 글자, 따옴표 안의 글)을 뽑아, 읽은 자료의 글에 있는지 본다. 없는 값이 하나라도 있으면
 * 부른 쪽이 그 글을 버린다: 지어낸 값이 화면에 나가지 않게 한다. 모델을 부르지 않는다: 같은 글과 같은 자료에는 같은 판정이다.
 *
 * <p><b>보지 못하는 것</b>: 따옴표 없이 적은 이름, 값 사이의 관계를 틀리게 푼 말. 그것은 화면이 함께 보이는 자료로 사람이
 * 확인한다.
 */
public final class Grounding {

    /** 2026-03-01, 2026-3-1. */
    private static final Pattern ISO_DATE = Pattern.compile("(?<![0-9])([0-9]{4})-([0-9]{1,2})-([0-9]{1,2})(?![0-9])");

    /** 2026년 3월 1일. */
    private static final Pattern WORD_DATE = Pattern.compile("(?<![0-9])([0-9]{4})\\s*년\\s*([0-9]{1,2})\\s*월\\s*([0-9]{1,2})\\s*일");

    /** 따옴표 안의 글. 한 줄 안에서, 200 자까지. */
    private static final Pattern QUOTED = Pattern
        .compile("\"([^\"\\n]{1,200})\"|“([^”\\n]{1,200})”|'([^'\\n]{1,200})'|‘([^’\\n]{1,200})’|「([^」\\n]{1,200})」|『([^』\\n]{1,200})』");

    /** 영어 글자와 숫자와 이음표 따위가 이어진 토막. 식별자의 후보다. */
    private static final Pattern TOKEN = Pattern.compile("[A-Za-z0-9][A-Za-z0-9_\\-|\\\\./:]*");

    /** 수. 천의 자리의 쉼표와 소수점을 받는다. */
    private static final Pattern NUMBER = Pattern.compile("(?<![A-Za-z0-9_\\-|\\\\.])[0-9]{1,3}(?:,[0-9]{3})+(?:\\.[0-9]+)?(?![A-Za-z0-9_\\-|\\\\])"
            + "|(?<![A-Za-z0-9_\\-|\\\\.,])[0-9]+(?:\\.[0-9]+)?(?![A-Za-z0-9_\\-|\\\\])");

    /** 줄 머리의 차례 번호 (1. 2) 따위). 값이 아니다. */
    private static final Pattern LIST_MARKER = Pattern.compile("(?m)^(\\s*)[0-9]{1,2}[.)](?=\\s)");

    private Grounding() {
    }

    /**
     * 글에 든 값 가운데 자료에 없는 것. 글에 나온 차례이고 같은 값은 한 번만 든다. 비어 있으면 모두 자료에 있다.
     *
     * @param text 모델의 글
     * @param material 견줄 글들: 읽은 자료의 값, 물음, 화면이 준 값
     */
    public static List<String> unverified(String text, Collection<String> material) {
        String body = normal(text);
        StringBuilder joined = new StringBuilder();
        for (String one : material) {
            if (one != null) {
                joined.append(normal(one)).append('\n');
            }
        }
        String ground = joined.toString();
        String groundTight = tight(ground);
        Set<String> groundDates = dates(ground);
        Set<String> groundNumbers = numbers(strip(ground, ISO_DATE, WORD_DATE));
        Set<String> missing = new LinkedHashSet<>();

        // 따옴표 안의 글: 자료에 그대로 (빈칸의 차이는 넘긴다) 있어야 한다.
        Matcher quoted = QUOTED.matcher(body);
        while (quoted.find()) {
            String inside = null;
            for (int group = 1; group <= quoted.groupCount() && inside == null; group++) {
                inside = quoted.group(group);
            }
            if (inside != null && !inside.isBlank() && !groundTight.contains(tight(inside))) {
                missing.add(inside.strip());
            }
        }
        // 날짜: 적는 꼴이 달라도 같은 날이면 된다.
        for (String date : dates(body)) {
            if (!groundDates.contains(date)) {
                missing.add(date);
            }
        }
        String rest = LIST_MARKER.matcher(strip(body, ISO_DATE, WORD_DATE)).replaceAll("$1");
        // 식별자 꼴의 글자: 숫자나 이음표가 든 영어 토막. 자료에 그대로 있어야 한다.
        Matcher token = TOKEN.matcher(rest);
        StringBuilder withoutTokens = new StringBuilder();
        int from = 0;
        while (token.find()) {
            String found = trimmed(token.group());
            // 0 으로 시작하는 숫자만의 토막 (0003)은 수가 아니라 번호다: 식별자로 본다.
            boolean plainNumber = found.matches("[0-9]+(?:[.,][0-9]+)*") && !found.matches("0[0-9]+");
            boolean identifier = !plainNumber && found.chars().anyMatch(c -> Character.isDigit(c) || c == '-' || c == '_' || c == '|' || c == '\\');
            if (identifier) {
                if (!ground.contains(found)) {
                    missing.add(found);
                }
                withoutTokens.append(rest, from, token.start()).append(' ');
                from = token.end();
            }
        }
        withoutTokens.append(rest.substring(from));
        // 수: 자료에 같은 수가 있어야 한다.
        for (String number : numbers(withoutTokens.toString())) {
            if (!groundNumbers.contains(number)) {
                missing.add(number);
            }
        }
        return List.copyOf(missing);
    }

    private static String normal(String text) {
        return Normalizer.normalize(text, Normalizer.Form.NFC);
    }

    /** 빈칸을 모두 뺀 글. 따옴표의 글을 견줄 때 줄 바꿈과 빈칸의 차이를 넘긴다. */
    private static String tight(String text) {
        return text.replaceAll("\\s+", "");
    }

    /** 토막의 끝에 붙은 문장 부호를 뗀다 (G-01. 의 마침표). */
    private static String trimmed(String token) {
        int end = token.length();
        while (end > 1 && ".:/-".indexOf(token.charAt(end - 1)) >= 0) {
            end--;
        }
        return token.substring(0, end);
    }

    private static String strip(String text, Pattern... patterns) {
        String left = text;
        for (Pattern pattern : patterns) {
            left = pattern.matcher(left).replaceAll(" ");
        }
        return left;
    }

    /** 글에 든 날짜들. YYYY-MM-DD 로 고쳐 적는다. 글에 나온 차례다. */
    private static Set<String> dates(String text) {
        List<int[]> found = new ArrayList<>();
        for (Pattern pattern : new Pattern[] { ISO_DATE, WORD_DATE }) {
            Matcher matcher = pattern.matcher(text);
            while (matcher.find()) {
                found.add(new int[] { matcher.start(), Integer.parseInt(matcher.group(1)), Integer.parseInt(matcher.group(2)),
                        Integer.parseInt(matcher.group(3)) });
            }
        }
        found.sort((a, b) -> Integer.compare(a[0], b[0]));
        Set<String> dates = new LinkedHashSet<>();
        for (int[] one : found) {
            dates.add(String.format("%04d-%02d-%02d", one[1], one[2], one[3]));
        }
        return dates;
    }

    /** 글에 든 수들. 쉼표를 빼고, 소수의 끝의 0 을 뺀다 (10.0 과 10 은 같다). 글에 나온 차례다. */
    private static Set<String> numbers(String text) {
        Set<String> numbers = new LinkedHashSet<>();
        Matcher matcher = NUMBER.matcher(text);
        while (matcher.find()) {
            String number = matcher.group().replace(",", "");
            if (number.contains(".")) {
                number = number.replaceAll("0+$", "").replaceAll("\\.$", "");
            }
            // 0 으로 시작하는 것 (0003)은 번호다: 수로 세지 않는다 (자료의 번호 0003 이 수 3 이 되지 않게 한다).
            if (!number.matches("0[0-9].*")) {
                numbers.add(number);
            }
        }
        return numbers;
    }
}
