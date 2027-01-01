package com.weepwood.imgapi.dto.resp;

import com.weepwood.imgapi.entity.MigrationJob;
import lombok.Getter;
import lombok.Setter;

import java.util.ArrayList;
import java.util.List;

@Setter
@Getter
public class MigrationReadinessDTO {
    private boolean ready;
    private boolean ossConfigured;
    private com.weepwood.imgapi.service.OssCapabilityProbe.ReadCheck ossConnection;
    private boolean sourcePathConfigured;
    private boolean sourcePathReadable;
    private boolean noActiveJob;
    private long pendingCount;
    private int sampleSize;
    private int sampleReadableCount;
    private int sampleMissingCount;
    private int sampleInvalidCount;
    private String recommendedMode;
    private String recommendedAction;
    private MigrationJob activeJob;
    private List<String> warnings = new ArrayList<>();
}
