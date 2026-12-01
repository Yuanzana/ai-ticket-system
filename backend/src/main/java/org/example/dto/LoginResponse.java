package org.example.dto;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * 登录成功响应：令牌 + 用户基本信息。
 */
@Data
@NoArgsConstructor
@AllArgsConstructor
public class LoginResponse {

    /** Sa-Token 签发的 JWT 令牌 */
    private String token;

    private Long userId;

    private String username;

    private String realName;

    private String role;
}