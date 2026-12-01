package org.example.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Mapper;
import org.example.entity.Knowledge;

/**
 * 知识库 Mapper。
 */
@Mapper
public interface KnowledgeMapper extends BaseMapper<Knowledge> {
}