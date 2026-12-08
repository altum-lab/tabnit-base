-- M-06: 개정마다 그 개정의 제목을 적는다 (D5 6-2절). 확정할 때 엔진에 넘기는 제목은 그 개정의 것이다:
-- 문서의 제목 (document.title)은 마지막으로 올린 개정의 것이라, 뒤 개정의 초안을 올린 뒤에 앞 개정을 확정하면 달라진다.
alter table document_revision add column title text;
update document_revision r set title = d.title from document d where d.id = r.document_id;
alter table document_revision alter column title set not null;
