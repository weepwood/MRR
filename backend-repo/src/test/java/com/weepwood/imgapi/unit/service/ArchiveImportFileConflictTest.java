package com.weepwood.imgapi.unit.service;

import com.weepwood.imgapi.security.MedicalAccess;
import com.weepwood.imgapi.service.ScanDataExchangeService;
import com.weepwood.imgapi.service.ArchiveBoxDataExchangeService;
import com.weepwood.imgapi.service.importer.TabularImportFileReader;
import org.junit.jupiter.api.Test;
import org.springframework.cache.CacheManager;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;
import java.nio.charset.StandardCharsets;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;

class ArchiveImportFileConflictTest {
    private final JdbcTemplate jdbc = mock(JdbcTemplate.class);
    private final MedicalAccess access = mock(MedicalAccess.class);
    private final CacheManager cache = mock(CacheManager.class);
    private final TabularImportFileReader reader = new TabularImportFileReader();

    private static MockMultipartFile csv(String content) {
        return new MockMultipartFile("file","synthetic.csv","text/csv",content.getBytes(StandardCharsets.UTF_8));
    }

    @Test
    void scanConflictStopsBeforeStagingInBothModes() throws Exception {
        var service = new ScanDataExchangeService(jdbc,reader,cache,access);
        for (boolean preview : new boolean[]{true,false}) {
            var result = service.importScans(csv("""
                    sjh,bah,brxh,folder,filename,btype,filesize
                    20000001,10000001,1,synthetic,1.jpg,1,100
                    20000001,10000002,2,synthetic,2.jpg,1,100
                    20000001,10000001,1,synthetic,1.jpg,1,100
                    """),preview);
            assertThat(result.canImport()).isFalse();
            assertThat(result.errorRows()).isEqualTo(3);
            assertThat(result.insertedRows()).isZero();
        }
        verifyNoInteractions(jdbc,access,cache);
    }

    @Test
    void boxAliasesStopBeforeStagingInBothModes() throws Exception {
        var service = new ArchiveBoxDataExchangeService(jdbc,reader,access,cache);
        for (boolean preview : new boolean[]{true,false}) {
            var result = service.importArchiveBoxes(csv("""
                    bah,sjh,box_no,expected_box_no,status,remark
                    10000001,20000001,1,1,NORMAL,
                    10000001,020000001,2,2,NORMAL,
                    """),preview);
            assertThat(result.canImport()).isFalse();
            assertThat(result.errorRows()).isEqualTo(2);
            assertThat(result.insertedRows()).isZero();
        }
        verifyNoInteractions(jdbc,access,cache);
    }
}
