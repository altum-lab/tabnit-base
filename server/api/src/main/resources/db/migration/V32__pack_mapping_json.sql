-- 표 모양의 JSON 파일을 받는 입력 자료 (카드 C-18, D2 AD-478, AD-482, D5 2절 pack_mapping).
-- 파일의 종류에 JSON 을 더한다. 시트 이름은 여전히 엑셀에만 있다 (pack_mapping_sheet_ck 는 그대로다).

alter table pack_mapping drop constraint pack_mapping_file_format_ck;
alter table pack_mapping
    add constraint pack_mapping_file_format_ck check (file_format in ('CSV', 'XLSX', 'JSON'));

-- 판의 항목의 행 번호: JSON 에는 열 이름의 줄이 없어 첫 객체가 1행이다 (D2 AD-482). CSV 와 엑셀은 읽개가 2 부터 매긴다.
alter table edition_item drop constraint edition_item_row_no_ck;
alter table edition_item
    add constraint edition_item_row_no_ck check (row_no >= 1);
