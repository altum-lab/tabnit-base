package com.altumlab.tabnit.assist;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * 사용 설명서를 절로 나눠 글자로 찾는다 (D2 AD-628, 카드 N-04). AI 도우미가 화면의 쓰는 법과 제품의 용어를 여기서 찾는다.
 *
 * <p>모델을 쓰지 않는다: 같은 글과 같은 찾을 말에는 같은 절이 같은 차례로 나온다. 절의 글은 설명서에 적힌 그대로다.
 */
public final class Manual {

    /**
     * 절 하나.
     *
     * @param no 설명서 안의 차례 (1 부터)
     * @param title 절의 제목 (머리의 # 을 뗀 것)
     * @param text 절의 글. 제목의 줄은 빼고, 설명서에 적힌 그대로다
     */
    public record Section(int no, String title, String text) {
    }

    private final List<Section> sections;

    /**
     * @param markdown 설명서의 글 (마크다운). 제목의 줄 (## 과 ###)에서 절을 가른다
     */
    public Manual(String markdown) {
        List<Section> found = new ArrayList<>();
        String title = null;
        StringBuilder body = new StringBuilder();
        for (String line : markdown.split("\n", -1)) {
            if (line.startsWith("## ") || line.startsWith("### ")) {
                if (title != null) {
                    found.add(new Section(found.size() + 1, title, body.toString().strip()));
                }
                title = line.replaceFirst("^#+\\s*", "").strip();
                body.setLength(0);
            }
            else if (title != null) {
                body.append(line).append('\n');
            }
        }
        if (title != null) {
            found.add(new Section(found.size() + 1, title, body.toString().strip()));
        }
        this.sections = List.copyOf(found);
    }

    /** 모든 절. 설명서에 적힌 차례다. */
    public List<Section> sections() {
        return this.sections;
    }

    /**
     * 찾을 말이 든 절. 찾을 말을 빈칸으로 가른 낱말 (두 글자 이상)마다, 제목에 있으면 크게, 글에 나온 수만큼 점수를 준다.
     * <b>찾을 말이 통째로 제목에 든 절이 가장 먼저다</b> (화면의 이름으로 찾으면 그 화면의 절이 먼저 나온다: 낱말 하나가 글에
     * 많이 나오는 다른 절에 밀리지 않는다). 점수가 높은 것부터이고, 같으면 설명서에 적힌 차례다. 점수가 없는 절은 주지 않는다.
     *
     * @param limit 줄 절의 수의 한도
     */
    public List<Section> search(String query, int limit) {
        List<String> words = new ArrayList<>();
        for (String word : query.toLowerCase(Locale.ROOT).split("\\s+")) {
            if (word.codePointCount(0, word.length()) >= 2 && !words.contains(word)) {
                words.add(word);
            }
        }
        record Scored(Section section, int score) {
        }
        List<Scored> scored = new ArrayList<>();
        for (Section section : this.sections) {
            String title = section.title().toLowerCase(Locale.ROOT);
            String text = section.text().toLowerCase(Locale.ROOT);
            // 찾을 말이 통째로 제목에 있으면 낱말의 점수가 어떻든 먼저다.
            String phrase = String.join(" ", words);
            int score = words.size() > 1 && title.contains(phrase) ? 1_000_000 : 0;
            for (String word : words) {
                score += count(title, word) * 10 + count(text, word);
            }
            if (score > 0) {
                scored.add(new Scored(section, score));
            }
        }
        // 안정한 정렬이다: 점수가 같으면 설명서의 차례가 남는다.
        scored.sort((a, b) -> Integer.compare(b.score(), a.score()));
        return scored.stream().limit(Math.max(0, limit)).map(Scored::section).toList();
    }

    private static int count(String text, String word) {
        int count = 0;
        for (int at = text.indexOf(word); at >= 0; at = text.indexOf(word, at + word.length())) {
            count++;
        }
        return count;
    }
}
