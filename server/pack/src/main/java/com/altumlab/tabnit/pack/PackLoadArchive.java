package com.altumlab.tabnit.pack;

/**
 * 적재 하나가 읽은 정의 파일의 묶음 (D6 9절 "앞의 버전으로 되돌리기", D2 AD-540, AD-542). 적재할 때 보관한 것이다.
 *
 * <p>묶음은 zip 이다: Pack 폴더 바로 아래의 정의 파일과 매핑·규칙의 폴더의 정의 파일이 Pack 폴더에서의 이름으로 들어 있다.
 * Pack 의 식별자와 같은 이름의 폴더에 풀면 그때의 Pack 폴더의 정의가 된다.
 *
 * @param seq 그 Pack 의 적재의 차례
 * @param packVersion 그 적재의 Pack 의 버전
 * @param content 묶음. 받은 쪽이 고쳐도 보관한 것은 그대로다
 * @param contentHash 묶음의 SHA-256. 소문자 16진 64자
 */
public record PackLoadArchive(String packId, int seq, String packVersion, byte[] content, String contentHash) {

    public PackLoadArchive {
        content = content.clone();
    }

    @Override
    public byte[] content() {
        return this.content.clone();
    }
}
