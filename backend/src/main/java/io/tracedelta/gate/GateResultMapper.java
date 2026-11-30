package io.tracedelta.gate;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import java.util.List;
import org.apache.ibatis.annotations.Delete;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

@Mapper
public interface GateResultMapper extends BaseMapper<GateResultEntity> {

    @Select("""
            SELECT * FROM gate_result
            WHERE scope = #{scope} AND target_id = #{targetId}
            ORDER BY evaluated_at DESC, id DESC
            """)
    List<GateResultEntity> findByScopeAndTargetOrdered(
            @Param("scope") String scope,
            @Param("targetId") Long targetId);

    @Delete("DELETE FROM gate_result WHERE scope = #{scope} AND target_id = #{targetId}")
    int deleteByScopeAndTarget(@Param("scope") String scope, @Param("targetId") Long targetId);

    @Delete("""
            DELETE FROM gate_result
            WHERE scope = 'DIFF'
              AND target_id IN (
                  SELECT id FROM eval_diff_report
                  WHERE base_run_id = #{runId} OR candidate_run_id = #{runId}
              )
            """)
    int deleteDiffResultsByRunId(@Param("runId") Long runId);
}
