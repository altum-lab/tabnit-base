package com.altumlab.tabnit.document;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** 서버 볼륨의 원문 보관 (기능 6-1, D2 AD-594). 저장소 없이 본다. */
class VolumeOriginalStoreTest {

    @TempDir
    Path dir;

    @Test
    void 둔_원문을_그대로_돌려주고_없는_것은_없다고_답하며_치우면_없다() {
        VolumeOriginalStore store = new VolumeOriginalStore(this.dir.resolve("originals"));
        byte[] content = "지어낸 원문\n둘째 줄".getBytes(StandardCharsets.UTF_8);
        assertThat(store.kind()).isEqualTo("VOLUME");
        assertThat(store.get("aa11/bb22")).isEmpty();

        store.put("aa11/bb22", content);

        assertThat(store.get("aa11/bb22")).hasValue(content);
        // 쓰다 만 파일이 남지 않는다.
        assertThat(this.dir.resolve("originals/aa11").toFile().list()).containsExactly("bb22");
        // 빈 원문도 둔 그대로다.
        store.put("aa11/empty", new byte[0]);
        assertThat(store.get("aa11/empty")).hasValue(new byte[0]);
        store.remove("aa11/bb22");
        assertThat(store.get("aa11/bb22")).isEmpty();
        store.remove("aa11/bb22");
    }

    @Test
    void 이미_있는_열쇠에는_덮어쓰지_않는다() {
        VolumeOriginalStore store = new VolumeOriginalStore(this.dir);
        store.put("k1", new byte[] { 1 });
        assertThatThrownBy(() -> store.put("k1", new byte[] { 2 })).isInstanceOf(OriginalStoreException.class);
        assertThat(store.get("k1")).hasValue(new byte[] { 1 });
    }

    @Test
    void 폴더를_벗어나는_열쇠와_틀린_꼴의_열쇠는_받지_않는다() throws Exception {
        VolumeOriginalStore store = new VolumeOriginalStore(this.dir.resolve("in"));
        Files.writeString(this.dir.resolve("outside"), "밖의 파일");
        for (String bad : new String[] { "../outside", "a/../../outside", "/etc/passwd", "a//b", "A1", "a.b", "", "a/b/c/d/e", "a\u0000b" }) {
            assertThatThrownBy(() -> store.get(bad)).as(bad).isInstanceOf(IllegalArgumentException.class);
            assertThatThrownBy(() -> store.put(bad, new byte[] { 1 })).as(bad).isInstanceOf(IllegalArgumentException.class);
        }
        assertThatThrownBy(() -> store.get(null)).isInstanceOf(IllegalArgumentException.class);
        assertThat(Files.readString(this.dir.resolve("outside"))).isEqualTo("밖의 파일");
    }

    @Test
    void 열쇠의_자리에_링크가_있으면_따라가지_않는다() throws Exception {
        Path root = this.dir.resolve("in");
        VolumeOriginalStore store = new VolumeOriginalStore(root);
        Path secret = Files.writeString(this.dir.resolve("secret"), "밖의 비밀");
        Files.createDirectories(root);
        Files.createSymbolicLink(root.resolve("link"), secret);
        assertThat(store.get("link")).isEmpty();
        assertThatThrownBy(() -> store.put("link", new byte[] { 1 })).isInstanceOf(OriginalStoreException.class);
        assertThat(Files.readString(secret)).isEqualTo("밖의 비밀");
    }
}
