package org.example.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Mapper;
import org.example.entity.Ticket;

/**
 * 工单 Mapper：继承 BaseMapper 即拥有单表 CRUD 与分页能力。
 */
@Mapper
public interface TicketMapper extends BaseMapper<Ticket> {
}