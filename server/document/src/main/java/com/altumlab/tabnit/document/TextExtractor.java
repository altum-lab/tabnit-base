package com.altumlab.tabnit.document;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.text.PDFTextStripper;
import org.apache.poi.xwpf.usermodel.IBodyElement;
import org.apache.poi.xwpf.usermodel.XWPFDocument;
import org.apache.poi.xwpf.usermodel.XWPFParagraph;
import org.apache.poi.xwpf.usermodel.XWPFTable;
import org.apache.poi.xwpf.usermodel.XWPFTableCell;
import org.apache.poi.xwpf.usermodel.XWPFTableRow;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 원문에서 글자를 뽑아 조각으로 나눈다 (기능 6-3, D3 8-1절, D2 AD-601).
 *
 * <p>받는 종류는 파일의 이름의 끝으로 가린다: 글자 파일 (txt, md), PDF, 워드 (docx), 한글 (hwp, hwpx). 그 밖의 종류는 뽑지
 * 않는다 (원문만 보관한다). <b>같은 원문이면 같은 조각이 같은 차례로 나온다</b>: 모델을 쓰지 않고, 시각이나 난수에 기대지
 * 않는다. 원문은 믿을 수 없는 입력이다: 읽다 난 오류는 모두 "읽지 못했다"로 답하고 밖으로 던지지 않는다. 원문의 글을 로그에
 * 남기지 않는다.
 *
 * <p>조각 하나는 문단 하나 (글자 파일은 빈 줄로 나뉜 덩이, PDF 는 쪽 안의 줄, 워드는 문단과 표의 줄, 한글은 문단)다. 아주
 * 긴 문단은 정한 길이로 자른다.
 */
public final class TextExtractor {

    private static final Logger log = LoggerFactory.getLogger(TextExtractor.class);

    /** 조각 하나의 글자의 수의 한도. 넘는 문단은 이 길이로 잘라 여러 조각으로 둔다. */
    static final int MAX_FRAGMENT_CHARS = 2_000;

    /** 개정 하나의 조각의 수의 한도. 넘으면 뽑지 않는다 (일부만 뽑지 않는다). */
    static final int MAX_FRAGMENTS = 20_000;

    private TextExtractor() {
    }

    /**
     * @param fileName 올린 때의 파일의 이름. 종류를 가리는 데만 쓴다
     */
    public static TextExtraction extract(byte[] content, String fileName) {
        String name = fileName == null ? "" : fileName.toLowerCase(Locale.ROOT);
        try {
            List<DocumentFragment> fragments;
            if (name.endsWith(".txt") || name.endsWith(".md")) {
                fragments = plain(content);
            }
            else if (name.endsWith(".pdf")) {
                fragments = pdf(content);
            }
            else if (name.endsWith(".docx")) {
                fragments = word(content);
            }
            else if (name.endsWith(".hwp")) {
                fragments = hwp(content);
            }
            else if (name.endsWith(".hwpx")) {
                fragments = hwpx(content);
            }
            else {
                return TextExtraction.failed(TextExtraction.Outcome.UNSUPPORTED, "UNSUPPORTED_FILE_KIND");
            }
            if (fragments.size() > MAX_FRAGMENTS) {
                return TextExtraction.failed(TextExtraction.Outcome.FAILED, "TOO_MANY_FRAGMENTS");
            }
            return TextExtraction.of(fragments);
        }
        catch (NotText e) {
            return TextExtraction.failed(TextExtraction.Outcome.FAILED, "NOT_UTF8_TEXT");
        }
        catch (Exception | StackOverflowError | OutOfMemoryError e) {
            // 깨졌거나 그 종류가 아닌 파일이다. 까닭의 종류만 남긴다: 문구에는 원문의 조각이 들 수 있다.
            log.warn("원문에서 글자를 뽑지 못했습니다 ({}). 원문은 보관합니다.", e.getClass().getName());
            return TextExtraction.failed(TextExtraction.Outcome.FAILED, "UNREADABLE_FILE");
        }
    }

    /** UTF-8 의 글자가 아니다. */
    private static final class NotText extends RuntimeException {

        private static final long serialVersionUID = 1L;
    }

    /** 글자 파일: 빈 줄로 나뉜 덩이가 조각이다. 자리는 그 덩이의 첫 줄의 번호다. */
    private static List<DocumentFragment> plain(byte[] content) {
        String text;
        try {
            text = StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(content)).toString();
        }
        catch (CharacterCodingException e) {
            throw new NotText();
        }
        if (text.startsWith("﻿")) {
            text = text.substring(1);
        }
        Collector collector = new Collector();
        StringBuilder block = new StringBuilder();
        int first = 0;
        int lineNo = 0;
        for (String line : text.split("\r\n|\r|\n", -1)) {
            lineNo++;
            if (line.isBlank()) {
                collector.add(DocumentFragment.Kind.TEXT, null, "줄 " + first, block.toString());
                block.setLength(0);
                continue;
            }
            if (block.length() == 0) {
                first = lineNo;
            }
            else {
                block.append('\n');
            }
            block.append(line.strip());
        }
        collector.add(DocumentFragment.Kind.TEXT, null, "줄 " + first, block.toString());
        return collector.fragments;
    }

    /** PDF: 쪽마다 글자를 뽑아 줄마다 조각으로 둔다. 자리는 그 쪽 안의 줄의 번호다. */
    private static List<DocumentFragment> pdf(byte[] content) throws IOException {
        Collector collector = new Collector();
        try (PDDocument document = Loader.loadPDF(content)) {
            PDFTextStripper stripper = new PDFTextStripper();
            // 글자의 자리로 차례를 잡는다: 원문에 적힌 차례가 아니라 쪽에 놓인 차례다.
            stripper.setSortByPosition(true);
            stripper.setLineSeparator("\n");
            for (int page = 1; page <= document.getNumberOfPages(); page++) {
                stripper.setStartPage(page);
                stripper.setEndPage(page);
                int lineNo = 0;
                for (String line : stripper.getText(document).split("\n", -1)) {
                    lineNo++;
                    collector.add(DocumentFragment.Kind.TEXT, page, "줄 " + lineNo, line);
                }
            }
        }
        return collector.fragments;
    }

    /** 워드: 본문의 문단과 표의 줄이 조각이다. 자리는 본문 안의 차례다. 표의 줄은 칸을 탭으로 잇는다. */
    private static List<DocumentFragment> word(byte[] content) throws IOException {
        Collector collector = new Collector();
        try (XWPFDocument document = new XWPFDocument(new ByteArrayInputStream(content))) {
            int position = 0;
            for (IBodyElement element : document.getBodyElements()) {
                position++;
                if (element instanceof XWPFParagraph paragraph) {
                    collector.add(DocumentFragment.Kind.TEXT, null, "문단 " + position, paragraph.getText());
                }
                else if (element instanceof XWPFTable table) {
                    int rowNo = 0;
                    for (XWPFTableRow row : table.getRows()) {
                        rowNo++;
                        List<String> cells = new ArrayList<>();
                        for (XWPFTableCell cell : row.getTableCells()) {
                            cells.add(cell.getText().strip());
                        }
                        collector.add(DocumentFragment.Kind.TABLE_ROW, null, "표 " + position + " 의 줄 " + rowNo, String.join("\t", cells));
                    }
                }
            }
        }
        return collector.fragments;
    }

    /** 한글 (hwp): 문단이 조각이다. 표와 글상자 안의 글은 그 문단의 자리에 끼워 읽는다. */
    private static List<DocumentFragment> hwp(byte[] content) throws Exception {
        kr.dogfoot.hwplib.object.HWPFile file = kr.dogfoot.hwplib.reader.HWPReader.fromInputStream(new ByteArrayInputStream(content));
        String text = kr.dogfoot.hwplib.tool.textextractor.TextExtractor.extract(file,
                kr.dogfoot.hwplib.tool.textextractor.TextExtractMethod.InsertControlTextBetweenParagraphText);
        return paragraphs(text);
    }

    /** 한글 (hwpx): 문단이 조각이다. 그 라이브러리는 파일에서만 읽는다: 임시 파일에 적어 읽고 지운다. */
    private static List<DocumentFragment> hwpx(byte[] content) throws Exception {
        Path temporary = Files.createTempFile("tabnit-document-", ".hwpx");
        try {
            Files.write(temporary, content);
            refuseDeclarations(temporary);
            kr.dogfoot.hwpxlib.object.HWPXFile file = kr.dogfoot.hwpxlib.reader.HWPXReader.fromFile(temporary.toFile());
            String text = kr.dogfoot.hwpxlib.tool.textextractor.TextExtractor.extract(file,
                    // 문단의 머리 (번호와 글머리표)는 뽑지 않는다: 문단 모양을 적지 않은 문단에서 그 라이브러리가 실패한다.
                    kr.dogfoot.hwpxlib.tool.textextractor.TextExtractMethod.InsertControlTextBetweenParagraphText, false,
                    new kr.dogfoot.hwpxlib.tool.textextractor.TextMarks().paraSeparatorAnd("\n").lineBreakAnd("\n"));
            return paragraphs(text);
        }
        finally {
            Files.deleteIfExists(temporary);
        }
    }

    /**
     * hwpx (zip) 안의 XML 가운데 문서 유형의 선언 (DOCTYPE)이 든 것이 있으면 읽지 않는다 (카드 M-21).
     *
     * <p>그 라이브러리는 XML 을 막는 설정 없이 읽는다: 선언이 가리키는 밖의 개체 (서버의 파일, 내부의 주소)를 읽어 온다. 한글이
     * 만든 hwpx 에는 선언이 없으므로, 선언이 있으면 원문 전체를 읽지 못한 것으로 한다. 항목마다 그 라이브러리가 쓰는 것과 같은
     * 파서로 머리만 읽어 본다 (뿌리의 요소에서 멈춘다): 글자의 인코딩을 바꿔 적은 선언도 같은 눈으로 본다. 이 읽기는 밖의 것을
     * 읽지 않게 막아 두었고, 선언을 만나면 그 자리에서 멈춘다. XML 이 아닌 항목 (그림 따위)은 읽히지 않으므로 넘긴다.
     * 머리가 한도 ({@link #MAX_PROLOG_BYTES})를 넘게 긴 항목이 있어도 원문을 읽지 않는다 (그 뒤에 선언이 있는지 알 수 없다).
     */
    private static void refuseDeclarations(Path file) throws Exception {
        javax.xml.parsers.SAXParserFactory factory = javax.xml.parsers.SAXParserFactory.newInstance();
        factory.setNamespaceAware(true);
        factory.setFeature("http://xml.org/sax/features/external-general-entities", false);
        factory.setFeature("http://xml.org/sax/features/external-parameter-entities", false);
        factory.setFeature("http://apache.org/xml/features/nonvalidating/load-external-dtd", false);
        try (java.util.zip.ZipFile zip = new java.util.zip.ZipFile(file.toFile())) {
            // 이름이 빗금으로 끝나는 항목 (폴더)도 본다: 그 라이브러리가 "이름"으로 찾으면 JDK 가 "이름/" 의 항목을 내준다.
            for (java.util.zip.ZipEntry entry : java.util.Collections.list(zip.entries())) {
                Prolog prolog = new Prolog();
                javax.xml.parsers.SAXParser parser = factory.newSAXParser();
                parser.getXMLReader().setProperty("http://xml.org/sax/properties/lexical-handler", prolog);
                Bounded bounded = null;
                try (java.io.InputStream in = zip.getInputStream(entry)) {
                    bounded = new Bounded(in);
                    parser.parse(bounded, prolog);
                }
                catch (org.xml.sax.SAXException | IOException e) {
                    // 머리를 다 봤거나 (Prolog 가 멈췄다), XML 로 읽히지 않는 항목이다. 선언을 봤는지는 아래에서 가린다.
                }
                // 머리가 한도를 넘게 긴 항목은 그 뒤에 선언이 있는지 알 수 없다: 넘기지 않고 원문을 읽지 않는다.
                if (prolog.declared || (bounded != null && bounded.exceeded)) {
                    throw new DeclaresDoctype();
                }
            }
        }
    }

    /** XML 의 머리를 본다: 문서 유형의 선언이 있는지 적고, 선언이나 뿌리의 요소를 만나면 멈춘다. */
    private static final class Prolog extends org.xml.sax.ext.DefaultHandler2 {

        private boolean declared;

        @Override
        public void startDTD(String name, String publicId, String systemId) throws org.xml.sax.SAXException {
            this.declared = true;
            throw new org.xml.sax.SAXException("DOCTYPE");
        }

        @Override
        public void startElement(String uri, String localName, String qName, org.xml.sax.Attributes attributes)
                throws org.xml.sax.SAXException {
            throw new org.xml.sax.SAXException("ROOT");
        }
    }

    /** 머리를 읽어 볼 때 항목 하나에서 읽는 바이트의 한도. 한글이 만든 XML 의 머리 (선언과 뿌리의 요소의 시작)는 이보다 훨씬 짧다. */
    static final int MAX_PROLOG_BYTES = 1 << 20;

    /** 정한 한도까지만 읽히는 흐름. 넘으면 그렇다고 적고 읽기를 끊는다. */
    private static final class Bounded extends java.io.FilterInputStream {

        private long count;

        private boolean exceeded;

        Bounded(java.io.InputStream in) {
            super(in);
        }

        @Override
        public int read() throws IOException {
            int one = super.read();
            if (one >= 0) {
                counted(1);
            }
            return one;
        }

        @Override
        public int read(byte[] buffer, int offset, int length) throws IOException {
            int read = super.read(buffer, offset, length);
            if (read > 0) {
                counted(read);
            }
            return read;
        }

        private void counted(int read) throws IOException {
            this.count += read;
            if (this.count > MAX_PROLOG_BYTES) {
                this.exceeded = true;
                throw new IOException("PROLOG_TOO_LONG");
            }
        }
    }

    /** 원문 안의 XML 에 문서 유형의 선언이 있거나, 있는지 알 수 없다. 읽지 않는다. */
    private static final class DeclaresDoctype extends RuntimeException {
    }

    /** 줄마다 문단인 글을 조각으로 나눈다. 자리는 문단의 차례다. */
    private static List<DocumentFragment> paragraphs(String text) {
        Collector collector = new Collector();
        int position = 0;
        for (String line : (text == null ? "" : text).split("\r\n|\r|\n", -1)) {
            position++;
            collector.add(DocumentFragment.Kind.TEXT, null, "문단 " + position, line);
        }
        return collector.fragments;
    }

    /** 조각을 차례대로 모은다. 빈 것은 버리고, 저장할 수 없는 글자는 빼고, 긴 것은 자른다. */
    private static final class Collector {

        private final List<DocumentFragment> fragments = new ArrayList<>();

        void add(DocumentFragment.Kind kind, Integer pageNo, String locator, String raw) {
            if (raw == null) {
                return;
            }
            // 저장소에 둘 수 없는 글자 (NUL)와 보이지 않는 제어 글자를 뺀다. 탭과 줄바꿈은 둔다.
            StringBuilder cleaned = new StringBuilder(raw.length());
            raw.codePoints().filter(c -> c == '\t' || c == '\n' || (c >= 0x20 && c != 0x7F && !(c >= 0xD800 && c <= 0xDFFF)))
                .forEach(cleaned::appendCodePoint);
            // 글자를 한 꼴 (NFC)로 맞춘다: 풀어 쓴 한글 (NFD. 어떤 PDF 와 파일이 그렇다)도 모아 쓴 글자로 찾고 견준다.
            String text = java.text.Normalizer.normalize(cleaned.toString(), java.text.Normalizer.Form.NFC).strip();
            int part = 0;
            while (!text.isEmpty() && this.fragments.size() <= MAX_FRAGMENTS) {
                int end = Math.min(text.length(), MAX_FRAGMENT_CHARS);
                // 짝을 이루는 글자 (서로게이트)의 가운데에서 자르지 않는다.
                if (end < text.length() && Character.isHighSurrogate(text.charAt(end - 1))) {
                    end--;
                }
                part++;
                this.fragments.add(new DocumentFragment(this.fragments.size() + 1, kind, pageNo, part == 1 ? locator : locator + " (" + part + ")",
                        text.substring(0, end)));
                text = text.substring(end).strip();
            }
        }
    }
}
