package org.example.controller;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import org.example.common.AuditLog;
import org.example.common.ClientIpResolver;
import org.example.common.Result;
import org.example.common.UserContext;
import org.example.dto.LoginRequest;
import org.example.dto.LoginResponse;
import org.example.dto.PasswordChangeRequest;
import org.example.entity.User;
import org.example.service.UserService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 用户接口：登录 / 退出 / 当前用户信息 / 修改口令。
 * 完整路径 = context-path(/api) + /user + 方法路径。
 */
@RestController
@RequestMapping("/user")
public class UserController {

    @Autowired
    private UserService userService;

    @Autowired
    private UserContext userContext;

    @Autowired
    private ClientIpResolver clientIpResolver;

    /** 登录：成功返回令牌，失败 401 */
    @PostMapping("/login")
    @AuditLog(action = "user.login", targetType = "user")
    public Result<LoginResponse> login(@RequestBody @Valid LoginRequest loginRequest,
                                       HttpServletRequest request) {
        LoginResponse resp = userService.login(loginRequest, clientIpResolver.resolve(request));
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

    /**
     * 修改口令：校验原口令 → 写新哈希 → 吊销当前令牌。
     * 成功后前端应清本地令牌并跳登录页。
     *
     * 故意不加 {@code @AuditLog}：切面会把请求参数序列化进 audit_log.detail，
     * 改密请求的明文口令会就此落库。审计由 UserService 手工落，只记动作与结果。
     */
    @PostMapping("/password")
    public Result<Void> changePassword(@RequestBody @Valid PasswordChangeRequest req,
                                       HttpServletRequest request) {
        userService.changePassword(req.getOldPassword(), req.getNewPassword(),
                clientIpResolver.resolve(request));
        return Result.success();
    }
}
