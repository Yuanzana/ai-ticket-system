package org.example;

import org.mybatis.spring.annotation.MapperScan;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.scheduling.annotation.EnableAsync;
import org.springframework.scheduling.annotation.EnableScheduling;

/**
 * IT运维工单智能Agent系统 —— 业务后端启动类（整个 SpringBoot 应用的唯一入口）
 *
 * @SpringBootApplication 是一个组合注解，等价于同时标注：
 *   1. @SpringBootConfiguration：声明本类是配置类
 *   2. @EnableAutoConfiguration：开启自动装配（Web/Tomcat、MyBatis-Plus、Sa-Token 等
 *      起步依赖都是靠它根据 classpath 自动生效的）
 *   3. @ComponentScan：默认扫描「本类所在包 org.example 及其子包」下的所有组件
 *      （@RestController / @Service / @Mapper 等），所以后续代码都要放在 org.example 包下
 *
 * @EnableScheduling：启用定时任务（AI 分析补偿、知识向量化补偿与对账）。
 * @EnableAsync：启用 @Async 异步方法（工单状态变更后同步向量库标量）。
 */
@SpringBootApplication
@MapperScan("org.example.mapper")
@EnableScheduling
@EnableAsync
public class TicketApplication {

    /**
     * Java 程序入口：SpringApplication.run() 会依次完成
     * 创建 Spring 容器 → 执行自动装配 → 启动内嵌 Tomcat（默认 8080 端口）→ 应用就绪
     */
    public static void main(String[] args) {
        SpringApplication.run(TicketApplication.class, args);
    }
}
