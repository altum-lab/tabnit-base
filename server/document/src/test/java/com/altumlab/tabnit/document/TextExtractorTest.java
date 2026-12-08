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
}
