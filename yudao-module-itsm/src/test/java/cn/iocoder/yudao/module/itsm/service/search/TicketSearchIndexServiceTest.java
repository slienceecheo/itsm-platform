package cn.iocoder.yudao.module.itsm.service.search;

import cn.iocoder.yudao.framework.test.core.ut.BaseMockitoUnitTest;
import cn.iocoder.yudao.module.itsm.dal.dataobject.TicketDO;
import cn.iocoder.yudao.module.itsm.dal.es.TicketEsMapper;
import cn.iocoder.yudao.module.itsm.dal.mysql.TicketMapper;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;

import java.util.Collections;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * {@link TicketSearchIndexService} 的单元测试类
 *
 * 没有真实 ES：mock {@link TicketEsMapper} 与 {@link TicketMapper}，只验证同步的契约（幂等写 / 删 / 分批）。
 */
public class TicketSearchIndexServiceTest extends BaseMockitoUnitTest {

    @InjectMocks
    private TicketSearchIndexService indexService;

    @Mock
    private TicketEsMapper ticketEsMapper;
    @Mock
    private TicketMapper ticketMapper;

    @org.junit.jupiter.api.AfterEach
    public void tearDown() {
        // 同一 JVM 里各测试类共享线程：不清上下文会污染后面的「无租户」用例
        cn.iocoder.yudao.framework.tenant.core.context.TenantContextHolder.clear();
    }

    @Test
    public void testUpsert_convertAndWrite() {
        TicketDO ticket = new TicketDO().setId(10L).setTicketNo("T202612260001")
                .setTitle("登录失败").setContent("SSO 登录页白屏")
                .setStatus(1).setPriority(2);
        ticket.setTenantId(1L);
        indexService.upsert(ticket);
        // 断言：DO -> ES DO 字段映射正确
        ArgumentCaptor<cn.iocoder.yudao.module.itsm.dal.es.TicketEsDO> captor =
                ArgumentCaptor.forClass(cn.iocoder.yudao.module.itsm.dal.es.TicketEsDO.class);
        verify(ticketEsMapper).insert(captor.capture());
        assertEquals(10L, captor.getValue().getId());
        assertEquals("T202612260001", captor.getValue().getTicketNo());
        assertEquals("登录失败", captor.getValue().getTitle());
        assertEquals("SSO 登录页白屏", captor.getValue().getContent());
        assertEquals(1, captor.getValue().getStatus());
        assertEquals(2, captor.getValue().getPriority());
        assertEquals(1L, captor.getValue().getTenantId());
    }

    @Test
    public void testUpsert_nullIdIgnored() {
        indexService.upsert(new TicketDO());
        indexService.upsert(null);
        verify(ticketEsMapper, never()).insert(any());
    }

    @Test
    public void testDelete() {
        indexService.delete(10L);
        verify(ticketEsMapper).deleteById(10L);
        indexService.delete(null);
        verify(ticketEsMapper, times(1)).deleteById(any());
    }

    @Test
    public void testSyncAll_singleBatch() {
        // mock 数据：一批 2 条（< SYNC_BATCH_SIZE），循环应结束
        cn.iocoder.yudao.framework.tenant.core.context.TenantContextHolder.setTenantId(1L);
        TicketDO ticket1 = new TicketDO().setId(10L).setTicketNo("T1");
        TicketDO ticket2 = new TicketDO().setId(20L).setTicketNo("T2");
        when(ticketMapper.selectListLimitN(any(), anyInt())).thenReturn(List.of(ticket1, ticket2));
        // 调用
        int total = indexService.syncAll();
        // 断言：写入了 2 条，循环只跑一次
        assertEquals(2, total);
        verify(ticketEsMapper, times(2)).insert(any());
        verify(ticketMapper, times(1)).selectListLimitN(any(), anyInt());
    }

    @Test
    public void testSyncAll_emptyDb() {
        cn.iocoder.yudao.framework.tenant.core.context.TenantContextHolder.setTenantId(1L);
        when(ticketMapper.selectListLimitN(any(), anyInt())).thenReturn(Collections.emptyList());
        assertEquals(0, indexService.syncAll());
        verify(ticketEsMapper, never()).insert(any());
    }

    @Test
    public void testSyncAll_noTenantContext_throwsInsteadOfSyncingAllTenants() {
        // 补 Task 7 评审 Important 项：没有租户上下文时拒绝全量同步（不能静默同步所有租户）；
        // 定时任务走 TicketEsSyncJob 上的基座 @TenantJob，由基座按租户逐个设置上下文后调用
        cn.iocoder.yudao.framework.tenant.core.context.TenantContextHolder.clear();
        org.junit.jupiter.api.Assertions.assertThrows(IllegalStateException.class, () -> indexService.syncAll());
        verify(ticketMapper, never()).selectListLimitN(any(), anyInt());
    }

}
