package cn.iocoder.yudao.module.itsm.service.ticket.cache;

import cn.iocoder.yudao.framework.tenant.core.context.TenantContextHolder;
import cn.iocoder.yudao.module.itsm.dal.dataobject.TicketDO;
import cn.iocoder.yudao.framework.test.core.ut.BaseMockitoUnitTest;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.Mockito.mock;

/**
 * {@link TicketCacheService} + {@link TicketCacheLoader} 的装配冒烟测试
 *
 * 目的：验证生产装配下的依赖方向——{@code TicketCacheService} →（ObjectProvider，懒获取）→
 * {@code TicketCacheLoader} →（@Resource 注入）→ {@code TicketCacheService}。
 * {@code ObjectProvider#getIfAvailable} 是调用时才解析，所以构造期不会形成循环依赖。
 * 这里用 StaticListableBeanFactory 模拟容器，并把 loader 与 service 互相接线后调用 {@code get}。
 */
public class TicketCacheWiringSmokeTest extends BaseMockitoUnitTest {

    @AfterEach
    public void tearDown() {
        TenantContextHolder.clear();
    }

    @Test
    public void testGet_loaderWiredBackToService_noCircularDependencyAtUseTime() {
        TenantContextHolder.setTenantId(1L);
        // 1. 构造 service（缓存存储用内存实现）
        TicketCacheService service = new TicketCacheService();
        TicketCacheStore store = new TicketCacheTest.InMemoryTicketCacheStore();
        ReflectionTestUtils.setField(service, "ticketMapper",
                mock(cn.iocoder.yudao.module.itsm.dal.mysql.TicketMapper.class));
        ReflectionTestUtils.setField(service, "ticketCacheStoreProvider",
                new StaticListableBeanFactory(Map.of("ticketCacheStore", store))
                        .getBeanProvider(TicketCacheStore.class));

        // 2. 构造 loader，注入 service（模拟 @Resource 注入，不经过 AOP 代理）
        TicketCacheLoader loader = new TicketCacheLoader();
        ReflectionTestUtils.setField(loader, "ticketCacheService", service);
        ReflectionTestUtils.setField(service, "ticketCacheLoaderProvider",
                new StaticListableBeanFactory(Map.of("ticketCacheLoader", loader))
                        .getBeanProvider(TicketCacheLoader.class));

        // 3. 调用：miss → loader.load（无锁代理，直接进 loadThroughLock）→ DB 返回 null → 空值标记（按租户）
        TicketDO result = service.get(999L);

        assertNull(result);
        assertEquals(TicketCacheService.NULL_MARKER, store.get(1L, 999L));
    }

}
