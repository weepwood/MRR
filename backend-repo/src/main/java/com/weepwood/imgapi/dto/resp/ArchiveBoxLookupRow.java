package com.weepwood.imgapi.dto.resp;

/** 按输入顺序返回，不输出装箱备注、统计候选、内部 ID 或并发版本。 */
public record ArchiveBoxLookupRow(String bah, String sjh, String boxNo, String status) {}
