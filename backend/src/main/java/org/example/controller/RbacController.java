package org.example.controller;

import cn.dev33.satoken.annotation.SaCheckPermission;
import org.example.common.AuditLog;
import org.example.common.Result;
import org.example.common.UserContext;
import org.example.entity.Department;
import org.example.entity.Permission;
import org.example.service.RbacService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

/**
 * 角色权限与组织架构（第二阶段）。
 *
 * 读接口用 @SaCheckPermission 控制；写接口额外落审计。
 * /rbac/me 对所有登录用户开放：前端用它决定菜单与按钮显隐。
 */
@RestController
@RequestMapping("/rbac")
public class RbacController {

    @Autowired
    private RbacService rbacService;

    @Autowired
    private UserContext userContext;

    @GetMapping("/me")
    public Result<List<String>> myPermissions() {
        return Result.success(rbacService.permissionsOfUser(userContext.getCurrentUserId()));
    }

    @SaCheckPermission("rbac:read")
    @GetMapping("/permissions")
    public Result<List<Permission>> permissions() {
        return Result.success(rbacService.allPermissions());
    }

    @SaCheckPermission("rbac:read")
    @GetMapping("/roles")
    public Result<List<Map<String, Object>>> roles() {
        List<Map<String, Object>> rows = rbacService.roles().stream()
                .map(r -> Map.<String, Object>of("role", r, "permissions", rbacService.permissionsOf(r)))
                .collect(java.util.stream.Collectors.toList());
        return Result.success(rows);
    }

    @SaCheckPermission("rbac:write")
    @AuditLog(action = "rbac.grant", targetType = "role", idArg = 0)
    @PutMapping("/roles/{role}/permissions")
    public Result<Void> setRolePermissions(@PathVariable String role, @RequestBody List<String> codes) {
        rbacService.setRolePermissions(role, codes);
        return Result.success();
    }

    @SaCheckPermission("rbac:read")
    @GetMapping("/departments")
    public Result<List<Department>> departments() {
        return Result.success(rbacService.allDepartments());
    }

    @SaCheckPermission("rbac:write")
    @AuditLog(action = "rbac.assign_dept", targetType = "user", idArg = 0)
    @PutMapping("/users/{userId}/dept")
    public Result<Void> assignDept(@PathVariable Long userId, @RequestBody Map<String, Long> body) {
        rbacService.assignDept(userId, body.get("deptId"));
        return Result.success();
    }
}
