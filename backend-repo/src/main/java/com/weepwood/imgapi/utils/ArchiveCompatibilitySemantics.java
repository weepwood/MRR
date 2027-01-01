package com.weepwood.imgapi.utils;

import java.util.Map;

/** Describes legacy read projections; never confers source authority. */
public final class ArchiveCompatibilitySemantics {
    private ArchiveCompatibilitySemantics() {}
    public static final String ATTRIBUTE_SOURCE = "LEGACY_MASTER_PROJECTION";
    public static final Map<String,Object> DETAIL = Map.of(
            "attributeSource", ATTRIBUTE_SOURCE,
            "sourceStatisticsIdSemantics", "LEGACY_BACKFILL_ANCHOR",
            "scanPageCountSemantics", "SUM_OF_STORED_PAGE_VALUES");
}
