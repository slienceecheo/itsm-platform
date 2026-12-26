package cn.iocoder.yudao.module.itsm.job;

import cn.iocoder.yudao.framework.quartz.core.handler.JobHandler;
import cn.iocoder.yudao.framework.test.core.ut.BaseMockitoUnitTest;
import cn.iocoder.yudao.module.itsm.service.sla.SlaService;
import org.junit.jupiter.api.Test;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * {@link SlaScanJob} 的单元测试类
 */
public class SlaScanJobTest extends BaseMockitoUnitTest {

    @InjectMocks
    private SlaScanJob slaScanJob;

    @Mock
    private SlaService slaService;

    @Test
    public void testBeanName_contract() {
        // 基座 JobHandlerInvoker 按 bean 名取 handler，infra 定时任务配置里填的是 slaScanJob
        Component component = AnnotatedElementUtils.findMergedAnnotation(SlaScanJob.class, Component.class);
        assertNotNull(component);
        assertEquals("slaScanJob", component.value());
        assertEquals(SlaScanJob.BEAN_NAME, component.value());
        // 是 JobHandler 的实现
        assertTrue(JobHandler.class.isAssignableFrom(SlaScanJob.class));
    }

    @Test
    public void testExecute_returnsOk() throws Exception {
        // mock 数据
        when(slaService.scanOnce(any())).thenReturn(3);
        // 调用
        String result = slaScanJob.execute(null);
        // 断言：返回 ok，且调用了一次 scanOnce（时间参数为当前时间，非空）
        assertEquals("ok", result);
        verify(slaService).scanOnce(any(LocalDateTime.class));
    }

    @Test
    public void testExecute_propagatesException() {
        // 场景：扫描抛异常 → 让基座 JobHandlerInvoker 记录失败日志并按重试配置处理，不吞异常
        when(slaService.scanOnce(any())).thenThrow(new RuntimeException("db down"));
        try {
            slaScanJob.execute("param");
            org.junit.jupiter.api.Assertions.fail("应该抛出异常");
        } catch (RuntimeException ex) {
            assertEquals("db down", ex.getMessage());
        } catch (Exception ex) {
            org.junit.jupiter.api.Assertions.fail("意外的异常类型：" + ex);
        }
    }

}
