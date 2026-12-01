package org.example.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Primary;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.http.converter.StringHttpMessageConverter;
import org.springframework.web.client.RestTemplate;

import java.nio.charset.StandardCharsets;

/**
 * 调用 Agent(FastAPI) 的 HTTP 客户端配置：超时 + UTF-8 转换器。
 * Agent 是独立服务，可能未启动，调用方需做容错（见 AgentClient）。
 *
 * 超时口径（三端对齐，避免「后端已放弃、Agent 仍在算」）：
 * - 连接 3s：Agent 在本机，连不上应快速失败；
 * - 读 60s（分析/向量化）：覆盖 Agent 侧单次 LLM 25s × (1 + 1 次重试) + 检索与向量化开销；
 * - 读 120s（对话）：对话是工具链循环，最多 chat_max_steps 步、每步一次 LLM，60s 明显不够；
 *   超时被误判成「Agent 未启动」比慢更难排查，所以单独给一条更长的超时；
 * - Nginx 150s / 前端 axios 180s：保持「后端 < 代理 < 前端」的严格顺序，
 *   让慢请求先由后端降级返回，用户看到的是提示文案而不是硬超时。
 * Agent 侧同时增加了 embedding 启动预热，冷启动不再占用请求时间。
 */
@Configuration
public class AgentConfig {

    @Bean
    @Primary
    public RestTemplate restTemplate() {
        return build(3000, 60000);
    }

    /** 对话专用：工具链多步推理，读超时放宽到 120s（见类注释的超时预算）。 */
    @Bean("agentChatRestTemplate")
    public RestTemplate agentChatRestTemplate() {
        return build(3000, 120000);
    }

    private RestTemplate build(int connectTimeout, int readTimeout) {
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(connectTimeout);
        factory.setReadTimeout(readTimeout);
        RestTemplate restTemplate = new RestTemplate(factory);
        // 替换默认 ISO-8859-1 的字符串转换器为 UTF-8，避免中文乱码
        restTemplate.getMessageConverters().add(0, new StringHttpMessageConverter(StandardCharsets.UTF_8));
        return restTemplate;
    }
}
