package org.example.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Mapper;
import org.example.entity.User;

/**
 * 用户表 Mapper：继承 BaseMapper 即自动拥有单表 CRUD 能力
 * @Mapper 告诉 MyBatis 为这个接口生成代理实现并注册成 Spring Bean，
 * 缺了它 Service 里 @Autowired 注入会报 NoSuchBeanDefinitionException
 */
@Mapper
public interface UserMapper extends BaseMapper<User> {
}
