package com.procuremate.kb.infra;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/** {@link ChunkStore} 的纯函数小测：ILIKE 通配符转义不依赖 PG 连接。 */
@Tag("unit")
class ChunkStoreTest {

    @Test
    @DisplayName("escapeLike 转义 %、_ 与转义符 \\ 本身")
    void escapeLikeEscapesWildcardsAndEscapeChar() {
        assertThat(ChunkStore.escapeLike("HT-2025-001")).isEqualTo("HT-2025-001");
        assertThat(ChunkStore.escapeLike("a_b%c\\d")).isEqualTo("a\\_b\\%c\\\\d");
    }

    @Test
    @DisplayName("escapeLike 对 null 返回空串")
    void escapeLikeHandlesNull() {
        assertThat(ChunkStore.escapeLike(null)).isEmpty();
    }
}
