package org.example.service;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import org.example.dto.NotificationResponse;
import org.example.entity.Notification;
import org.example.mapper.NotificationMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.BeanUtils;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.List;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;

/**
 * 通知中心（第一阶段）。
 *
 * 两条通道：
 * 1. 站内信（必达）：落库后由页面铃铛轮询/展示，不依赖外部服务；
 * 2. Webhook 推送（可选）：配了 app.notify.webhook-url 才启用，用单线程异步发送，
 *    失败只记日志——通知是旁路能力，绝不能因为企业微信抖动而阻塞工单流转。
 */
@Service
public class NotificationService {

    private static final Logger log = LoggerFactory.getLogger(NotificationService.class);

    @Autowired
    private NotificationMapper notificationMapper;

    /** 企业微信 / 钉钉 / 飞书机器人 Webhook；留空表示只走站内信 */
    @Value("${app.notify.webhook-url:}")
    private String webhookUrl;

    private final ExecutorService pushPool = new ThreadPoolExecutor(
            1, 1, 0L, TimeUnit.MILLISECONDS,
            new ArrayBlockingQueue<>(200),
            r -> {
                Thread t = new Thread(r, "notify-webhook");
                t.setDaemon(true);
                return t;
            },
            // 队列满就丢弃：宁可少推一条，也不要把业务线程拖住
            new ThreadPoolExecutor.DiscardPolicy());

    /** 发送一条通知（站内信落库 + 异步 Webhook）。 */
    public void notify(Long userId, Long ticketId, String type, String title, String content) {
        if (userId == null) {
            return;
        }
        Notification n = new Notification();
        n.setUserId(userId);
        n.setTicketId(ticketId);
        n.setType(type);
        n.setTitle(title);
        n.setContent(content);
        n.setReadFlag(0);
        n.setCreateTime(LocalDateTime.now());
        notificationMapper.insert(n);
        pushWebhook(title, content);
    }

    /** 批量通知（同一件事通知多个人时只发一条 Webhook，避免刷屏）。 */
    public void notifyAll(List<Long> userIds, Long ticketId, String type, String title, String content) {
        if (userIds == null || userIds.isEmpty()) {
            return;
        }
        for (Long uid : userIds) {
            if (uid != null) {
                Notification n = new Notification();
                n.setUserId(uid);
                n.setTicketId(ticketId);
                n.setType(type);
                n.setTitle(title);
                n.setContent(content);
                n.setReadFlag(0);
                n.setCreateTime(LocalDateTime.now());
                notificationMapper.insert(n);
            }
        }
        pushWebhook(title, content);
    }

    public Page<NotificationResponse> list(Long userId, boolean unreadOnly, long page, long size) {
        long safePage = Math.max(page, 1L);
        long safeSize = Math.min(Math.max(size, 1L), 50L);
        Page<Notification> result = notificationMapper.selectPage(new Page<>(safePage, safeSize),
                Wrappers.<Notification>lambdaQuery()
                        .eq(Notification::getUserId, userId)
                        .eq(unreadOnly, Notification::getReadFlag, 0)
                        .orderByDesc(Notification::getId));
        Page<NotificationResponse> rp = new Page<>(result.getCurrent(), result.getSize(), result.getTotal());
        rp.setRecords(result.getRecords().stream().map(n -> {
            NotificationResponse r = new NotificationResponse();
            BeanUtils.copyProperties(n, r);
            return r;
        }).collect(Collectors.toList()));
        return rp;
    }

    public long unreadCount(Long userId) {
        return notificationMapper.selectCount(Wrappers.<Notification>lambdaQuery()
                .eq(Notification::getUserId, userId)
                .eq(Notification::getReadFlag, 0));
    }

    /** 标记已读：带 userId 条件，避免越权改别人的通知。 */
    public void markRead(Long userId, Long id) {
        notificationMapper.update(null, Wrappers.<Notification>lambdaUpdate()
                .eq(Notification::getId, id)
                .eq(Notification::getUserId, userId)
                .set(Notification::getReadFlag, 1));
    }

    public void markAllRead(Long userId) {
        notificationMapper.update(null, Wrappers.<Notification>lambdaUpdate()
                .eq(Notification::getUserId, userId)
                .eq(Notification::getReadFlag, 0)
                .set(Notification::getReadFlag, 1));
    }

    private void pushWebhook(String title, String content) {
        if (webhookUrl == null || webhookUrl.isBlank()) {
            return;
        }
        pushPool.submit(() -> {
            try {
                // 企业微信/钉钉/飞书都接受 {"msgtype":"text","text":{"content":...}} 或 markdown，
                // 这里发最通用的 text 结构；接入方如需 markdown 可在网关侧转换
                String payload = "{\"msgtype\":\"text\",\"text\":{\"content\":\""
                        + escape(title) + "\\n" + escape(content) + "\"}}";
                java.net.http.HttpClient.newBuilder()
                        .connectTimeout(java.time.Duration.ofSeconds(3)).build()
                        .sendAsync(java.net.http.HttpRequest.newBuilder()
                                        .uri(java.net.URI.create(webhookUrl))
                                        .timeout(java.time.Duration.ofSeconds(5))
                                        .header("Content-Type", "application/json")
                                        .POST(java.net.http.HttpRequest.BodyPublishers.ofString(payload))
                                        .build(),
                                java.net.http.HttpResponse.BodyHandlers.discarding())
                        .whenComplete((resp, err) -> {
                            if (err != null) {
                                log.warn("通知 Webhook 推送失败：{}", err.getMessage());
                            } else if (resp.statusCode() >= 300) {
                                log.warn("通知 Webhook 返回 {}（title={}）", resp.statusCode(), title);
                            }
                        });
            } catch (Exception e) {
                log.warn("通知 Webhook 推送异常：{}", e.getMessage());
            }
        });
    }

    private static String escape(String s) {
        return s == null ? "" : s.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", " ");
    }
}
