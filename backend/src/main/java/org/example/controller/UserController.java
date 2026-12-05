package org.example.controller;

import jakarta.validation.Valid;
import org.example.common.AuditLog;
import org.example.common.Result;
import org.example.common.UserContext;
import org.example.dto.LoginRequest;
import org.example.dto.LoginResponse;
import org.example.entity.User;
import org.example.service.UserService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 用户接口：登录 / 退出 / 当前用户信息。
 * 完整路径 = context-path(/api) + /user + 方法路径。
 */
@RestController
@RequestMapping("/user")
public class UserController {

    @Autowired
    private UserService userService;

    @Autowired
    private UserContext userContext;

    /** 登录：成功返回令牌，失败 401 */
    @PostMapping("/login")
    @AuditLog(action = "user.login", targetType = "user")
    public Result<LoginResponse> login(@RequestBody @Valid LoginRequest loginRequest) {
        LoginResponse resp = userService.login(loginRequest);
        if (resp == null) {
            return Result.error(401, "用户名或密码错误");
        }
        return Result.success(resp);
    }

    /** 退出登录 */
    @PostMapping("/logout")
    @AuditLog(action = "user.logout", targetType = "user")
    public Result<Void> logout() {
        userService.logout();
        return Result.success();
    }

    /** 当前登录用户信息 */
    @GetMapping("/me")
    public Result<LoginResponse> me() {
        User u = userContext.getCurrentUser();
        return Result.success(new LoginResponse(null, u.getId(), u.getUsername(), u.getRealName(), u.getRole()));
    }
}