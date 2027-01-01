package com.weepwood.imgapi.repository;

import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.PreparedStatementSetter;
import org.springframework.jdbc.core.RowMapper;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.List;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class ArchiveReadObservationRepositoryTest {
    private final JdbcTemplate jdbc=mock(JdbcTemplate.class);
    private final ArchiveReadObservationRepository repo=new ArchiveReadObservationRepository(jdbc);

    @Test
    void existingStatisticsFunctionReturnsOnlyCandidateReferenceAndState() throws Exception {
        var ps=mock(PreparedStatement.class);
        var rs=mock(ResultSet.class);
        when(rs.getString("master_id")).thenReturn("42");
        when(rs.getString("selection_state")).thenReturn("SINGLE_SOURCE_CANDIDATE");
        when(rs.getString("candidate_statistics_id")).thenReturn("7");
        when(rs.getObject("linked_count_lower_bound",Integer.class)).thenReturn(1);
        when(rs.getInt("rule_version")).thenReturn(1);
        when(jdbc.query(contains("app.archive_statistics_candidate_v1(?)"),any(PreparedStatementSetter.class),any(RowMapper.class)))
                .thenAnswer(call->{
                    call.<PreparedStatementSetter>getArgument(1).setValues(ps);
                    return List.of(call.<RowMapper<?>>getArgument(2).mapRow(rs,0));
                });
        var result=repo.statistics(42L);
        assertThat(result.archiveId()).isEqualTo("42");
        assertThat(result.candidateStatisticsId()).isEqualTo("7");
        verify(ps).setLong(1,42L);
    }

    @Test
    void scanCountBindsLimitAndTargetAndDoesNotReadImages() throws Exception {
        var ps=mock(PreparedStatement.class);
        var rs=mock(ResultSet.class);
        when(rs.getString("master_id")).thenReturn("42");
        when(rs.getObject("linked_count",Long.class)).thenReturn(1001L);
        when(jdbc.query(contains("FROM app.mr_scan"),any(PreparedStatementSetter.class),any(RowMapper.class)))
                .thenAnswer(call->{
                    String sql=call.getArgument(0);
                    assertThat(sql).contains("s.archive_id=a.id AND s.uploadflag<>0","LIMIT ?","a.id=?")
                            .doesNotContain("filename","oss_url");
                    call.<PreparedStatementSetter>getArgument(1).setValues(ps);
                    return List.of(call.<RowMapper<?>>getArgument(2).mapRow(rs,0));
                });
        assertThat(repo.images(42L).activeLinkedRowCountLowerBound()).isEqualTo(1001L);
        verify(ps).setLong(1,1001L);
        verify(ps).setLong(2,42L);
    }

    @Test
    void boxCountIsBoundedAndIncludesAllLinkedStatesWithoutLocation() throws Exception {
        var ps=mock(PreparedStatement.class);
        var rs=mock(ResultSet.class);
        when(rs.getString("master_id")).thenReturn("42");
        when(rs.getObject("linked_count",Integer.class)).thenReturn(51);
        when(jdbc.query(contains("FROM app.mr_archive_box_record"),any(PreparedStatementSetter.class),any(RowMapper.class)))
                .thenAnswer(call->{
                    assertThat((String)call.getArgument(0)).contains("b.archive_id=a.id LIMIT 51","a.id=?")
                            .doesNotContain("box_no","remark","status");
                    call.<PreparedStatementSetter>getArgument(1).setValues(ps);
                    return List.of(call.<RowMapper<?>>getArgument(2).mapRow(rs,0));
                });
        assertThat(repo.boxes(42L).linkedCountLowerBound()).isEqualTo(51);
        verify(ps).setLong(1,42L);
    }

    @Test
    void missingOrDuplicateObservationIsNotZero() {
        when(jdbc.query(anyString(),any(PreparedStatementSetter.class),any(RowMapper.class))).thenReturn(List.of(),List.of("one","two"));
        assertThatThrownBy(()->repo.images(42L)).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(()->repo.statistics(42L)).isInstanceOf(IllegalStateException.class);
    }
}
