package org.example.common;

import lombok.Data;

/**
 * 统一响应包装：所有接口返回 Result，前端按 code 判断成败（200 成功，其他失败）
 *
 * 修复说明：必须是「顶层泛型类」。之前的写法把 Result<T> 嵌套在同名外层类里，
 * 内层还是非静态内部类——静态工厂方法中 new Result<>() 无法编译，
 * 外层类又没有泛型参数和静态方法，导致 GlobalExceptionHandler 里的 Result<Void> 也报错。
 */
@Data
public class Result<T> {

    /** 状态码：200 成功，其他失败 */
    private Integer code;

    /** 提示信息 */
    private String msg;

    /** 业务数据 */
    private T data;

    public static <T> Result<T> success(T data) {
        Result<T> r = new Result<>();
        r.setCode(200);
        r.setMsg("ok");
        r.setData(data);
        return r;
    }

    public static <T> Result<T> success() {
        return success(null);
    }

    public static <T> Result<T> error(String msg) {
        return error(500, msg);
    }

    public static <T> Result<T> error(Integer code, String msg) {
        Result<T> r = new Result<>();
        r.setCode(code);
        r.setMsg(msg);
        return r;
    }
}