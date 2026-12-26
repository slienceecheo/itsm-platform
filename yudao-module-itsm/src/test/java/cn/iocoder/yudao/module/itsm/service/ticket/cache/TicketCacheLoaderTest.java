package cn.iocoder.yudao.module.itsm.service.ticket.cache;

import cn.iocoder.yudao.framework.test.core.ut.BaseMockitoUnitTest;
import cn.iocoder.yudao.module.itsm.dal.dataobject.TicketDO;
import org.junit.jupiter.api.Test;
import org.mockito.InjectMocks;
import org.mockito.Mock;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * {@link TicketCacheLoader} 的单元测试类（设计文档 §6.8.1）
 *
 * 只验证「加锁回源委托给 TicketCacheService#loadThroughLock（二次检查）」；
 * {@code @Lock4j} 注解与 SpEL 锁 key 在 {@link TicketCacheTest} 中验证。
 */
public class TicketCacheLoaderTest extends BaseMockitoUnitTest {

    @InjectMocks
    private TicketCacheLoader loader;

    @Mock
    private TicketCacheService ticketCacheService;

    @Test
    public void testLoad_delegatesToLoadThroughLock() {
        TicketDO ticket = new TicketDO().setId(10L).setTicketNo("T202612260001");
        when(ticketCacheService.loadThroughLock(10L)).thenReturn(ticket);

        TicketDO result = loader.load(10L);

        assertEquals(10L, result.getId());
        verify(ticketCacheService).loadThroughLock(10L);
    }

    @Test
    public void testLoad_notExists_returnsNull() {
        when(ticketCacheService.loadThroughLock(999L)).thenReturn(null);
        assertNull(loader.load(999L));
        verify(ticketCacheService).loadThroughLock(999L);
    }

}
