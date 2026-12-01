package io.tracedelta.rag;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import java.util.List;
import org.apache.ibatis.annotations.Delete;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

@Mapper
public interface RagChunkMapper extends BaseMapper<RagChunkEntity> {

    @Select("""
            SELECT * FROM rag_chunk
            WHERE corpus_id = #{corpusId}
            ORDER BY id ASC
            """)
    List<RagChunkEntity> findByCorpusIdOrdered(@Param("corpusId") Long corpusId);

    @Delete("DELETE FROM rag_chunk WHERE corpus_id = #{corpusId}")
    int deleteByCorpusId(@Param("corpusId") Long corpusId);
}
