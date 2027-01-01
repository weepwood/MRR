package com.weepwood.imgapi.unit.utils;

import com.weepwood.imgapi.utils.ArchiveBoxStatus;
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
        assertThat(ArchiveBoxStatus.filter("位置不一致")).isEqualTo("MISPLACED");
        assertThat(ArchiveBoxStatus.forWrite("箱号冲突")).isEqualTo("CONFLICT");
        assertThat(ArchiveBoxStatus.filter("冲突")).isEqualTo("CONFLICT");
        assertThat(ArchiveBoxStatus.forWrite("其他异常")).isEqualTo("OTHER");
        assertThat(ArchiveBoxStatus.filter("其他")).isEqualTo("OTHER");
        assertThat(ArchiveBoxStatus.filter("other")).isEqualTo("OTHER");
        assertThatIllegalArgumentException().isThrownBy(() -> ArchiveBoxStatus.filter("unsupported"));
    }
}
