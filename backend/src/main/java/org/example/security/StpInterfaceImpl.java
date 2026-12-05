package org.example.security;

import cn.dev33.satoken.stp.StpInterface;
import org.example.common.UserCache;
import org.example.entity.User;
import org.example.mapper.UserMapper;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Sa-Token 权限数据源：告诉框架某个登录账号拥有哪些角色/权限。
 * @SaCheckRole("admin") 与 StpUtil.checkRole 都依赖这里返回的角色列表。
 *
 * 角色查询走 {@link UserCache}，避免每个受限请求都打一次 user 表。
 */
@Component
public class StpInterfaceImpl implements StpInterface {

    @Autowired
    private UserMapper userMapper;

    @Autowired
    private UserCache userCache;

    @Autowired
    private org.example.service.RbacService rbacService;

    @Override
    public List<String> getPermissionList(Object loginId, String loginType) {
        // 第二阶段：权限点来自 role_permission（admin 隐式全量），供 @SaCheckPermission 使用
        User user = userCache.get(Long.parseLong(loginId.toString()), userMapper::selectById);
        return user == null ? Collections.emptyList() : rbacService.permissionsOf(user.getRole());
    }

    @Override
    public List<String> getRoleList(Object loginId, String loginType) {
        List<String> roles = new ArrayList<>();
        User user = userCache.get(Long.parseLong(loginId.toString()), userMapper::selectById);
        if (user != null && user.getRole() != null) {
            roles.add(user.getRole());
        }
        return roles;
    }
}
