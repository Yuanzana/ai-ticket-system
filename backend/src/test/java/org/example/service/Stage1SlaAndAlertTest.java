package org.example.service;

import org.example.dto.AlertWebhookRequest;
import org.example.entity.Ticket;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 第一阶段核心逻辑单测：SLA 时限计算 + 告警建单（幂等与优先级映射）。
 */
class Stage1SlaAndAlertTest {

    private TicketService ticketService;
    private AlertIngestService alertIngestService;

    @BeforeEach
    void setUp() {
        ticketService = mock(TicketService.class);
        alertIngestService = new AlertIngestService();
        ReflectionTestUtils.setField(alertIngestService, "ticketService", ticketService);
        ReflectionTestUtils.setField(alertIngestService, "systemUserId", 1L);
        ReflectionTestUtils.setField(alertIngestService, "userMapper", mock(org.example.mapper.UserMapper.class));
    }

    @Test
    void slaMinutesFollowPriority() {
        SlaService sla = new SlaService();
        ReflectionTestUtils.setField(sla, "urgentMinutes", 240);
        ReflectionTestUtils.setField(sla, "highMinutes", 720);
        ReflectionTestUtils.setField(sla, "mediumMinutes", 1440);
        ReflectionTestUtils.setField(sla, "lowMinutes", 2880);

        assertThat(sla.resolveMinutes("URGENT")).isEqualTo(240);
        assertThat(sla.resolveMinutes("high")).isEqualTo(720);
        assertThat(sla.resolveMinutes(null)).isEqualTo(1440);
        assertThat(sla.resolveMinutes("???")).isEqualTo(1440);

        LocalDateTime from = LocalDateTime.of(2026, 12, 5, 10, 0);
        assertThat(sla.computeDue(from, "URGENT")).isEqualTo(from.plusMinutes(240));
    }

    @Test
    void firingAlertCreatesTicketWithMappedPriority() {
        when(ticketService.createFromAlert(anyString(), anyString(), anyString(), anyString(), anyLong()))
                .thenReturn(new Ticket());

        Map<String, Integer> r = alertIngestService.ingest(webhook("firing", "critical", "fp-1"));

        assertThat(r).containsEntry("created", 1).containsEntry("skipped", 0);
        verify(ticketService).createFromAlert(anyString(), anyString(), eq("URGENT"), eq("alert:fp-1"), eq(1L));
    }

    @Test
    void duplicateAlertIsSkippedWhenTicketServiceReportsIdempotentHit() {
        // createFromAlert 返回 null 表示同一告警已有未关闭工单
        when(ticketService.createFromAlert(anyString(), anyString(), anyString(), anyString(), anyLong()))
                .thenReturn(null);

        Map<String, Integer> r = alertIngestService.ingest(webhook("firing", "warning", "fp-2"));

        assertThat(r).containsEntry("created", 0).containsEntry("skipped", 1);
        verify(ticketService, times(1)).createFromAlert(any(), any(), eq("HIGH"), any(), anyLong());
    }

    @Test
    void resolvedAlertDoesNotCreateTicket() {
        Map<String, Integer> r = alertIngestService.ingest(webhook("resolved", "critical", "fp-3"));

        assertThat(r).containsEntry("created", 0).containsEntry("skipped", 1);
        verify(ticketService, never()).createFromAlert(any(), any(), any(), any(), anyLong());
    }

    private static AlertWebhookRequest webhook(String status, String severity, String fingerprint) {
        AlertWebhookRequest.Alert a = new AlertWebhookRequest.Alert();
        a.setStatus(status);
        a.setFingerprint(fingerprint);
        a.setLabels(Map.of("alertname", "BackendDown", "severity", severity, "instance", "localhost:8081"));
        a.setAnnotations(Map.of("summary", "工单后端不可用", "description", "连续 1 分钟无法抓取"));
        AlertWebhookRequest req = new AlertWebhookRequest();
        req.setStatus(status);
        req.setAlerts(List.of(a));
        return req;
    }
}
