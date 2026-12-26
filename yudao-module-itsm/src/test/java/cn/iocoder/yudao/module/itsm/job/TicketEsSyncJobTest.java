package cn.iocoder.yudao.module.itsm.job;

import cn.iocoder.yudao.framework.quartz.core.handler.JobHandler;
import cn.iocoder.yudao.framework.tenant.core.job.TenantJob;
import cn.iocoder.yudao.framework.test.core.ut.BaseMockitoUnitTest;
import cn.iocoder.yudao.module.itsm.service.search.TicketSearchIndexService;
import org.junit.jupiter.api.Test;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.stereotype.Component;

import java.lang.reflect.Method;

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * {@link TicketEsSyncJob} 的单元测试类
 */
public class TicketEsSyncJobTest extends BaseMockitoUnitTest {

    @InjectMocks
    private TicketEsSyncJob ticketEsSyncJob;

    @Mock
    private TicketSearchIndexService ticketSearchIndexService;

    @Test
    public void testBeanNameAndTenantJob_contract() throws NoSuchMethodException {
        // 基座 JobHandlerInvoker 按 bean 名取 handler，infra 定时任务配置里填的是 ticketEsSyncJob
        Component component = AnnotatedElementUtils.findMergedAnnotation(TicketEsSyncJob.class, Component.class);
        assertNotNull(component);
        assertEquals("ticketEsSyncJob", component.value());
        assertEquals(TicketEsSyncJob.BEAN_NAME, component.value());
        assertTrue(JobHandler.class.isAssignableFrom(TicketEsSyncJob.class));
        // 多租户：必须标基座的 @TenantJob（由基座按租户逐个执行 syncAll）
        Method execute = TicketEsSyncJob.class.getMethod("execute", String.class);
        assertNotNull(execute.getAnnotation(TenantJob.class), "execute 必须标 @TenantJob");
    }

    @Test
    public void testExecute_callsSyncAll() throws Exception {
        when(ticketSearchIndexService.syncAll()).thenReturn(5);
        assertEquals("ok", ticketEsSyncJob.execute(null));
        verify(ticketSearchIndexService).syncAll();
    }

}
