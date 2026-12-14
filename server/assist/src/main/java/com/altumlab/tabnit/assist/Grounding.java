package com.altumlab.tabnit.assist;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.function.IntPredicate;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 모델의 글을 읽은 자료와 대조한다 (D2 AD-624, 설계 문서 3-4절 "대조의 규칙", 카드 N-09).
 *
 * <p>글에서 값 (날짜, 수, 식별자 꼴의 글자, 따옴표 안의 글)을 뽑아, 읽은 자료의 값에 있는지 본다. 없는 값이 하나라도 있으면
 * 부른 쪽이 그 글을 버린다: 지어낸 값이 화면에 나가지 않게 한다. 모델을 부르지 않는다: 같은 글과 같은 자료에는 같은 판정이다.
 *
 * <p><b>의심스러우면 걸리는 쪽이다</b>: 맞는 글을 버리는 것은 괜찮고 (자료는 그대로 보인다), 틀린 값을 지나가게 하는 것은 안
 * 된다. 값은 통째로 견준다: 자료의 값의 한 토막 (A-17 의 A-1, 1234 의 123)은 그 값이 아니다. 자료의 값은 하나씩 따로 견준다:
 * 두 값을 이어야 맞는 글은 자료에 없는 글이다.
 *
 * <p><b>보지 못하는 것</b>: 따옴표 없이 적은 이름, 값 사이의 관계를 틀리게 푼 말, 숫자가 아닌 글자로 적은 수. 그것은 화면이
 * 함께 보이는 자료로 사람이 확인한다.
 */
public final class Grounding {

    /** 2026-03-01, 2026.3.1, 2026/03/01. */
    private static final Pattern FULL_DATE = Pattern.compile("(?<![0-9])([0-9]{4})([-./])([0-9]{1,2})\\2([0-9]{1,2})(?![0-9])");

    /** 2026년 3월 1일. */
    private static final Pattern WORD_DATE = Pattern.compile("(?<![0-9])([0-9]{4})\\s*년\\s*([0-9]{1,2})\\s*월\\s*([0-9]{1,2})\\s*일");

    /** 해가 없는 날: 3월 1일. 자료의 어느 날짜의 달과 날이어야 한다. */
    private static final Pattern MONTH_DAY = Pattern.compile("(?<![0-9])([0-9]{1,2})\\s*월\\s*([0-9]{1,2})\\s*일");

    /** 따옴표 안의 글. 한 줄 안에서, 200 자까지. */
    private static final Pattern QUOTED = Pattern
        .compile("\"([^\"\\n]{1,200})\"|“([^”\\n]{1,200})”|'([^'\\n]{1,200})'|‘([^’\\n]{1,200})’|「([^」\\n]{1,200})」|『([^』\\n]{1,200})』");

    /** 천의 자리에 쉼표를 찍은 수: 1,000 과 12,345.5. */
    private static final Pattern GROUPED_NUMBER = Pattern.compile("(?<![0-9,.])[0-9]{1,3}(?:,[0-9]{3})+(?:\\.[0-9]+)?(?![0-9])");

    /** 영어 글자와 숫자와 이음표 따위가 이어진 토막. 식별자나 수의 후보다. */
    private static final Pattern TOKEN = Pattern.compile("[A-Za-z0-9][A-Za-z0-9_\\-|\\\\./:]*");

    /** 줄 머리의 차례 번호 (1. 2) 따위). 값이 아니다. */
    private static final Pattern LIST_MARKER = Pattern.compile("(?m)^(\\s*)[0-9]{1,2}[.)](?=\\s)");

    /** 식별자를 잇는 글자: 영어 글자, 숫자, 그리고 식별자의 안에서 토막을 잇는 표 (- _ . : /). 세로 막대와 빈칸은 가른다. */
    private static final IntPredicate ASCII_WORD = c -> (c >= '0' && c <= '9') || (c >= 'A' && c <= 'Z') || (c >= 'a' && c <= 'z')
            || c == '-' || c == '_' || c == '.' || c == ':' || c == '/';

    private Grounding() {
    }

    /** 글 하나에서 뽑은 값들. 글에 나온 차례다. */
    private record Values(Set<String> dates, Set<String> monthDays, Set<String> numbers, Set<String> identifiers, Set<String> quoted) {
    }

    /**
     * 글에 든 값 가운데 자료에 없는 것. 글에 나온 갈래의 차례 (따옴표, 날짜, 식별자, 수)이고 같은 값은 한 번만 든다. 비어 있으면
     * 모두 자료에 있다.
     *
     * @param text 모델의 글
     * @param material 읽은 자료의 값들. 값 하나가 원소 하나다 (잇지 않는다)
     */
    public static List<String> unverified(String text, Collection<String> material) {
        List<String> values = new ArrayList<>();
        Set<String> groundDates = new LinkedHashSet<>();
        Set<String> groundMonthDays = new LinkedHashSet<>();
        Set<String> groundNumbers = new LinkedHashSet<>();
        for (String one : material) {
            if (one == null) {
                continue;
            }
            String value = spaced(normal(one));
            values.add(value);
            Values found = values(value);
            groundDates.addAll(found.dates());
            groundNumbers.addAll(found.numbers());
        }
        groundDates.forEach(date -> groundMonthDays.add(date.substring(5)));

        Values asked = values(normal(text));
        Set<String> missing = new LinkedHashSet<>();
        // 따옴표 안의 글: 자료의 값 하나 안에, 낱말의 경계에서 그대로 있어야 한다.
        for (String quoted : asked.quoted()) {
            String wanted = spaced(quoted);
            if (!wanted.isEmpty() && values.stream().noneMatch(value -> bounded(value, wanted, Character::isLetterOrDigit))) {
                missing.add(wanted);
            }
        }
        // 날짜: 적는 꼴이 달라도 같은 날이면 된다. 해가 없는 날은 자료의 어느 날짜의 달과 날이어야 한다.
        for (String date : asked.dates()) {
            if (!groundDates.contains(date)) {
                missing.add(date);
            }
        }
        for (String monthDay : asked.monthDays()) {
            if (!groundMonthDays.contains(monthDay)) {
                missing.add(monthDay);
            }
        }
        // 식별자 꼴의 글자: 자료의 값 안에 통째로 (앞뒤에 영어 글자, 숫자, 잇는 표가 붙지 않은 자리에) 있어야 한다.
        for (String identifier : asked.identifiers()) {
            if (values.stream().noneMatch(value -> bounded(value, identifier, ASCII_WORD))) {
                missing.add(identifier);
            }
        }
        // 수: 자료에 같은 수가 있어야 한다.
        for (String number : asked.numbers()) {
            if (!groundNumbers.contains(number)) {
                missing.add(number);
            }
        }
        return List.copyOf(missing);
    }

    /** 글에서 값을 뽑는다. 앞에서 뽑은 것은 지우고 다음 것을 뽑는다: 날짜 속의 숫자, 식별자 속의 숫자는 수가 아니다. */
    private static Values values(String text) {
        Set<String> quoted = new LinkedHashSet<>();
        Matcher quotes = QUOTED.matcher(text);
        while (quotes.find()) {
            for (int group = 1; group <= quotes.groupCount(); group++) {
                if (quotes.group(group) != null && !quotes.group(group).isBlank()) {
                    quoted.add(quotes.group(group));
                }
            }
        }
        Set<String> dates = new LinkedHashSet<>();
        Matcher full = FULL_DATE.matcher(text);
        while (full.find()) {
            dates.add(date(full.group(1), full.group(3), full.group(4)));
        }
        Matcher word = WORD_DATE.matcher(text);
        while (word.find()) {
            dates.add(date(word.group(1), word.group(2), word.group(3)));
        }
        String rest = WORD_DATE.matcher(FULL_DATE.matcher(text).replaceAll(" ")).replaceAll(" ");
        Set<String> monthDays = new LinkedHashSet<>();
        Matcher monthDay = MONTH_DAY.matcher(rest);
        while (monthDay.find()) {
            monthDays.add(String.format("%02d-%02d", Integer.parseInt(monthDay.group(1)), Integer.parseInt(monthDay.group(2))));
        }
        rest = LIST_MARKER.matcher(MONTH_DAY.matcher(rest).replaceAll(" ")).replaceAll("$1");
        Set<String> numbers = new LinkedHashSet<>();
        Matcher grouped = GROUPED_NUMBER.matcher(rest);
        while (grouped.find()) {
            numbers.add(number(grouped.group().replace(",", "")));
        }
        rest = GROUPED_NUMBER.matcher(rest).replaceAll(" ");
        Set<String> identifiers = new LinkedHashSet<>();
        Matcher token = TOKEN.matcher(rest);
        while (token.find()) {
            String found = trimmed(token.group());
            if (found.matches("[0-9]+(?:\\.[0-9]+)?") && !found.matches("0[0-9].*")) {
                numbers.add(number(found));
            }
            else if (found.chars().anyMatch(c -> Character.isDigit(c) || c == '-' || c == '_' || c == '|' || c == '\\')) {
                // 숫자나 이음표가 든 토막, 0 으로 시작하는 번호 (0003), 점이 둘 이상인 것 (1.2.3)은 식별자다.
                identifiers.add(found);
            }
        }
        return new Values(dates, monthDays, numbers, identifiers, quoted);
    }

    /** 호환 글자를 고른다: 전각 숫자 (３)와 동그라미 숫자 (①)를 보통의 숫자로 바꾼다. */
    private static String normal(String text) {
        return Normalizer.normalize(text, Normalizer.Form.NFKC);
    }

    /** 빈칸의 이어짐을 빈칸 하나로 고르고 앞뒤를 뗀다. */
    private static String spaced(String text) {
        return text.replaceAll("\\s+", " ").strip();
    }

    /** needle 이 hay 안에, 앞뒤에 joins 인 글자가 붙지 않은 자리에 있는가. */
    private static boolean bounded(String hay, String needle, IntPredicate joins) {
        int from = 0;
        while (true) {
            int at = hay.indexOf(needle, from);
            if (at < 0) {
                return false;
            }
            int end = at + needle.length();
            boolean before = at == 0 || !joins.test(hay.codePointBefore(at));
            boolean after = end == hay.length() || !joins.test(hay.codePointAt(end));
            if (before && after) {
                return true;
            }
            from = at + 1;
        }
    }

    /** 토막의 끝에 붙은 문장 부호를 뗀다 (G-01. 의 마침표, 표의 세로 막대). */
    private static String trimmed(String token) {
        int end = token.length();
        while (end > 1 && ".:/-|\\".indexOf(token.charAt(end - 1)) >= 0) {
            end--;
        }
        return token.substring(0, end);
    }

    private static String date(String year, String month, String day) {
        return String.format("%04d-%02d-%02d", Integer.parseInt(year), Integer.parseInt(month), Integer.parseInt(day));
    }

    /** 소수의 끝의 0 을 뺀다 (10.0 과 10 은 같다). */
    private static String number(String digits) {
        return digits.contains(".") ? digits.replaceAll("0+$", "").replaceAll("\\.$", "") : digits;
    }
}
