package com.altumlab.tabnit.pack;

/**
 * Pack 형식의 버전 (D6 4절, D2 AD-458). Pack 은 자기가 따른 형식의 버전을 적고 (`tabnit:formatVersion`), 이 제품은
 * 자기가 읽는 형식의 버전을 안다. 둘이 다르면 Pack 을 거부한다.
 *
 * <p>형식의 버전은 D6 을 읽는 쪽이 깨지게 바꿀 때 올린다 (있던 항목의 뜻을 바꾸거나 없앨 때). 항목을 더하는 것은
 * 올리지 않는다.
 */
public final class PackFormat {

    /** 이 제품이 읽는 형식의 버전. */
    public static final int SUPPORTED = 1;

    private PackFormat() {
    }
}
