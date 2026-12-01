package org.example.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Mapper;
import org.example.entity.TicketLog;

/**
 * 工单状态审计 Mapper。
 */
@Mapper
public interface TicketLogMapper extends BaseMapper<TicketLog> {
}
