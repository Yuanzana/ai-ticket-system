package org.example.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.Data;

/**
 * 修改口令请求。
 *
 * 注意：本 DTO **不能**被 {@code @AuditLog} 切面自动序列化进 audit_log.detail ——
 * 那会把明文口令写进审计表（参见 AuditAspect 的脱敏缺口）。改密接口因此手工落审计，
 * 只记「动作 + 结果」，不记参数。
 */
@Data
public class PasswordChangeRequest {

    @NotBlank(message = "原口令不能为空")
    private String oldPassword;

    @NotBlank(message = "新口令不能为空")
    @Size(min = 8, max = 64, message = "新口令长度需在 8~64 位之间")
    private String newPassword;
}
