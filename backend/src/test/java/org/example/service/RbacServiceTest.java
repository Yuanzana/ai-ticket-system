package org.example.service;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.example.entity.Department;
import org.example.entity.Permission;
import org.example.entity.User;
import org.example.mapper.DepartmentMapper;
import org.example.mapper.PermissionMapper;
import org.example.mapper.RolePermissionMapper;
import org.example.mapper.UserMapper;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 第二阶段 RBAC 关键规则：
 * - admin 隐式全量权限；
 * - 部门数据范围含本部门与所有下级部门；
 * - 未分配部门的用户范围为空（不能因为没部门就看全部）。
 */
class RbacServiceTest {

    private PermissionMapper permissionMapper;
    private UserMapper userMapper;
    private DepartmentMapper departmentMapper;
    private RbacService rbacService;

    /** LambdaQueryWrapper 依赖 TableInfo 缓存（正常由 mapper 扫描初始化），单测里手工初始化一次 */
    @BeforeAll
    static void initTableInfo() {
        MapperBuilderAssistant assistant = new MapperBuilderAssistant(new MybatisConfiguration(), "");
        TableInfoHelper.initTableInfo(assistant, User.class);
        TableInfoHelper.initTableInfo(assistant, Department.class);
        TableInfoHelper.initTableInfo(assistant, Permission.class);
    }

    @BeforeEach
    void setUp() {
        permissionMapper = mock(PermissionMapper.class);
        userMapper = mock(UserMapper.class);
        departmentMapper = mock(DepartmentMapper.class);
        rbacService = new RbacService();
        ReflectionTestUtils.setField(rbacService, "permissionMapper", permissionMapper);
        ReflectionTestUtils.setField(rbacService, "rolePermissionMapper", mock(RolePermissionMapper.class));
        ReflectionTestUtils.setField(rbacService, "departmentMapper", departmentMapper);
        ReflectionTestUtils.setField(rbacService, "userMapper", userMapper);
        ReflectionTestUtils.setField(rbacService, "cacheService", mock(org.example.common.cache.CacheService.class));
    }

    @Test
    void adminGetsAllPermissions() {
        Permission p = new Permission();
        p.setCode("audit:read");
        when(permissionMapper.selectList(any())).thenReturn(List.of(p));

        assertThat(rbacService.permissionsOf("admin")).containsExactly("audit:read");
    }

    @Test
    void deptScopeIncludesSelfAndDescendants() {
        when(departmentMapper.selectList(any())).thenReturn(List.of(
                dept(1L, null), dept(2L, 1L), dept(3L, 2L), dept(9L, null)));

        User me = new User();
        me.setId(1L);
        me.setDeptId(1L);
        when(userMapper.selectById(1L)).thenReturn(me);
        when(userMapper.selectList(any())).thenReturn(List.of(user(1L), user(2L), user(3L)));

        Set<Long> ids = rbacService.deptScopeUserIds(1L);
        // 本部门 + 下级 + 孙级都在范围内；平级部门（9）不在
        assertThat(ids).containsExactlyInAnyOrder(1L, 2L, 3L);
    }

    @Test
    void userWithoutDepartmentSeesNothing() {
        User me = new User();
        me.setId(5L);
        when(userMapper.selectById(5L)).thenReturn(me);

        assertThat(rbacService.deptScopeUserIds(5L)).isEmpty();
    }

    private static Department dept(Long id, Long parent) {
        Department d = new Department();
        d.setId(id);
        d.setParentId(parent);
        return d;
    }

    private static User user(Long id) {
        User u = new User();
        u.setId(id);
        return u;
    }
}
