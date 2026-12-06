package org.example.common;

import cn.dev33.satoken.exception.NotLoginException;
import cn.dev33.satoken.stp.StpUtil;
import cn.dev33.satoken.exception.NotPermissionException;
import cn.dev33.satoken.exception.NotRoleException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestControllerAdvice;

/**
 * 全局异常处理：把异常统一转成 Result，避免向前端抛出原始堆栈。
 *
 * 相比旧版：可预期的业务错误（资源不存在/参数非法）返回语义化 4xx，
 * 未预期异常只记日志、对外返回通用文案，不再泄漏 SQL 与内部实现细节。
 */
@RestControllerAdvice
public class GlobalExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(GlobalExceptionHandler.class);

    /** 未登录 / 令牌无效 → 401 */
    @ExceptionHandler(NotLoginException.class)
    @ResponseStatus(HttpStatus.UNAUTHORIZED)
    public Result<Void> handleNotLogin(NotLoginException e) {
        return Result.error(401, "未登录或令牌无效");
    }

    /**
     * 角色 / 权限不足 → 403。
     * 但 sa-token 的方法级注解先于 SaRouter 的登录校验执行：未登录用户访问
     * @SaCheckRole 接口时抛的是 NotRoleException。此时应按「未登录」返回 401，
     * 否则前端只会提示「无权限」，不会清令牌回登录页。
     */
    @ExceptionHandler({NotRoleException.class, NotPermissionException.class})
    public ResponseEntity<Result<Void>> handleForbidden(Exception e) {
        if (!StpUtil.isLogin()) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).body(Result.error(401, "未登录或令牌无效"));
        }
        return ResponseEntity.status(HttpStatus.FORBIDDEN).body(Result.error(403, "无权限执行该操作"));
    }

    /**
     * 请求体无法解析（JSON 格式错误 / 字段类型不匹配）→ 400。
     *
     * 为什么不记录异常的 message：Spring / Jackson 的解析异常里常带**原始请求体片段**
     * （形如 {@code at [Source: (String)"{...}"]}）。登录与改密请求的明文口令会因此
     * 被写进后端日志文件，与「审计日志记录口令」是同一类泄露。
     */
    @ExceptionHandler(HttpMessageNotReadableException.class)
    @ResponseStatus(HttpStatus.BAD_REQUEST)
    public Result<Void> handleUnreadable(HttpMessageNotReadableException e) {
        log.warn("请求体解析失败（{}），不记录原始内容以避免敏感值进日志", e.getClass().getSimpleName());
        return Result.error(400, "请求体格式错误");
    }

    /** 参数校验失败（@Valid 触发）→ 400 + 具体字段提示 */
    @ExceptionHandler(MethodArgumentNotValidException.class)
    @ResponseStatus(HttpStatus.BAD_REQUEST)
    public Result<Void> handleValidation(MethodArgumentNotValidException e) {
        String msg = e.getBindingResult().getFieldErrors().stream()
                .findFirst()
                .map(f -> f.getDefaultMessage())
                .orElse("参数校验失败");
        return Result.error(400, msg);
    }

    /** 业务异常：使用异常自带状态码（404 / 400 等） */
    @ExceptionHandler(BusinessException.class)
    public ResponseEntity<Result<Void>> handleBusiness(BusinessException e) {
        HttpStatus status = HttpStatus.resolve(e.getCode());
        if (status == null) {
            status = HttpStatus.BAD_REQUEST;
        }
        return ResponseEntity.status(status).body(Result.error(e.getCode(), e.getMessage()));
    }

    /** 兼容既有代码抛出的 IllegalArgumentException：按 400 处理而不是 500 */
    @ExceptionHandler(IllegalArgumentException.class)
    @ResponseStatus(HttpStatus.BAD_REQUEST)
    public Result<Void> handleIllegalArgument(IllegalArgumentException e) {
        String msg = e.getMessage() == null ? "请求参数不合法" : e.getMessage();
        return Result.error(400, msg);
    }

    /** 兜底：未预期异常记录完整堆栈，对外只返回通用文案 */
    @ExceptionHandler(Exception.class)
    @ResponseStatus(HttpStatus.INTERNAL_SERVER_ERROR)
    public Result<Void> handleException(Exception e) {
        log.error("未处理的服务端异常", e);
        return Result.error(500, "服务内部错误，请稍后重试");
    }
}
