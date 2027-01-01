package com.weepwood.imgapi.utils;

import java.util.function.LongSupplier;

/**
 * 分页工具类
 * 提供统一的分页参数计算功能
 */
public final class PaginationUtils {

    private PaginationUtils() {
        // 防止实例化
    }

    /**
     * 根据页码和每页大小计算偏移量
     *
     * @param page 页码（从1开始）
     * @param size 每页大小
     * @return 偏移量
     */
    public static int calculateOffset(int page, int size) {
        validatePageParams(page, size);
        long offset = (page - 1L) * size;
        if (offset > Integer.MAX_VALUE) {
            throw new IllegalArgumentException("分页偏移量超过允许范围，请缩小页码");
        }
        return (int) offset;
    }

    /**
     * 用于同一快照下的 LIMIT / OFFSET 查询。首页或非空尾页未填满时可直接推导总数，
     * 满页和非首页空页仍须用相同筛选条件计数。
     */
    public static long resolveTotal(int page, int size, int rowCount, LongSupplier exactCount) {
        long offset = calculateOffset(page, size);
        if (rowCount < size && (page == 1 || rowCount > 0)) {
            return offset + rowCount;
        }
        return exactCount.getAsLong();
    }

    /**
     * 验证分页参数的合法性
     *
     * @param page 页码
     * @param size 每页大小
     * @throws IllegalArgumentException 如果参数不合法
     */
    public static void validatePageParams(int page, int size) {
        if (page < 1) {
            throw new IllegalArgumentException("页码必须大于等于1");
        }
        if (size < 1 || size > 1000) {
            throw new IllegalArgumentException("每页大小必须在1-1000之间");
        }
    }
}
