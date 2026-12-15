package com.altumlab.tabnit.document;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;

import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;
import org.apache.poi.xwpf.usermodel.XWPFDocument;
import org.apache.poi.xwpf.usermodel.XWPFTable;
import org.junit.jupiter.api.Test;

/**
 * 원문에서 글자를 뽑아 조각으로 나누는 것 (기능 6-3, D2 AD-601). 저장소 없이 본다. 시험이 쓰는 문서 파일은 시험이 그
 * 자리에서 만든다: 글은 모두 지어낸 것이다.
 */
class TextExtractorTest {

    private static byte[] bytes(String text) {
        return text.getBytes(StandardCharsets.UTF_8);
    }

    @Test
    void 글자_파일은_빈_줄로_나뉜_덩이가_조각이고_자리는_그_덩이의_첫_줄이다() {
        TextExtraction extraction = TextExtractor.extract(bytes("﻿첫 문단의 첫 줄\r\n  첫 문단의 둘째 줄  \r\n\r\n\r\n사업 P-01 을 점검한다\n\n   \n끝 문단"), "지어낸.TXT");

        assertThat(extraction.outcome()).isEqualTo(TextExtraction.Outcome.DONE);
        assertThat(extraction.reason()).isNull();
        assertThat(extraction.fragments()).containsExactly(
                new DocumentFragment(1, DocumentFragment.Kind.TEXT, null, "줄 1", "첫 문단의 첫 줄\n첫 문단의 둘째 줄"),
                new DocumentFragment(2, DocumentFragment.Kind.TEXT, null, "줄 5", "사업 P-01 을 점검한다"),
                new DocumentFragment(3, DocumentFragment.Kind.TEXT, null, "줄 8", "끝 문단"));
        // 두 번 뽑아도 같다. md 도 글자 파일이다.
        assertThat(TextExtractor.extract(bytes("﻿첫 문단의 첫 줄\r\n  첫 문단의 둘째 줄  \r\n\r\n\r\n사업 P-01 을 점검한다\n\n   \n끝 문단"), "지어낸.TXT"))
            .isEqualTo(extraction);
        assertThat(TextExtractor.extract(bytes("# 제목"), "a.md").fragments()).extracting(DocumentFragment::text).containsExactly("# 제목");
    }

    @Test
    void 빈_글과_글자가_아닌_파일과_모르는_종류는_그렇다고_답하고_조각이_없다() {
        assertThat(TextExtractor.extract(bytes("  \n\n \t "), "a.txt")).isEqualTo(new TextExtraction(TextExtraction.Outcome.EMPTY, null, List.of()));
        // UTF-8 이 아닌 바이트.
        TextExtraction notText = TextExtractor.extract(new byte[] { (byte) 0xC7, (byte) 0xD1, (byte) 0xB1, (byte) 0xDB }, "a.txt");
        assertThat(notText.outcome()).isEqualTo(TextExtraction.Outcome.FAILED);
        assertThat(notText.reason()).isEqualTo("NOT_UTF8_TEXT");
        // 글자를 뽑지 않는 종류, 이름이 없는 파일.
        for (String name : new String[] { "그림.png", "묶음.zip", "이름만", "", null }) {
            TextExtraction unsupported = TextExtractor.extract(bytes("아무 바이트"), name);
            assertThat(unsupported.outcome()).as(String.valueOf(name)).isEqualTo(TextExtraction.Outcome.UNSUPPORTED);
            assertThat(unsupported.fragments()).isEmpty();
        }
        // 이름은 그 종류인데 내용이 아니다: 읽지 못했다고 답한다 (오류를 밖으로 던지지 않는다).
        for (String name : new String[] { "깨진.pdf", "깨진.docx", "깨진.hwp", "깨진.hwpx" }) {
            TextExtraction broken = TextExtractor.extract(bytes("이것은 그 종류의 파일이 아니다"), name);
            assertThat(broken.outcome()).as(name).isEqualTo(TextExtraction.Outcome.FAILED);
            assertThat(broken.reason()).as(name).isEqualTo("UNREADABLE_FILE");
        }
    }

    @Test
    void 아주_긴_문단은_정한_길이로_잘라_차례대로_두고_저장할_수_없는_글자는_뺀다() {
        String longLine = "가".repeat(TextExtractor.MAX_FRAGMENT_CHARS + 10);
        TextExtraction extraction = TextExtractor.extract(bytes(longLine + "\n\n제어\u0000글자\u0007와 탭\t은"), "a.txt");

        assertThat(extraction.fragments()).hasSize(3);
        assertThat(extraction.fragments().get(0).text()).hasSize(TextExtractor.MAX_FRAGMENT_CHARS);
        assertThat(extraction.fragments().get(1).text()).isEqualTo("가".repeat(10));
        assertThat(extraction.fragments().get(1).locator()).isEqualTo("줄 1 (2)");
        assertThat(extraction.fragments().get(2).text()).isEqualTo("제어글자와 탭\t은");
        assertThat(extraction.fragments()).extracting(DocumentFragment::seq).containsExactly(1, 2, 3);
    }

    @Test
    void PDF_는_쪽마다_줄이_조각이고_쪽의_번호가_있다() throws Exception {
        byte[] pdf;
        try (PDDocument document = new PDDocument(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            String[][] pages = { { "Made-up procedure PR-01", "Check program P-01 monthly" }, { "Second page mentions G-01" } };
            for (String[] lines : pages) {
                PDPage page = new PDPage();
                document.addPage(page);
                try (PDPageContentStream stream = new PDPageContentStream(document, page)) {
                    stream.beginText();
                    stream.setFont(new PDType1Font(Standard14Fonts.FontName.HELVETICA), 12);
                    stream.setLeading(16);
                    stream.newLineAtOffset(72, 700);
                    for (String line : lines) {
                        stream.showText(line);
                        stream.newLine();
                    }
                    stream.endText();
                }
            }
            // 글자가 없는 쪽.
            document.addPage(new PDPage());
            document.save(out);
            pdf = out.toByteArray();
        }

        TextExtraction extraction = TextExtractor.extract(pdf, "made-up.pdf");

        assertThat(extraction.outcome()).isEqualTo(TextExtraction.Outcome.DONE);
        assertThat(extraction.fragments()).extracting(DocumentFragment::pageNo, DocumentFragment::text).containsExactly(
                org.assertj.core.api.Assertions.tuple(1, "Made-up procedure PR-01"), org.assertj.core.api.Assertions.tuple(1, "Check program P-01 monthly"),
                org.assertj.core.api.Assertions.tuple(2, "Second page mentions G-01"));
        assertThat(extraction.fragments()).extracting(DocumentFragment::seq).containsExactly(1, 2, 3);
        assertThat(TextExtractor.extract(pdf, "made-up.pdf")).isEqualTo(extraction);
        // 글자가 없는 PDF: 받되 글자가 없다고 답한다.
        try (PDDocument blank = new PDDocument(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            blank.addPage(new PDPage());
            blank.save(out);
            assertThat(TextExtractor.extract(out.toByteArray(), "blank.pdf").outcome()).isEqualTo(TextExtraction.Outcome.EMPTY);
        }
    }

    @Test
    void 워드는_문단과_표의_줄이_본문의_차례대로_조각이다() throws Exception {
        byte[] docx;
        try (XWPFDocument document = new XWPFDocument(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            document.createParagraph().createRun().setText("지어낸 점검 절차서");
            document.createParagraph();
            XWPFTable table = document.createTable(2, 2);
            table.getRow(0).getCell(0).setText("사업");
            table.getRow(0).getCell(1).setText("주기");
            table.getRow(1).getCell(0).setText("P-01");
            table.getRow(1).getCell(1).setText("매월");
            document.createParagraph().createRun().setText("감염병 대응 교육은 따로 본다");
            document.write(out);
            docx = out.toByteArray();
        }

        TextExtraction extraction = TextExtractor.extract(docx, "지어낸.docx");

        assertThat(extraction.outcome()).isEqualTo(TextExtraction.Outcome.DONE);
        assertThat(extraction.fragments()).extracting(DocumentFragment::kind, DocumentFragment::text).containsExactly(
                org.assertj.core.api.Assertions.tuple(DocumentFragment.Kind.TEXT, "지어낸 점검 절차서"),
                org.assertj.core.api.Assertions.tuple(DocumentFragment.Kind.TABLE_ROW, "사업\t주기"),
                org.assertj.core.api.Assertions.tuple(DocumentFragment.Kind.TABLE_ROW, "P-01\t매월"),
                org.assertj.core.api.Assertions.tuple(DocumentFragment.Kind.TEXT, "감염병 대응 교육은 따로 본다"));
        assertThat(extraction.fragments().get(1).locator()).isEqualTo("표 3 의 줄 1");
        assertThat(TextExtractor.extract(docx, "지어낸.docx")).isEqualTo(extraction);
    }

    @Test
    void 한글_hwp_는_문단이_조각이다() throws Exception {
        kr.dogfoot.hwplib.object.HWPFile file = kr.dogfoot.hwplib.tool.blankfilemaker.BlankFileMaker.make();
        kr.dogfoot.hwplib.object.bodytext.Section section = file.getBodyText().getSectionList().get(0);
        kr.dogfoot.hwplib.object.bodytext.paragraph.Paragraph first = section.getParagraph(0);
        if (first.getText() == null) {
            first.createText();
        }
        first.getText().addString("지어낸 절차서: 사업 P-01 을 점검한다");
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        kr.dogfoot.hwplib.writer.HWPWriter.toStream(file, out);

        TextExtraction extraction = TextExtractor.extract(out.toByteArray(), "지어낸.hwp");

        assertThat(extraction.outcome()).isEqualTo(TextExtraction.Outcome.DONE);
        assertThat(extraction.fragments()).extracting(DocumentFragment::text).containsExactly("지어낸 절차서: 사업 P-01 을 점검한다");
        assertThat(TextExtractor.extract(out.toByteArray(), "지어낸.hwp")).isEqualTo(extraction);
    }

    @Test
    void 한글_hwpx_는_문단이_조각이다() throws Exception {
        kr.dogfoot.hwpxlib.object.HWPXFile file = kr.dogfoot.hwpxlib.tool.blankfilemaker.BlankFileMaker.make();
        kr.dogfoot.hwpxlib.object.content.section_xml.SectionXMLFile section = file.sectionXMLFileList().get(0);
        section.addNewPara().addNewRun().addNewT().addText("지어낸 지침서: 운영지침 G-01 을 따른다");
        byte[] hwpx = kr.dogfoot.hwpxlib.writer.HWPXWriter.toBytes(file);

        TextExtraction extraction = TextExtractor.extract(hwpx, "지어낸.hwpx");

        assertThat(extraction.outcome()).isEqualTo(TextExtraction.Outcome.DONE);
        assertThat(extraction.fragments()).extracting(DocumentFragment::text).contains("지어낸 지침서: 운영지침 G-01 을 따른다");
        assertThat(TextExtractor.extract(hwpx, "지어낸.hwpx")).isEqualTo(extraction);
    }

    // ── 카드 M-21: hwpx 원문의 XML 이 밖의 것을 읽지 못한다 ─────────────────────────────

    /** 문단 하나가 든 hwpx. 문단의 글은 {@code text} 다. */
    private static byte[] hwpxWith(String text) throws Exception {
        kr.dogfoot.hwpxlib.object.HWPXFile file = kr.dogfoot.hwpxlib.tool.blankfilemaker.BlankFileMaker.make();
        file.sectionXMLFileList().get(0).addNewPara().addNewRun().addNewT().addText(text);
        return kr.dogfoot.hwpxlib.writer.HWPXWriter.toBytes(file);
    }

    /** hwpx (zip)의 항목 하나의 내용을 바꾼 사본. 그 이름의 항목이 없으면 시험이 틀린 것이다. */
    private static byte[] withEntry(byte[] hwpx, String entryName, java.util.function.UnaryOperator<byte[]> change) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        boolean found = false;
        try (java.util.zip.ZipInputStream in = new java.util.zip.ZipInputStream(new java.io.ByteArrayInputStream(hwpx));
                java.util.zip.ZipOutputStream zip = new java.util.zip.ZipOutputStream(out)) {
            for (java.util.zip.ZipEntry entry = in.getNextEntry(); entry != null; entry = in.getNextEntry()) {
                byte[] content = in.readAllBytes();
                if (entry.getName().equals(entryName)) {
                    content = change.apply(content);
                    found = true;
                }
                zip.putNextEntry(new java.util.zip.ZipEntry(entry.getName()));
                zip.write(content);
                zip.closeEntry();
            }
        }
        assertThat(found).as("hwpx 에 항목 %s 가 있어야 한다", entryName).isTrue();
        return out.toByteArray();
    }

    /** XML 의 머리 (선언) 바로 뒤에 DOCTYPE 을 끼운다. */
    private static byte[] withDoctype(byte[] xml, String doctype) {
        String text = new String(xml, StandardCharsets.UTF_8);
        int end = text.indexOf("?>");
        assertThat(end).as("XML 의 선언이 있어야 한다").isPositive();
        return (text.substring(0, end + 2) + doctype + text.substring(end + 2)).getBytes(StandardCharsets.UTF_8);
    }

    /** 이 PC 안에서만 듣는 주소. 온 요청의 수를 센다. */
    private static com.sun.net.httpserver.HttpServer listening(java.util.concurrent.atomic.AtomicInteger hits) throws Exception {
        com.sun.net.httpserver.HttpServer server = com.sun.net.httpserver.HttpServer
            .create(new java.net.InetSocketAddress(java.net.InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/", exchange -> {
            hits.incrementAndGet();
            exchange.sendResponseHeaders(404, -1);
            exchange.close();
        });
        server.start();
        return server;
    }

    private static String address(com.sun.net.httpserver.HttpServer server) {
        return "http://127.0.0.1:" + server.getAddress().getPort() + "/outside.dtd";
    }

    @Test
    void 외부_개체를_선언한_hwpx_는_읽지_못했다로_답하고_서버의_파일의_글이_조각에_없다() throws Exception {
        java.nio.file.Path secret = java.nio.file.Files.createTempFile("tabnit-m21-", ".txt");
        try {
            java.nio.file.Files.writeString(secret, "서버에만-있는-지어낸-글");
            byte[] hwpx = withEntry(hwpxWith("가리킬자리"), "Contents/section0.xml", xml -> {
                String pointed = new String(withDoctype(xml, "<!DOCTYPE x [<!ENTITY e SYSTEM \"" + secret.toUri() + "\">]>"),
                        StandardCharsets.UTF_8);
                assertThat(pointed).contains("가리킬자리");
                return pointed.replace("가리킬자리", "&e;").getBytes(StandardCharsets.UTF_8);
            });

            TextExtraction extraction = TextExtractor.extract(hwpx, "지어낸.hwpx");

            assertThat(extraction.fragments()).extracting(DocumentFragment::text).noneMatch(text -> text.contains("서버에만-있는-지어낸-글"));
            assertThat(extraction.outcome()).isEqualTo(TextExtraction.Outcome.FAILED);
            assertThat(extraction.reason()).isEqualTo("UNREADABLE_FILE");
            assertThat(extraction.fragments()).isEmpty();
            // 같은 원문이면 같은 답이다.
            assertThat(TextExtractor.extract(hwpx, "지어낸.hwpx")).isEqualTo(extraction);
        }
        finally {
            java.nio.file.Files.deleteIfExists(secret);
        }
    }

    @Test
    void 선언이_원문의_어느_XML_에_있어도_밖의_주소를_읽지_않는다() throws Exception {
        java.util.concurrent.atomic.AtomicInteger hits = new java.util.concurrent.atomic.AtomicInteger();
        com.sun.net.httpserver.HttpServer server = listening(hits);
        try {
            String doctype = "<!DOCTYPE x SYSTEM \"" + address(server) + "\">";
            for (String entry : new String[] { "version.xml", "META-INF/container.xml", "Contents/content.hpf", "Contents/section0.xml" }) {
                byte[] hwpx = withEntry(hwpxWith("지어낸 글"), entry, xml -> withDoctype(xml, doctype));

                TextExtraction extraction = TextExtractor.extract(hwpx, "지어낸.hwpx");

                assertThat(hits.get()).as("%s 의 선언이 밖의 주소를 불렀다", entry).isZero();
                assertThat(extraction.outcome()).as(entry).isEqualTo(TextExtraction.Outcome.FAILED);
                assertThat(extraction.reason()).as(entry).isEqualTo("UNREADABLE_FILE");
            }
        }
        finally {
            server.stop(0);
        }
    }

    @Test
    void 이름이_빗금으로_끝나는_항목에_든_선언도_잡는다() throws Exception {
        // zip 은 "이름/" 의 항목을 폴더로 치지만, 그 라이브러리가 "이름"으로 찾으면 JDK 가 "이름/" 의 항목을 내준다.
        java.util.concurrent.atomic.AtomicInteger hits = new java.util.concurrent.atomic.AtomicInteger();
        com.sun.net.httpserver.HttpServer server = listening(hits);
        try {
            String doctype = "<!DOCTYPE x SYSTEM \"" + address(server) + "\">";
            for (String moved : new String[] { "version.xml", "Contents/section0.xml" }) {
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                try (java.util.zip.ZipInputStream in = new java.util.zip.ZipInputStream(
                        new java.io.ByteArrayInputStream(hwpxWith("지어낸 글")));
                        java.util.zip.ZipOutputStream zip = new java.util.zip.ZipOutputStream(out)) {
                    for (java.util.zip.ZipEntry entry = in.getNextEntry(); entry != null; entry = in.getNextEntry()) {
                        byte[] content = in.readAllBytes();
                        boolean target = entry.getName().equals(moved);
                        zip.putNextEntry(new java.util.zip.ZipEntry(target ? moved + "/" : entry.getName()));
                        zip.write(target ? withDoctype(content, doctype) : content);
                        zip.closeEntry();
                    }
                }

                TextExtraction extraction = TextExtractor.extract(out.toByteArray(), "지어낸.hwpx");

                assertThat(hits.get()).as("%s/ 의 선언이 밖의 주소를 불렀다", moved).isZero();
                assertThat(extraction.outcome()).as(moved).isEqualTo(TextExtraction.Outcome.FAILED);
            }
        }
        finally {
            server.stop(0);
        }
    }

    @Test
    void 머리가_한도보다_긴_항목이_든_원문은_읽지_않는다() throws Exception {
        java.util.concurrent.atomic.AtomicInteger hits = new java.util.concurrent.atomic.AtomicInteger();
        com.sun.net.httpserver.HttpServer server = listening(hits);
        try {
            String blanks = " ".repeat(TextExtractor.MAX_PROLOG_BYTES + 1);
            // 한도를 넘는 빈칸의 뒤에 선언을 둔 항목: 끝까지 읽어 보지 않고 거부한다.
            byte[] hidden = withEntry(hwpxWith("지어낸 글"), "version.xml",
                    xml -> withDoctype(xml, blanks + "<!DOCTYPE x SYSTEM \"" + address(server) + "\">"));
            assertThat(TextExtractor.extract(hidden, "지어낸.hwpx").outcome()).isEqualTo(TextExtraction.Outcome.FAILED);
            assertThat(hits.get()).isZero();
            // 빈칸뿐인 항목 (XML 이 아니다): 한도 안이면 넘기고, 한도를 넘으면 그 뒤를 알 수 없으므로 원문을 읽지 않는다.
            assertThat(TextExtractor.extract(withBlankEntry(TextExtractor.MAX_PROLOG_BYTES - 1), "지어낸.hwpx").outcome())
                .isEqualTo(TextExtraction.Outcome.DONE);
            assertThat(TextExtractor.extract(withBlankEntry(TextExtractor.MAX_PROLOG_BYTES + 1), "지어낸.hwpx").outcome())
                .isEqualTo(TextExtraction.Outcome.FAILED);
        }
        finally {
            server.stop(0);
        }
    }

    /** 보통의 hwpx 에 빈칸만 든 항목 하나를 더한 것. */
    private static byte[] withBlankEntry(int blanks) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (java.util.zip.ZipInputStream in = new java.util.zip.ZipInputStream(new java.io.ByteArrayInputStream(hwpxWith("지어낸 글")));
                java.util.zip.ZipOutputStream zip = new java.util.zip.ZipOutputStream(out)) {
            for (java.util.zip.ZipEntry entry = in.getNextEntry(); entry != null; entry = in.getNextEntry()) {
                zip.putNextEntry(new java.util.zip.ZipEntry(entry.getName()));
                zip.write(in.readAllBytes());
                zip.closeEntry();
            }
            zip.putNextEntry(new java.util.zip.ZipEntry("BinData/blank.txt"));
            zip.write(" ".repeat(blanks).getBytes(StandardCharsets.UTF_8));
            zip.closeEntry();
        }
        return out.toByteArray();
    }

    @Test
    void 다른_인코딩으로_적은_선언도_잡는다() throws Exception {
        java.util.concurrent.atomic.AtomicInteger hits = new java.util.concurrent.atomic.AtomicInteger();
        com.sun.net.httpserver.HttpServer server = listening(hits);
        try {
            for (java.nio.charset.Charset charset : new java.nio.charset.Charset[] { StandardCharsets.UTF_16, StandardCharsets.UTF_16LE,
                    StandardCharsets.UTF_16BE }) {
                String xml = "<?xml version=\"1.0\" encoding=\"UTF-16\"?><!DOCTYPE x SYSTEM \"" + address(server) + "\"><x/>";
                byte[] hwpx = withEntry(hwpxWith("지어낸 글"), "version.xml", before -> xml.getBytes(charset));

                TextExtraction extraction = TextExtractor.extract(hwpx, "지어낸.hwpx");

                assertThat(hits.get()).as("%s 로 적은 선언이 밖의 주소를 불렀다", charset).isZero();
                assertThat(extraction.outcome()).as(charset.name()).isEqualTo(TextExtraction.Outcome.FAILED);
            }
        }
        finally {
            server.stop(0);
        }
    }

    @Test
    void XML_이_아닌_항목이_든_보통의_hwpx_는_앞과_같이_읽는다() throws Exception {
        byte[] plain = hwpxWith("지어낸 지침서: 운영지침 G-02 를 따른다");
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (java.util.zip.ZipInputStream in = new java.util.zip.ZipInputStream(new java.io.ByteArrayInputStream(plain));
                java.util.zip.ZipOutputStream zip = new java.util.zip.ZipOutputStream(out)) {
            for (java.util.zip.ZipEntry entry = in.getNextEntry(); entry != null; entry = in.getNextEntry()) {
                zip.putNextEntry(new java.util.zip.ZipEntry(entry.getName()));
                zip.write(in.readAllBytes());
                zip.closeEntry();
            }
            // 그림 같은 붙임: XML 이 아니고, 글자로 읽으면 선언처럼 보이는 토막이 들어 있다.
            zip.putNextEntry(new java.util.zip.ZipEntry("BinData/image1.bin"));
            zip.write(new byte[] { (byte) 0x89, 'P', 'N', 'G', 0, 1, 2, '<', '!', 'D', 'O', 'C', 'T', 'Y', 'P', 'E', ' ', 'x', '>', 3 });
            zip.closeEntry();
        }

        TextExtraction extraction = TextExtractor.extract(out.toByteArray(), "지어낸.hwpx");

        assertThat(extraction.outcome()).isEqualTo(TextExtraction.Outcome.DONE);
        assertThat(extraction.fragments()).isEqualTo(TextExtractor.extract(plain, "지어낸.hwpx").fragments());
        assertThat(extraction.fragments()).extracting(DocumentFragment::text).contains("지어낸 지침서: 운영지침 G-02 를 따른다");
    }

    /** 설치한 제품의 실행 옵션 (deploy/Dockerfile 의 실행 줄에 적는 것). 라이브러리가 바뀌어 앞의 검사가 빠져도 남는 둘째 길이다. */
    private static final List<String> RUNTIME_OPTIONS = List.of("-Djavax.xml.accessExternalDTD=", "-Djavax.xml.accessExternalSchema=");

    @Test
    void 실행_옵션이_있으면_라이브러리를_바로_불러도_밖의_주소를_읽지_않는다() throws Exception {
        java.util.concurrent.atomic.AtomicInteger hits = new java.util.concurrent.atomic.AtomicInteger();
        com.sun.net.httpserver.HttpServer server = listening(hits);
        java.nio.file.Path file = java.nio.file.Files.createTempFile("tabnit-m21-", ".hwpx");
        java.util.Map<String, String> before = new java.util.HashMap<>();
        try {
            java.nio.file.Files.write(file, withEntry(hwpxWith("지어낸 글"), "version.xml",
                    xml -> withDoctype(xml, "<!DOCTYPE x SYSTEM \"" + address(server) + "\">")));
            for (String option : RUNTIME_OPTIONS) {
                String name = option.substring(2, option.length() - 1);
                before.put(name, System.getProperty(name));
                System.setProperty(name, "");
            }
            try {
                kr.dogfoot.hwpxlib.reader.HWPXReader.fromFile(file.toFile());
            }
            catch (Exception refused) {
                // 읽기를 거부하는 것이 뜻한 바다: 밖의 주소에 닿지 않았는지만 본다.
            }
            assertThat(hits.get()).isZero();
        }
        finally {
            for (String option : RUNTIME_OPTIONS) {
                String name = option.substring(2, option.length() - 1);
                if (before.get(name) == null) {
                    System.clearProperty(name);
                }
                else {
                    System.setProperty(name, before.get(name));
                }
            }
            java.nio.file.Files.deleteIfExists(file);
            server.stop(0);
        }
    }

    @Test
    void 설치한_제품의_실행_줄에_밖의_DTD_와_스키마를_읽지_않는_옵션이_있다() throws Exception {
        java.nio.file.Path folder = java.nio.file.Path.of("").toAbsolutePath();
        while (folder != null && !java.nio.file.Files.exists(folder.resolve("deploy/Dockerfile"))) {
            folder = folder.getParent();
        }
        assertThat(folder).as("저장소의 맨 위 (deploy/Dockerfile 이 있는 곳)를 찾아야 한다").isNotNull();
        String entrypoint = java.nio.file.Files.readAllLines(folder.resolve("deploy/Dockerfile")).stream()
            .filter(line -> line.startsWith("ENTRYPOINT"))
            .reduce((first, last) -> last)
            .orElseThrow();
        for (String option : RUNTIME_OPTIONS) {
            assertThat(entrypoint).contains("\"" + option + "\"");
        }
    }
}
