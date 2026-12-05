package org.example.service;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import org.example.common.BusinessException;
import org.example.common.cache.CacheService;
import org.example.entity.Department;
import org.example.entity.Permission;
import org.example.entity.RolePermission;
import org.example.entity.User;
import org.example.mapper.DepartmentMapper;
import org.example.mapper.PermissionMapper;
import org.example.mapper.RolePermissionMapper;
import org.example.mapper.UserMapper;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * RBAC 与组织架构（第二阶段）。
 *
 * 兼容策略：
 * - admin 隐式拥有全部权限点（不依赖 role_permission 表，避免管理员被自己锁死）；
 * - 其余角色按 role_permission 授权；老逻辑的 @SaCheckRole("admin") 保持不变，
 *   新增的管理端接口改用 @SaCheckPermission，两者可以并存；
 * - 权限列表缓存 5 分钟，改授权时主动失效。
 */
@Service
public class RbacService {

    private static final String PERM_CACHE_PREFIX = "ticket:rbac:perm:";
    private static final Duration PERM_TTL = Duration.ofMinutes(5);

    @Autowired
    private PermissionMapper permissionMapper;

    @Autowired
    private RolePermissionMapper rolePermissionMapper;

    @Autowired
    private DepartmentMapper departmentMapper;

    @Autowired
    private UserMapper userMapper;

    @Autowired
    private CacheService cacheService;

    /** 某角色拥有的权限编码；admin 返回全部。 */
    @SuppressWarnings("unchecked")
    public List<String> permissionsOf(String role) {
        if (role == null || role.isBlank()) {
            return List.of();
        }
        String key = PERM_CACHE_PREFIX + role;
        Object cached = cacheService.get(key, List.class);
        if (cached instanceof List<?> list) {
            return list.stream().map(String::valueOf).collect(Collectors.toList());
        }
        List<String> codes;
        if ("admin".equalsIgnoreCase(role)) {
            codes = permissionMapper.selectList(Wrappers.<Permission>lambdaQuery())
                    .stream().map(Permission::getCode).collect(Collectors.toList());
        } else {
            codes = rolePermissionMapper.selectList(Wrappers.<RolePermission>lambdaQuery()
                            .eq(RolePermission::getRole, role))
                    .stream().map(RolePermission::getPermissionCode).collect(Collectors.toList());
        }
        cacheService.set(key, codes, PERM_TTL);
        return codes;
    }

    public List<Permission> allPermissions() {
        return permissionMapper.selectList(Wrappers.<Permission>lambdaQuery()
                .orderByAsc(Permission::getModule, Permission::getCode));
    }

    public List<String> roles() {
        return rolePermissionMapper.selectList(Wrappers.<RolePermission>lambdaQuery())
                .stream().map(RolePermission::getRole).distinct().sorted().collect(Collectors.toList());
    }

    /** 覆盖式授权：先删后插，同一事务。admin 角色不允许改（它隐式全量）。 */
    @Transactional
    public void setRolePermissions(String role, List<String> codes) {
        if (role == null || role.isBlank()) {
            throw BusinessException.badRequest("角色不能为空");
        }
        if ("admin".equalsIgnoreCase(role)) {
            throw BusinessException.badRequest("admin 角色默认拥有全部权限，不可修改");
        }
        Set<String> valid = permissionMapper.selectList(Wrappers.<Permission>lambdaQuery())
                .stream().map(Permission::getCode).collect(Collectors.toSet());
        for (String c : codes) {
            if (!valid.contains(c)) {
                throw BusinessException.badRequest("未知权限编码：" + c);
            }
        }
        rolePermissionMapper.delete(Wrappers.<RolePermission>lambdaQuery().eq(RolePermission::getRole, role));
        for (String c : codes.stream().distinct().collect(Collectors.toList())) {
            RolePermission rp = new RolePermission();
            rp.setRole(role);
            rp.setPermissionCode(c);
            rolePermissionMapper.insert(rp);
        }
        cacheService.delete(PERM_CACHE_PREFIX + role);
    }

    public List<Department> allDepartments() {
        return departmentMapper.selectList(Wrappers.<Department>lambdaQuery().orderByAsc(Department::getId));
    }

    /**
     * 部门数据范围：本部门 + 所有下级部门内的用户 ID。
     * 用户没有部门时返回空集合（宁可看不到，也不越界）。
     */
    public Set<Long> deptScopeUserIds(Long userId) {
        User u = userId == null ? null : userMapper.selectById(userId);
        if (u == null || u.getDeptId() == null) {
            return Set.of();
        }
        List<Department> all = allDepartments();
        Set<Long> depts = new HashSet<>();
        Deque<Long> stack = new ArrayDeque<>();
        stack.push(u.getDeptId());
        while (!stack.isEmpty()) {
            Long cur = stack.pop();
            if (!depts.add(cur)) {
                continue;
            }
            for (Department d : all) {
                if (cur.equals(d.getParentId())) {
                    stack.push(d.getId());
                }
            }
        }
        if (depts.isEmpty()) {
            return Set.of();
        }
        return userMapper.selectList(Wrappers.<User>lambdaQuery()
                        .select(User::getId)
                        .in(User::getDeptId, depts))
                .stream().map(User::getId).collect(Collectors.toSet());
    }

    public void assignDept(Long userId, Long deptId) {
        if (deptId != null && departmentMapper.selectById(deptId) == null) {
            throw BusinessException.badRequest("部门不存在");
        }
        userMapper.update(null, Wrappers.<User>lambdaUpdate()
                .eq(User::getId, userId)
                .set(User::getDeptId, deptId));
    }

    /** 供前端渲染菜单用：当前用户的权限编码。 */
    public List<String> permissionsOfUser(Long userId) {
        User u = userId == null ? null : userMapper.selectById(userId);
        return u == null ? new ArrayList<>() : permissionsOf(u.getRole());
    }
}
