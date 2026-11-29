package com.altumlab.tabnit.pack;

/** 입력 파일의 종류 (D6 7절, D2 AD-84). */
public enum MappingFileFormat {

    /** CSV. `tabnit:Csv` */
    CSV,

    /** 엑셀. `tabnit:Xlsx` */
    XLSX,

    /** 표 모양의 JSON: 행마다 객체 하나인 목록. `tabnit:Json` (D2 AD-478) */
    JSON
}
