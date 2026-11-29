package io.tracedelta.evaluator;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import java.util.List;
import org.apache.ibatis.annotations.Delete;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

@Mapper
public interface EvalScoreMapper extends BaseMapper<EvalScoreEntity> {

    @Select("""
            SELECT * FROM eval_score
            WHERE eval_result_id = #{evalResultId}
            ORDER BY assertion_index ASC, id ASC
            """)
    List<EvalScoreEntity> findByResultIdOrdered(@Param("evalResultId") Long evalResultId);

    @Select("""
            SELECT * FROM eval_score
            WHERE run_id = #{runId}
            ORDER BY eval_result_id ASC, assertion_index ASC, id ASC
            """)
    List<EvalScoreEntity> findByRunIdOrdered(@Param("runId") Long runId);

    @Delete("DELETE FROM eval_score WHERE eval_result_id = #{evalResultId}")
    int deleteByResultId(@Param("evalResultId") Long evalResultId);

    @Delete("DELETE FROM eval_score WHERE run_id = #{runId}")
    int deleteByRunId(@Param("runId") Long runId);

    @Select("""
            SELECT evaluator_type AS evaluatorType,
                   COUNT(*) AS totalCount,
                   SUM(CASE WHEN passed = TRUE THEN 1 ELSE 0 END) AS passedCount,
                   ROUND(AVG(score), 4) AS avgScore
            FROM eval_score
            WHERE run_id = #{runId}
            GROUP BY evaluator_type
            ORDER BY evaluator_type ASC
            """)
    List<EvaluatorBreakdownRow> aggregateByEvaluatorType(@Param("runId") Long runId);
}
