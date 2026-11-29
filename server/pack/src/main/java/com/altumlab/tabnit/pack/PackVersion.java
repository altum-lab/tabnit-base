package com.altumlab.tabnit.pack;

import java.util.regex.Pattern;

/**
 * Pack 자신의 버전을 적는 모양과 견주는 법 (D6 4절, D2 AD-458).
 *
 * <p>점으로 나눈 수 하나에서 셋까지다 ("1", "1.2", "1.2.3"). 마디마다 0 이상의 정수이고 앞에 0 을 붙이지 않으며
 * 아홉 자리까지다. 견줄 때는 마디를 수로 견주고 없는 마디는 0 으로 본다: "1.10" 은 "1.2" 보다 높고 "1" 과 "1.0.0" 은 같다.
 */
final class PackVersion {

    private static final Pattern SHAPE = Pattern.compile("(0|[1-9][0-9]{0,8})(\\.(0|[1-9][0-9]{0,8})){0,2}");

    private PackVersion() {
    }

    static boolean valid(String text) {
        return text != null && SHAPE.matcher(text).matches();
    }

    /** 왼쪽이 낮으면 음수, 같으면 0, 높으면 양수. 둘 다 {@link #valid} 여야 한다. */
    static int compare(String left, String right) {
        String[] l = left.split("\\.");
        String[] r = right.split("\\.");
        for (int i = 0; i < 3; i++) {
            int a = i < l.length ? Integer.parseInt(l[i]) : 0;
            int b = i < r.length ? Integer.parseInt(r[i]) : 0;
            if (a != b) {
                return Integer.compare(a, b);
            }
        }
        return 0;
    }
}
