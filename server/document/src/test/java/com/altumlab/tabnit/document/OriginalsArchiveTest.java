package com.altumlab.tabnit.document;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * 원문의 묶음 (D2 AD-615). Pack 과 무관한 일반 시험이다: 빈 폴더, 경계의 크기, 이미 있는 파일, 잘린 묶음, 풀어서는 안 되는
 * 것이 든 묶음, 그리고 시스템의 tar 와 서로 읽히는가. 모든 내용은 지어낸 것이다.
 */
class OriginalsArchiveTest {

    @TempDir
    Path dir;

    private static byte[] bytes(int size, int seed) {
        byte[] content = new byte[size];
        for (int i = 0; i < size; i++) {
            content[i] = (byte) (i * 31 + seed);
        }
        return content;
    }

    private Path store(String name) throws IOException {
        return Files.createDirectories(this.dir.resolve(name));
    }

    private static void put(Path root, String key, byte[] content) throws IOException {
        Path file = root.resolve(key);
        Files.createDirectories(file.getParent());
        Files.write(file, content);
    }

    private static byte[] archive(Path root) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        OriginalsArchive.write(root, out);
        return out.toByteArray();
    }

    private static List<String> keys(Path root) throws IOException {
        try (Stream<Path> files = Files.walk(root)) {
            return files.filter(Files::isRegularFile).map(file -> root.relativize(file).toString().replace('\\', '/')).sorted().toList();
        }
    }

    @Test
    void 묶었다_풀면_같은_파일이_같은_내용으로_돌아온다() throws IOException {
        Path from = store("from");
        // 경계의 크기: 빈 파일, 덩이보다 하나 적은 것, 꼭 맞는 것, 하나 많은 것, 여러 덩이.
        int[] sizes = { 0, 511, 512, 513, 70_000 };
        for (int i = 0; i < sizes.length; i++) {
            put(from, "ab/" + "c".repeat(10) + i, bytes(sizes[i], i));
        }
        put(from, "zz", bytes(3, 9));
        // 원문의 꼴이 아닌 파일 (하다 만 것, 점이 든 이름)은 담지 않는다.
        put(from, "ab/half.part", bytes(5, 1));
        put(from, "README.txt", bytes(5, 1));

        ByteArrayOutputStream out = new ByteArrayOutputStream();
        assertThat(OriginalsArchive.write(from, out)).isEqualTo(6);
        byte[] made = out.toByteArray();
        // 같은 폴더를 두 번 묶으면 같은 바이트다.
        assertThat(archive(from)).isEqualTo(made);
        assertThat(made.length % 512).isZero();
        assertThat(OriginalsArchive.check(new ByteArrayInputStream(made))).isEqualTo(new OriginalsArchive.Checked(6, 0));

        Path into = store("into");
        OriginalsArchive.Extracted extracted = OriginalsArchive.extract(new ByteArrayInputStream(made), into);
        assertThat(extracted).isEqualTo(new OriginalsArchive.Extracted(6, 0, 0));
        assertThat(keys(into)).containsExactlyElementsOf(keys(from).stream().filter(key -> !key.contains(".")).toList());
        for (String key : keys(into)) {
            assertThat(Files.readAllBytes(into.resolve(key))).as(key).isEqualTo(Files.readAllBytes(from.resolve(key)));
        }
        // 하다 만 파일을 남기지 않는다.
        assertThat(keys(into)).noneMatch(key -> key.endsWith(".part"));
    }

    @Test
    void 이미_있는_파일은_건드리지_않고_없는_것만_푼다() throws IOException {
        Path from = store("from");
        put(from, "aa/one", "묶음의 것 하나".getBytes(StandardCharsets.UTF_8));
        put(from, "aa/two", "묶음의 것 둘".getBytes(StandardCharsets.UTF_8));
        byte[] made = archive(from);
        Path into = store("into");
        put(into, "aa/one", "이미 있던 것".getBytes(StandardCharsets.UTF_8));
        put(into, "bb/kept", "묶음에 없는 것".getBytes(StandardCharsets.UTF_8));

        assertThat(OriginalsArchive.extract(new ByteArrayInputStream(made), into)).isEqualTo(new OriginalsArchive.Extracted(1, 1, 0));

        assertThat(Files.readString(into.resolve("aa/one"))).isEqualTo("이미 있던 것");
        assertThat(Files.readString(into.resolve("aa/two"))).isEqualTo("묶음의 것 둘");
        // 묶음에 없는 파일을 지우지 않는다.
        assertThat(Files.readString(into.resolve("bb/kept"))).isEqualTo("묶음에 없는 것");
        // 다시 풀어도 같다.
        assertThat(OriginalsArchive.extract(new ByteArrayInputStream(made), into)).isEqualTo(new OriginalsArchive.Extracted(0, 2, 0));
    }

    @Test
    void 빈_폴더와_없는_폴더는_빈_묶음이다() throws IOException {
        byte[] empty = archive(store("empty"));
        assertThat(empty).hasSize(1024).containsOnly(0);
        assertThat(archive(this.dir.resolve("없는-폴더"))).isEqualTo(empty);
        assertThat(OriginalsArchive.check(new ByteArrayInputStream(empty)).files()).isZero();
        assertThat(OriginalsArchive.extract(new ByteArrayInputStream(empty), store("into"))).isEqualTo(new OriginalsArchive.Extracted(0, 0, 0));
    }

    @Test
    void 잘리거나_상한_묶음은_받지_않는다() throws IOException {
        Path from = store("from");
        put(from, "aa/one", bytes(700, 1));
        byte[] made = archive(from);
        // 끝의 표시가 없다, 파일의 가운데에서 끝났다, 덩이가 모자란다, 빈 것.
        for (int length : new int[] { made.length - 1024, 512 + 300, 100, 0 }) {
            byte[] cut = Arrays.copyOf(made, length);
            assertThatThrownBy(() -> OriginalsArchive.check(new ByteArrayInputStream(cut))).as("길이 " + length)
                .isInstanceOf(OriginalsArchive.InvalidArchiveException.class);
        }
        // 머리의 한 글자가 바뀌었다.
        byte[] flipped = made.clone();
        flipped[3] ^= 0x20;
        assertThatThrownBy(() -> OriginalsArchive.check(new ByteArrayInputStream(flipped)))
            .isInstanceOf(OriginalsArchive.InvalidArchiveException.class);
    }

    /** 머리 하나를 손으로 짓는다: 이름, 종류, 크기. 지문을 맞춘다. */
    private static byte[] entry(String name, char type, byte[] content) {
        byte[] block = new byte[512];
        byte[] nameBytes = name.getBytes(StandardCharsets.US_ASCII);
        System.arraycopy(nameBytes, 0, block, 0, nameBytes.length);
        System.arraycopy("0000644\u0000".getBytes(StandardCharsets.US_ASCII), 0, block, 100, 8);
        System.arraycopy(String.format("%011o\u0000", content.length).getBytes(StandardCharsets.US_ASCII), 0, block, 124, 12);
        Arrays.fill(block, 148, 156, (byte) ' ');
        block[156] = (byte) type;
        long sum = 0;
        for (byte value : block) {
            sum += value & 0xff;
        }
        System.arraycopy(String.format("%06o\u0000 ", sum).getBytes(StandardCharsets.US_ASCII), 0, block, 148, 8);
        byte[] padded = Arrays.copyOf(content, (content.length + 511) / 512 * 512);
        byte[] all = Arrays.copyOf(block, 512 + padded.length);
        System.arraycopy(padded, 0, all, 512, padded.length);
        return all;
    }

    private static byte[] tar(byte[]... entries) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        for (byte[] one : entries) {
            out.write(one);
        }
        out.write(new byte[1024]);
        return out.toByteArray();
    }

    @Test
    void 폴더를_벗어나는_이름과_링크가_든_묶음에서는_아무것도_밖에_쓰지_않는다() throws IOException {
        Path into = store("into");
        Path outside = this.dir.resolve("outside");
        byte[] content = "밖에 쓰려는 것".getBytes(StandardCharsets.UTF_8);
        // 위의 폴더, 절대 경로, 점이 든 이름, 큰 글자: 원문의 열쇠의 꼴이 아니다. 풀지 않고 세기만 한다.
        byte[] names = tar(entry("../outside", '0', content), entry("/tmp/outside", '0', content), entry("aa/../../outside", '0', content),
                entry("./aa/Upper", '0', content), entry("./aa/ok", '0', content), entry("./aa/", '5', new byte[0]));
        assertThat(OriginalsArchive.extract(new ByteArrayInputStream(names), into)).isEqualTo(new OriginalsArchive.Extracted(1, 0, 4));
        assertThat(keys(into)).containsExactly("aa/ok");
        assertThat(outside).doesNotExist();
        // 보는 걸음은 풀 것과 풀지 않을 것을 따로 센다 (설치 스크립트의 요약은 둘을 더한 수다).
        assertThat(OriginalsArchive.check(new ByteArrayInputStream(names))).isEqualTo(new OriginalsArchive.Checked(1, 4));
        // 같은 이름이 파일이면서 폴더인 묶음 (ab 와 ab/cd)은 보는 걸음에서 걸린다: 풀다가 쓰레기를 남기지 않는다.
        for (byte[] conflict : List.of(tar(entry("./cc", '0', content), entry("./cc/dd", '0', content)),
                tar(entry("./cc/dd", '0', content), entry("./cc", '0', content)))) {
            assertThatThrownBy(() -> OriginalsArchive.check(new ByteArrayInputStream(conflict)))
                .isInstanceOf(OriginalsArchive.InvalidArchiveException.class);
        }
        // 아주 긴 이름의 덧붙임 (GNU tar 의 L)은 읽지 않는다: 그렇다고 알린다.
        assertThatThrownBy(() -> OriginalsArchive.check(new ByteArrayInputStream(tar(entry("././@LongLink", 'L', content)))))
            .isInstanceOf(OriginalsArchive.InvalidArchiveException.class).hasMessageContaining("긴 이름");
        // 링크 (심볼릭, 하드)와 장치가 든 묶음은 통째로 받지 않는다: 보는 걸음에서 걸린다.
        for (char type : new char[] { '1', '2', '3', '4', '6' }) {
            byte[] hostile = tar(entry("./aa/link", type, new byte[0]));
            assertThatThrownBy(() -> OriginalsArchive.check(new ByteArrayInputStream(hostile))).as("종류 " + type)
                .isInstanceOf(OriginalsArchive.InvalidArchiveException.class);
        }
        // 덧붙인 머리 (pax)는 읽지 않고 넘긴다: 그 안에 다른 이름이 적혀 있어도 머리의 이름만 쓴다.
        byte[] pax = tar(entry("PaxHeader", 'x', "27 path=../../outside\n".getBytes(StandardCharsets.US_ASCII)), entry("./bb/named", '0', content));
        assertThat(OriginalsArchive.extract(new ByteArrayInputStream(pax), into).extracted()).isEqualTo(1);
        assertThat(into.resolve("bb/named")).hasBinaryContent(content);
        assertThat(outside).doesNotExist();
    }

    @Test
    void 긴_열쇠는_앞머리와_이름으로_나눠_적고_그대로_읽는다() throws IOException {
        Path from = store("from");
        // 실제의 열쇠의 꼴 (32 자 / 64 자: ./ 를 붙이면 99 자)과, 100 자를 넘는 열쇠.
        String real = "a".repeat(32) + "/" + "b".repeat(64);
        String longer = "c".repeat(64) + "/" + "d".repeat(64) + "/" + "e".repeat(64);
        put(from, real, bytes(10, 1));
        put(from, longer, bytes(600, 2));
        byte[] made = archive(from);
        Path into = store("into");
        assertThat(OriginalsArchive.extract(new ByteArrayInputStream(made), into).extracted()).isEqualTo(2);
        assertThat(into.resolve(real)).hasBinaryContent(bytes(10, 1));
        assertThat(into.resolve(longer)).hasBinaryContent(bytes(600, 2));
    }

    @Test
    void 원문_폴더_안의_폴더가_다른_곳을_가리키면_그리로_쓰지_않는다() throws IOException {
        Path outside = store("outside");
        Path into = store("into");
        try {
            Files.createSymbolicLink(into.resolve("aa"), outside);
        }
        catch (UnsupportedOperationException | IOException e) {
            Assumptions.abort("이 PC 에서는 링크를 만들지 못합니다");
        }
        byte[] hostile = tar(entry("./aa/planted", '0', "밖에 쓰려는 것".getBytes(StandardCharsets.UTF_8)));
        assertThatThrownBy(() -> OriginalsArchive.extract(new ByteArrayInputStream(hostile), into))
            .isInstanceOf(OriginalsArchive.InvalidArchiveException.class);
        assertThat(outside.resolve("planted")).doesNotExist();
    }

    private static int run(Path workingDir, String... command) throws IOException, InterruptedException {
        Process process = new ProcessBuilder(command).directory(workingDir.toFile()).redirectErrorStream(true)
            .redirectOutput(ProcessBuilder.Redirect.DISCARD).start();
        if (!process.waitFor(60, TimeUnit.SECONDS)) {
            process.destroyForcibly();
            return -1;
        }
        return process.exitValue();
    }

    @Test
    void 시스템의_tar_와_서로_읽힌다() throws Exception {
        // 설치 스크립트는 tar 로 묶고 푼다 (tar -cf - -C 폴더 . 와 tar -xf - -C 폴더). 이 PC 에 tar 가 없으면 건너뛴다.
        boolean available;
        try {
            available = run(this.dir, "tar", "--version") == 0;
        }
        catch (IOException e) {
            available = false;
        }
        Assumptions.assumeTrue(available, "이 PC 에 tar 가 없습니다");
        Path from = store("from");
        put(from, "ab/cdef01", bytes(2000, 3));
        put(from, "ab/cdef02", bytes(0, 4));
        put(from, "ff/ee/dd00", bytes(513, 5));

        // tar 가 만든 묶음 (폴더의 줄과 ./ 로 시작하는 이름이 들어 있다)을 푼다.
        Path made = this.dir.resolve("system.tar");
        assertThat(run(this.dir, "tar", "-cf", made.toString(), "-C", from.toString(), ".")).isZero();
        Path into = store("into");
        try (var in = Files.newInputStream(made)) {
            assertThat(OriginalsArchive.check(in).originals()).isEqualTo(3);
        }
        try (var in = Files.newInputStream(made)) {
            assertThat(OriginalsArchive.extract(in, into).extracted()).isEqualTo(3);
        }
        for (String key : keys(from)) {
            assertThat(into.resolve(key)).hasBinaryContent(Files.readAllBytes(from.resolve(key)));
        }

        // 여기서 만든 묶음을 tar 가 푼다.
        Path ours = this.dir.resolve("ours.tar");
        Files.write(ours, archive(from));
        Path system = store("system");
        assertThat(run(this.dir, "tar", "-xf", ours.toString(), "-C", system.toString())).isZero();
        assertThat(keys(system)).containsExactlyElementsOf(keys(from));
        for (String key : keys(from)) {
            assertThat(system.resolve(key)).hasBinaryContent(Files.readAllBytes(from.resolve(key)));
        }
    }
}
