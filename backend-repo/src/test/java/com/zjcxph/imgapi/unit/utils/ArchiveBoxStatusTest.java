package com.zjcxph.imgapi.unit.utils;

import com.zjcxph.imgapi.utils.ArchiveBoxStatus;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

class ArchiveBoxStatusTest {
    @Test
    void emptyFilterDoesNotImplyNormal() {
        assertThat(ArchiveBoxStatus.filter(" ")).isNull();
        assertThat(ArchiveBoxStatus.forWrite(null)).isEqualTo("NORMAL");
        assertThat(ArchiveBoxStatus.filter(" 缺失 ")).isEqualTo("MISSING");
        assertThat(ArchiveBoxStatus.filter("正常（箱号冲突）")).isEqualTo("CONFLICT");
        assertThat(ArchiveBoxStatus.filter("存放在其他箱子")).isEqualTo("MISPLACED");
        assertThat(ArchiveBoxStatus.filter("other")).isEqualTo("OTHER");
        assertThatIllegalArgumentException().isThrownBy(() -> ArchiveBoxStatus.filter("unsupported"));
    }
}
