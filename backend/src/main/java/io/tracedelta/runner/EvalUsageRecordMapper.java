package io.tracedelta.runner;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Delete;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

@Mapper
public interface EvalUsageRecordMapper extends BaseMapper<EvalUsageRecordEntity> {

    @Delete("DELETE FROM eval_usage_record WHERE run_id = #{runId}")
    int deleteByRunId(@Param("runId") Long runId);
}
