package com.altumlab.tabnit.verify;

import java.util.Map;

/**
 * 제품에 아직 길이 없는 일을 부르는 자리 (D2 AD-461 의 (2)). 합격 기준의 확인은 입력과 정답을 갖고 있고, 제품을 부르는 곳은
 * 여기 한 군데다. 지금은 모두 "제품에 이 길이 없다"로 끝난다.
 *
 * <p>그 기능을 만드는 카드가 여기에 그 길을 채운다: API 의 이름과 모양은 그 카드가 D7 에 정한다. 이 클래스는 정하지 않는다.
 */
final class ProductSeams {

    /** 제품에 그 일을 시킬 길이 없다. */
    static final class NoProductPath extends RuntimeException {

        private static final long serialVersionUID = 1L;

        NoProductPath(String seam) {
            super("제품에 이 길이 없습니다: " + seam);
        }
    }

    private ProductSeams() {
    }

    /**
     * @param seam 일의 이름 (정답 파일의 seam)
     * @param input 그 일의 입력 (정답 파일의 input)
     * @return 제품의 답. 정답 파일의 expect 와 같은 모양이어야 한다
     */
    static Map<String, Object> call(String seam, Map<String, Object> input, HttpProduct product) {
        throw new NoProductPath(seam);
    }
}
