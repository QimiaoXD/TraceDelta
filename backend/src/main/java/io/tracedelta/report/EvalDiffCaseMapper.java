package io.tracedelta.report;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Delete;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

@Mapper
public interface EvalDiffCaseMapper extends BaseMapper<EvalDiffCaseEntity> {

    @Delete("DELETE FROM eval_diff_case WHERE diff_id = #{diffId}")
    int deleteByDiffId(@Param("diffId") Long diffId);

    @Delete("""
            DELETE FROM eval_diff_case
            WHERE diff_id IN (
                SELECT id FROM eval_diff_report
                WHERE base_run_id = #{runId} OR candidate_run_id = #{runId}
            )
            """)
    int deleteByRunId(@Param("runId") Long runId);
}
