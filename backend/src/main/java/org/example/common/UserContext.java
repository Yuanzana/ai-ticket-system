package org.example.common;

import cn.dev33.satoken.stp.StpUtil;
import org.example.entity.User;
import org.example.mapper.UserMapper;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/**
 * 当前登录用户只读门面：业务层通过它获取当前用户，避免到处写 StpUtil。
 * 仅在已登录的请求线程内调用；未登录调用 getLoginIdAsLong 会抛 NotLoginException。
 *
 * 用户实体走 {@link UserCache}（60s TTL），避免 /user/me 与鉴权链路重复查库。
 */
@Component
public class UserContext {

    @Autowired
    private UserMapper userMapper;

    @Autowired
    private UserCache userCache;

    /** 当前登录用户 ID */
    public Long getCurrentUserId() {
        return StpUtil.getLoginIdAsLong();
    }

    /** 当前登录用户实体（短 TTL 缓存，未命中回源数据库） */
    public User getCurrentUser() {
        return userCache.get(getCurrentUserId(), userMapper::selectById);
    }

    /** 当前登录用户角色 */
    public String getCurrentRole() {
        User user = getCurrentUser();
        return user == null ? null : user.getRole();
    }
}
