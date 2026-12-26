package cn.iocoder.yudao.module.itsm.service.sla;

import cn.iocoder.yudao.framework.test.core.ut.BaseDbUnitTest;
import cn.iocoder.yudao.module.itsm.dal.dataobject.SlaRuleDO;
import cn.iocoder.yudao.module.itsm.dal.dataobject.TicketDO;
import cn.iocoder.yudao.module.itsm.dal.mysql.SlaRuleMapper;
import cn.iocoder.yudao.module.itsm.dal.mysql.TicketMapper;
import cn.iocoder.yudao.module.itsm.enums.SlaStatusEnum;
import cn.iocoder.yudao.module.itsm.enums.TicketPriorityEnum;
import cn.iocoder.yudao.module.itsm.enums.TicketStatusEnum;
import cn.iocoder.yudao.module.itsm.service.ticket.cache.TicketCacheService;
import jakarta.annotation.Resource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import java.time.LocalDateTime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * {@link SlaServiceImpl} 的写时失效（缓存 evict）接线测试（设计文档 §6.8.1）
 *
 * 装配：H2 + 真实 Mapper + 真实 SlaServiceImpl；{@link TicketCacheService} 用 Mock 验证 evict 被调用。
 */
@Import({SlaServiceImpl.class, SlaNotifyDispatcher.class})
public class SlaCacheEvictTest extends BaseDbUnitTest {

    private static final LocalDateTime NOW = LocalDateTime.of(2026, 12, 26, 12, 0);

    @Resource
    private SlaServiceImpl slaService;

    @Resource
    private TicketMapper ticketMapper;

    @Resource
    private SlaRuleMapper slaRuleMapper;

    @MockitoBean
    private SlaNotifier slaNotifier;

    @MockitoBean
    private SlaNotifiedMarker slaNotifiedMarker;

    @MockitoBean
    private TicketCacheService ticketCacheService;

    @BeforeEach
    public void setUp() {
        when(slaNotifiedMarker.markIfAbsent(anyLong(), any())).thenReturn(true);
    }

    @Test
    public void testScanOnce_overdue_evictsCacheForChangedTicketOnly() {
        // mock 数据：一张已超时（会被标记并 evict）+ 一张正常（不处理、不 evict）
        TicketDO normal = insertTicket("T202612260001", NOW.plusHours(3), SlaStatusEnum.NORMAL);
        TicketDO overdue = insertTicket("T202612260002", NOW.minusMinutes(5), SlaStatusEnum.NORMAL);

        // 调用
        int processed = slaService.scanOnce(NOW);

        // 断言：只有 overdue 被处理并 evict
        assertEquals(1, processed);
        verify(ticketCacheService, times(1)).evict(overdue.getId());
        verify(ticketCacheService, never()).evict(normal.getId());
    }

    @Test
    public void testScanOnce_warning_evictsCacheForChangedTicketOnly() {
        // mock 数据：规则（分类 10 + 高优先级 → 240 分钟，提前 30 分钟）
        SlaRuleDO rule = new SlaRuleDO().setCategoryId(10L)
                .setPriority(TicketPriorityEnum.HIGH.getPriority())
                .setDurationMinutes(240).setWarnMinutesBefore(30);
        rule.setTenantId(1L);
        slaRuleMapper.insert(rule);
        // 即将超时（NOW+10min，在 30 分钟预警窗口内）→ 标记 warning + evict
        TicketDO warning = insertTicket("T202612260003", NOW.plusMinutes(10), SlaStatusEnum.NORMAL);
        warning.setPriority(TicketPriorityEnum.HIGH.getPriority());
        warning.setCategoryId(10L);
        ticketMapper.updateById(warning);
        // 正常（NOW+2h）→ 不动、不 evict
        TicketDO normal = insertTicket("T202612260004", NOW.plusHours(2), SlaStatusEnum.NORMAL);

        // 调用
        int processed = slaService.scanOnce(NOW);

        // 断言
        assertEquals(1, processed);
        verify(ticketCacheService, times(1)).evict(warning.getId());
        verify(ticketCacheService, never()).evict(normal.getId());
    }

    private TicketDO insertTicket(String ticketNo, LocalDateTime slaDueTime, SlaStatusEnum slaStatus) {
        TicketDO ticket = new TicketDO().setTicketNo(ticketNo).setTitle("标题-" + ticketNo)
                .setPriority(TicketPriorityEnum.LOW.getPriority())
                .setStatus(TicketStatusEnum.PROCESSING.getStatus()).setReporterId(1L).setReporterDeptId(100L)
                .setSlaStatus(slaStatus.getStatus()).setSlaDueTime(slaDueTime);
        ticket.setTenantId(1L);
        ticketMapper.insert(ticket);
        return ticket;
    }

}
