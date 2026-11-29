package io.tracedelta.report;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import java.util.List;
import org.apache.ibatis.annotations.Delete;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

@Mapper
public interface EvalDiffReportMapper extends BaseMapper<EvalDiffReportEntity> {

    @Select("""
            SELECT id FROM eval_diff_report
            WHERE base_run_id = #{runId} OR candidate_run_id = #{runId}
            ORDER BY id ASC
            """)
    List<Long> findIdsByRunId(@Param("runId") Long runId);

    @Delete("DELETE FROM eval_diff_report WHERE base_run_id = #{runId} OR candidate_run_id = #{runId}")
    int deleteByRunId(@Param("runId") Long runId);
}
