package org.example.security;

import cn.dev33.satoken.interceptor.SaInterceptor;
import cn.dev33.satoken.jwt.StpLogicJwtForStateless;
import cn.dev33.satoken.router.SaRouter;
import cn.dev33.satoken.stp.StpLogic;
import cn.dev33.satoken.stp.StpUtil;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/**
 * 安全配置（Sa-Token 实现，替代文档目录里的 Spring Security 过滤器链）。
 *
 * 1. 注册 StpLogicJwtForStateless：开启「JWT 无状态模式」，
 *    StpUtil.login() 签发的就是 JWT，服务端不存会话，验签靠 jwt-secret-key。
 * 2. 注册 SaInterceptor：除 /user/login、/actuator、/internal 外所有接口都要登录；
 *    管理员权限用控制器方法上的 @SaCheckRole("admin") 注解判定。
 * 3. /internal/** 是 Agent Worker 的回调通道，不走用户 JWT，改用服务间内部令牌
 *    （X-Internal-Token，见 InternalTokenInterceptor），与用户账号体系完全隔离。
 * 4. 注册 TokenStatusInterceptor：在验签通过后检查 Redis 黑名单与单端登录状态。
 *
 * 注：SaRouter 匹配的是去掉 context-path(/api) 后的路径。
 */
@Configuration
public class SecurityConfig implements WebMvcConfigurer {

    @Autowired
    private TokenStatusInterceptor tokenStatusInterceptor;

    @Autowired
    private InternalTokenInterceptor internalTokenInterceptor;

    @Bean
    public StpLogic getStpLogicJwt() {
        return new StpLogicJwtForStateless();
    }

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(new SaInterceptor(handle ->
                SaRouter.match("/**")
                        .notMatch("/user/login")
                        .notMatch("/actuator/**")
                        .notMatch("/internal/**")
                        .check(r -> StpUtil.checkLogin())
        )).addPathPatterns("/**").order(0);

        // 内部回调通道：只校验 X-Internal-Token，先于其他拦截器
        registry.addInterceptor(internalTokenInterceptor)
                .addPathPatterns("/internal/**")
                .order(0);

        // 必须先通过 Sa-Token 验签，再判断令牌是否已被主动吊销。
        registry.addInterceptor(tokenStatusInterceptor)
                .addPathPatterns("/**")
                .excludePathPatterns("/internal/**")
                .order(1);
    }
}
