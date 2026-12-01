package org.example.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Mapper;
import org.example.entity.VectorTask;

/**
 * 向量同步任务 Mapper。
 */
@Mapper
public interface VectorTaskMapper extends BaseMapper<VectorTask> {
}
