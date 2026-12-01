package org.example.common;

/**
 * 业务异常：携带明确的 HTTP 状态码，避免把「资源不存在」这类可预期错误
 * 统一当成 500 返回，也避免把内部异常信息透给前端。
 */
public class BusinessException extends RuntimeException {

    private final int code;

    public BusinessException(int code, String message) {
        super(message);
        this.code = code;
    }

    public static BusinessException notFound(String message) {
        return new BusinessException(404, message);
    }

    public static BusinessException badRequest(String message) {
        return new BusinessException(400, message);
    }

    public int getCode() {
        return code;
    }
}
