package org.example.common;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * 操作审计注解（第二阶段）。
 *
 * 用法：@AuditLog(action = "ticket.update", targetType = "ticket", idArg = 0)
 * 切面会在方法返回后落一条 audit_log；方法抛异常时记 FAIL 并继续抛出，不改变原有行为。
 */
@Target(ElementType.METHOD)
@Retention(RetentionPolicy.RUNTIME)
public @interface AuditLog {

    /** 动作编码，建议「模块.动作」，如 ticket.update / knowledge.delete */
    String action();

    /** 对象类型，如 ticket / knowledge / role */
    String targetType() default "";

    /** 取第几个参数作为对象 ID（-1 表示不取） */
    int idArg() default -1;

    /** 从返回值取对象 ID（用于「创建」类接口，ID 只有返回后才知道） */
    boolean idFromResult() default false;
}
