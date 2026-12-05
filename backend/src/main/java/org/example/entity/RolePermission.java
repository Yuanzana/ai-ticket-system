package org.example.entity;

import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

/** 角色-权限映射。role 与 user.role 同值域（admin / employee / 自定义）。 */
@Data
@TableName("role_permission")
public class RolePermission {

    private String role;

    private String permissionCode;
}
