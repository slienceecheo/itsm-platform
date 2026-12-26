package cn.iocoder.yudao.module.itsm.service.search;

import cn.iocoder.yudao.module.itsm.dal.es.TicketEsMapper;
import cn.iocoder.yudao.module.itsm.dal.mysql.TicketMapper;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 搜索模式开关（`gateway.itsm.search.mode`）的装配测试（设计文档 §4.2 / §6.5）
 *
 * 覆盖：
 * <ol>
 *     <li>默认（不配置）→ 装配 {@link TicketSearchServiceDbImpl}，不装配 ES 实现，不需要 ES；</li>
 *     <li>{@code mode=db} → 同上；</li>
 *     <li>{@code mode=elasticsearch} 且 ES 可达（mock 的 Mapper ping 成功）→ 只装配 {@link TicketSearchServiceEsImpl}；</li>
 *     <li>{@code mode=elasticsearch} 且 ES 不可达 → 启动失败（fail fast，不静默降级到 db）；</li>
 *     <li>{@code mode=foobar} 等非法值 → 启动失败并给出明确提示（不会出现「两个实现都没装配」的静默状态）。</li>
 * </ol>
 *
 * 使用 {@link ApplicationContextRunner} 而不是完整 Spring Boot 测试，避免启动整个 DB/Flowable 上下文；
 * 不依赖真实 ES（TicketEsMapper 用 Mockito mock）。
 */
public class TicketSearchModeSwitchTest {

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withBean(TicketMapper.class, () -> mock(TicketMapper.class))
            // 让 @Configuration 类被注册；@ConditionalOnProperty 决定是否真正装配
            .withUserConfiguration(TicketSearchServiceDbImpl.class,
                    TicketSearchServiceEsImpl.class,
                    TicketSearchModeValidator.class);

    // ========== 默认 / db ==========

    @Test
    public void testDefaultProperty_usesDbImpl() {
        runner.run(context -> {
            assertNull(context.getStartupFailure());
            TicketSearchService service = context.getBean(TicketSearchService.class);
            assertInstanceOf(TicketSearchServiceDbImpl.class, service);
            assertFalse(context.containsBean("ticketSearchServiceEsImpl"));
        });
    }

    @Test
    public void testModeDb_usesDbImpl() {
        runner.withPropertyValues("gateway.itsm.search.mode=db").run(context -> {
            assertNull(context.getStartupFailure());
            assertInstanceOf(TicketSearchServiceDbImpl.class, context.getBean(TicketSearchService.class));
        });
    }

    // ========== elasticsearch ==========

    @Test
    public void testModeElasticsearch_esReachable_usesEsImpl() {
        TicketEsMapper esMapper = mock(TicketEsMapper.class);
        when(esMapper.existsIndex(anyString())).thenReturn(true);
        runner.withBean(TicketEsMapper.class, () -> esMapper)
                .withPropertyValues("gateway.itsm.search.mode=elasticsearch")
                .run(context -> {
                    assertNull(context.getStartupFailure());
                    TicketSearchService service = context.getBean(TicketSearchService.class);
                    assertInstanceOf(TicketSearchServiceEsImpl.class, service);
                    assertFalse(context.containsBean("ticketSearchServiceDbImpl"));
                });
    }

    @Test
    public void testModeElasticsearch_esUnreachable_failsFast() {
        TicketEsMapper esMapper = mock(TicketEsMapper.class);
        when(esMapper.existsIndex(anyString())).thenThrow(new RuntimeException("Connection refused: 127.0.0.1:9200"));
        runner.withBean(TicketEsMapper.class, () -> esMapper)
                .withPropertyValues("gateway.itsm.search.mode=elasticsearch")
                .run(context -> {
                    // 断言：启动失败，且不是静默降级（不会装配 db 实现）
                    assertNotNull(context.getStartupFailure(), "ES 不可达时启动必须失败（fail fast）");
                    Throwable failure = context.getStartupFailure();
                    assertTrue(hasCauseWithMessage(failure, "Elasticsearch 不可达"),
                            "启动失败信息应明确提示 Elasticsearch 不可达，实际：" + failure);
                });
    }

    // ========== 非法值 ==========

    @Test
    public void testModeBlank_failsFastWithClearMessage() {
        // 配置项存在但值为空字符串：@ConditionalOnProperty(havingValue="db", matchIfMissing=true) 不会匹配，
        // 两个实现都不会装配；校验器必须在启动期给出明确提示（而不是等运行时 NoSuchBeanDefinition）
        runner.withPropertyValues("gateway.itsm.search.mode=").run(context -> {
            assertNotNull(context.getStartupFailure(), "空白模式值必须启动失败");
            Throwable failure = context.getStartupFailure();
            assertTrue(hasCauseWithMessage(failure, "gateway.itsm.search.mode"), "失败信息应包含配置项名，实际：" + failure);
            assertTrue(hasCauseWithMessage(failure, "elasticsearch"), "失败信息应提示合法值，实际：" + failure);
        });
    }

    @Test
    public void testModeInvalid_failsFastWithClearMessage() {
        runner.withPropertyValues("gateway.itsm.search.mode=foobar").run(context -> {
            assertNotNull(context.getStartupFailure(), "非法模式值必须启动失败");
            Throwable failure = context.getStartupFailure();
            // 断言：明确提示非法值与合法值 db / elasticsearch
            assertTrue(hasCauseWithMessage(failure, "foobar"), "失败信息应包含非法值，实际：" + failure);
            assertTrue(hasCauseWithMessage(failure, "elasticsearch"), "失败信息应提示合法值，实际：" + failure);
        });
    }

    @Test
    public void testModeInvalid_neitherImplRegistered() {
        // 只注册两个实现（不注册校验器）：验证非法值时 @ConditionalOnProperty 一个实现都不装配，
        // 不会出现「静默用了 db」的降级（真正启动失败由 TicketSearchModeValidator 保证，见上一个用例）
        ApplicationContextRunner implOnlyRunner = new ApplicationContextRunner()
                .withBean(TicketMapper.class, () -> mock(TicketMapper.class))
                .withUserConfiguration(TicketSearchServiceDbImpl.class, TicketSearchServiceEsImpl.class)
                .withPropertyValues("gateway.itsm.search.mode=foobar");
        implOnlyRunner.run(context -> {
            assertNull(context.getStartupFailure());
            assertFalse(context.containsBean("ticketSearchServiceDbImpl"));
            assertFalse(context.containsBean("ticketSearchServiceEsImpl"));
            assertEquals(0, context.getBeansOfType(TicketSearchService.class).size());
        });
    }

    @Test
    public void testModeUppercase_failsFast() {
        // 大小写敏感：DB 不是合法值（配置值只允许小写 db / elasticsearch），启动失败
        runner.withPropertyValues("gateway.itsm.search.mode=DB").run(context -> {
            assertNotNull(context.getStartupFailure(), "非法模式值必须启动失败");
        });
    }

    // ========== 工具方法 ==========

    private static boolean hasCauseWithMessage(Throwable throwable, String keyword) {
        Throwable current = throwable;
        while (current != null) {
            if (current.getMessage() != null && current.getMessage().contains(keyword)) {
                return true;
            }
            current = current.getCause();
        }
        return false;
    }

}
