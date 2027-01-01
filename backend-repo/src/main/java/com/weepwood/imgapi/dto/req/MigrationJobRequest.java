package com.weepwood.imgapi.dto.req;

import lombok.Getter;
import lombok.Setter;

@Setter
@Getter
public class MigrationJobRequest {

    /** pilot / batch / full */
    private String mode = "pilot";

    /** archive: 按上架号降序逐本；scan/null: 兼容原图片任务。 */
    private String migrationUnit;
    private String minSjh;
    private String maxSjh;

    /** pilot、batch 模式的最大处理数量；full 模式忽略该值。 */
    private Integer limit;

    /** 可选目录范围；为空时按全部待迁移记录处理。 */
    private String folder;

    /** full 模式必须填写固定确认短语，避免误触。 */
    private String confirmation;
}
