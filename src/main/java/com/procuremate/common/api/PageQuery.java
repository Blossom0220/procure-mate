package com.procuremate.common.api;

/**
 * 分页参数规范化：{@code page} 从 1 开始，{@code size} 上限 100（docs/03 第 3.1 节）。
 *
 * <p>放在一个地方，避免每个 Controller 各写一份边界判断。
 */
public record PageQuery(int page, int size) {

    public static final int MAX_SIZE = 100;

    public static PageQuery of(Integer page, Integer size) {
        int p = page == null || page < 1 ? 1 : page;
        int s = size == null || size < 1 ? 20 : Math.min(size, MAX_SIZE);
        return new PageQuery(p, s);
    }

    public int offset() {
        return (page - 1) * size;
    }
}
