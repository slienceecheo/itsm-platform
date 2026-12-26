package cn.iocoder.yudao.module.itsm.mq;

import cn.iocoder.yudao.framework.mq.redis.core.RedisMQTemplate;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.amqp.rabbit.core.ChannelCallback;
import cn.iocoder.yudao.module.itsm.enums.TicketEventTypeEnum;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * MQ 模式开关（`gateway.itsm.mq.mode` ∈ local / redis / rabbitmq，默认 local）的装配测试
 * （设计文档 §4.2 / §6.6 / §6.10）
 *
 * 用 {@link ApplicationContextRunner}（与 Task 7 的 {@code TicketSearchModeSwitchTest} 同一套写法），
 * 不启动完整 Spring Boot，不依赖真实 Redis / RabbitMQ（{@link RedisMQTemplate} / {@link RabbitTemplate} 用 Mock）。
 *
 * 覆盖：
 * <ol>
 *     <li>默认（不配置）→ 只装配 {@link LocalTicketEventPublisher} + {@link TicketEventListener}；</li>
 *     <li>mode=local → 同上；</li>
 *     <li>mode=redis → 只装配 {@link RedisTicketEventPublisher} + {@link TicketEventRedisStreamListener}，
 *         不装配 local 监听器 / 发布器（避免同一事件被消费两次）；</li>
 *     <li>mode=rabbitmq → 只装配 {@link RabbitTicketEventPublisher} + {@link TicketRabbitEventListener}，
 *         启动校验对 RabbitTemplate 探活；探活失败 → 启动失败（fail fast，不静默降级 local）；</li>
 *     <li>mode=foobar / 大写 LOCAL → 启动失败并给出明确提示（不会出现「三个实现都没装配」的静默状态）。</li>
 * </ol>
 */
public class TicketMqModeSwitchTest {

    /**
     * mode=redis 的依赖替身：只有 RedisMQTemplate（无 RabbitTemplate）
     */
    @Configuration(proxyBeanMethods = false)
    static class RedisInfra {
        @Bean
        RedisMQTemplate redisMQTemplate() {
            return mock(RedisMQTemplate.class);
        }
    }

    /**
     * mode=rabbitmq 的依赖替身：RabbitTemplate mock，execute 探活正常返回 true
     */
    @Configuration(proxyBeanMethods = false)
    static class RabbitInfra {
        @Bean
        RabbitTemplate rabbitTemplate() {
            RabbitTemplate template = mock(RabbitTemplate.class);
            when(template.execute(any(org.springframework.amqp.rabbit.core.ChannelCallback.class))).thenReturn(Boolean.TRUE);
            return template;
        }
    }

    /**
     * mode=rabbitmq 但 broker 不可达：execute 抛异常
     */
    @Configuration(proxyBeanMethods = false)
    static class UnreachableRabbitInfra {
        @Bean
        RabbitTemplate rabbitTemplate() {
            RabbitTemplate template = mock(RabbitTemplate.class);
            when(template.execute(any(org.springframework.amqp.rabbit.core.ChannelCallback.class)))
                    .thenThrow(new org.springframework.amqp.AmqpConnectException(
                            new java.net.ConnectException("Connection refused: 127.0.0.1:5672")));
            return template;
        }
    }

    private ApplicationContextRunner baseRunner() {
        return new ApplicationContextRunner()
                // EventProcessor 是三种模式的共用消费逻辑：这里给一个 mock（它用 @Resource 字段注入，
                // 靠下面的 Mapper / NotifyService mock 满足注入，ObjectProvider 由 Spring 自动解析）
                .withBean(TicketEventProcessor.class, () -> mock(TicketEventProcessor.class))
                .withBean(cn.iocoder.yudao.module.itsm.dal.mysql.TicketMapper.class,
                        () -> mock(cn.iocoder.yudao.module.itsm.dal.mysql.TicketMapper.class))
                .withBean(cn.iocoder.yudao.module.itsm.service.notify.TicketNotifyService.class,
                        () -> mock(cn.iocoder.yudao.module.itsm.service.notify.TicketNotifyService.class))
                .withUserConfiguration(TicketMqModeValidator.class,
                        LocalTicketEventPublisher.class, TicketEventListener.class,
                        RedisTicketEventPublisher.class, TicketEventRedisStreamListener.class,
                        RabbitTicketEventPublisher.class, TicketRabbitEventListener.class);
    }

    /**
     * 只注册条件装配类（不带 TicketEventProcessor），用于验证「非法值时不装配任何发布器」
     */
    private ApplicationContextRunner implOnlyRunner() {
        return new ApplicationContextRunner()
                .withUserConfiguration(LocalTicketEventPublisher.class, TicketEventListener.class,
                        RedisTicketEventPublisher.class, TicketEventRedisStreamListener.class,
                        RabbitTicketEventPublisher.class, TicketRabbitEventListener.class);
    }

    // ========== 默认 / local ==========

    @Test
    public void testDefaultProperty_usesLocalPublisherAndListener() {
        baseRunner().run(context -> {
            assertNull(context.getStartupFailure(), "默认配置启动不应失败");
            TicketEventPublisher publisher = context.getBean(TicketEventPublisher.class);
            assertInstanceOf(LocalTicketEventPublisher.class, publisher);
            assertTrue(context.containsBean("ticketEventListener"));
            assertEquals(1, context.getBeansOfType(TicketEventPublisher.class).size());
            // 不装配 redis / rabbitmq 的实现与消费者
            assertFalse(context.containsBean("redisTicketEventPublisher"));
            assertFalse(context.containsBean("rabbitTicketEventPublisher"));
            assertFalse(context.containsBean("ticketEventRedisStreamListener"));
            assertFalse(context.containsBean("ticketRabbitEventListener"));
        });
    }

    @Test
    public void testModeLocal_usesLocalPublisher() {
        baseRunner().withPropertyValues("gateway.itsm.mq.mode=local").run(context -> {
            assertNull(context.getStartupFailure());
            assertInstanceOf(LocalTicketEventPublisher.class, context.getBean(TicketEventPublisher.class));
            assertTrue(context.containsBean("ticketEventListener"));
            assertFalse(context.containsBean("redisTicketEventPublisher"));
            assertFalse(context.containsBean("rabbitTicketEventPublisher"));
        });
    }

    // ========== redis ==========

    @Test
    public void testModeRedis_usesRedisPublisherAndStreamListener() {
        baseRunner().withUserConfiguration(RedisInfra.class)
                .withPropertyValues("gateway.itsm.mq.mode=redis").run(context -> {
                    assertNull(context.getStartupFailure(), "redis 模式应正常启动（有 RedisMQTemplate 时）");
                    TicketEventPublisher publisher = context.getBean(TicketEventPublisher.class);
                    assertInstanceOf(RedisTicketEventPublisher.class, publisher);
                    assertEquals(1, context.getBeansOfType(TicketEventPublisher.class).size());
                    assertTrue(context.containsBean("ticketEventRedisStreamListener"));
                    // 本地监听器不装配（避免同一事件被消费两次）
                    assertFalse(context.containsBean("ticketEventListener"));
                    assertFalse(context.containsBean("localTicketEventPublisher"));
                    assertFalse(context.containsBean("rabbitTicketEventPublisher"));
                });
    }

    @Test
    public void testModeRedis_withoutRedisMQTemplate_failsFast() {
        // redis 模式但容器里没有 RedisMQTemplate（缺 starter-mq 或没装配）→ 启动失败，信息明确
        baseRunner().withPropertyValues("gateway.itsm.mq.mode=redis").run(context -> {
            assertNotNull(context.getStartupFailure(), "缺 RedisMQTemplate 时启动必须失败");
            assertTrue(hasCauseWithMessage(context.getStartupFailure(), "RedisMQTemplate"),
                    "失败信息应明确提示缺 RedisMQTemplate，实际：" + context.getStartupFailure());
        });
    }

    // ========== rabbitmq ==========

    @Test
    public void testModeRabbitmq_reachable_usesRabbitPublisherAndListener() {
        baseRunner().withUserConfiguration(RabbitInfra.class)
                .withPropertyValues("gateway.itsm.mq.mode=rabbitmq").run(context -> {
                    assertNull(context.getStartupFailure(), "rabbitmq 模式 + broker 可达时应正常启动");
                    TicketEventPublisher publisher = context.getBean(TicketEventPublisher.class);
                    assertInstanceOf(RabbitTicketEventPublisher.class, publisher);
                    assertTrue(context.containsBean("ticketRabbitEventListener"));
                    assertFalse(context.containsBean("ticketEventListener"));
                    assertFalse(context.containsBean("redisTicketEventPublisher"));
                });
    }

    @Test
    public void testModeRabbitmq_unreachable_failsFast() {
        baseRunner().withUserConfiguration(UnreachableRabbitInfra.class)
                .withPropertyValues("gateway.itsm.mq.mode=rabbitmq").run(context -> {
                    assertNotNull(context.getStartupFailure(), "rabbitmq 模式 + broker 不可达时启动必须失败");
                    assertTrue(hasCauseWithMessage(context.getStartupFailure(), "RabbitMQ 不可达"),
                            "启动失败信息应明确提示 RabbitMQ 不可达，实际：" + context.getStartupFailure());
                });
    }

    @Test
    public void testModeRabbitmq_withoutRabbitTemplate_failsFast() {
        baseRunner().withPropertyValues("gateway.itsm.mq.mode=rabbitmq").run(context -> {
            assertNotNull(context.getStartupFailure(), "缺 RabbitTemplate 时启动必须失败");
            assertTrue(hasCauseWithMessage(context.getStartupFailure(), "RabbitTemplate"),
                    "失败信息应明确提示缺 RabbitTemplate，实际：" + context.getStartupFailure());
        });
    }

    // ========== 非法值 ==========

    @Test
    public void testModeBlank_failsFastWithClearMessage() {
        // 配置项存在但值为空字符串：@ConditionalOnProperty 不会走 matchIfMissing，校验器必须在启动期给出明确提示
        baseRunner().withPropertyValues("gateway.itsm.mq.mode=").run(context -> {
            assertNotNull(context.getStartupFailure(), "空白模式值必须启动失败");
            Throwable failure = context.getStartupFailure();
            assertTrue(hasCauseWithMessage(failure, "gateway.itsm.mq.mode"), "失败信息应包含配置项名，实际：" + failure);
            assertTrue(hasCauseWithMessage(failure, "rabbitmq"), "失败信息应提示合法值，实际：" + failure);
        });
    }

    @Test
    public void testModeInvalid_failsFastWithClearMessage() {
        baseRunner().withPropertyValues("gateway.itsm.mq.mode=kafka").run(context -> {
            assertNotNull(context.getStartupFailure(), "非法模式值必须启动失败");
            Throwable failure = context.getStartupFailure();
            assertTrue(hasCauseWithMessage(failure, "kafka"), "失败信息应包含非法值，实际：" + failure);
            assertTrue(hasCauseWithMessage(failure, "rabbitmq"), "失败信息应提示合法值，实际：" + failure);
        });
    }

    @Test
    public void testModeUppercase_failsFast() {
        // 大小写敏感：LOCAL 不是合法值（只允许小写 local / redis / rabbitmq）
        baseRunner().withPropertyValues("gateway.itsm.mq.mode=LOCAL").run(context -> {
            assertNotNull(context.getStartupFailure(), "非法模式值必须启动失败");
        });
    }

    @Test
    public void testModeInvalid_neitherImplRegistered() {
        // 只注册实现（不注册校验器）：非法值时三个实现一个都不装配，验证条件装配本身不会静默落到 local
        implOnlyRunner()
                .withPropertyValues("gateway.itsm.mq.mode=kafka")
                .run(context -> {
                    assertNull(context.getStartupFailure());
                    assertEquals(0, context.getBeansOfType(TicketEventPublisher.class).size());
                    assertFalse(context.containsBean("ticketEventListener"));
                });
    }

    // ========== publishAfterCommit（事务提交后才发送） ==========

    @Test
    public void testPublishAfterCommit_noTx_publishesImmediately() {
        AtomicReference<TicketEvent> published = new AtomicReference<>();
        TicketEventPublisher publisher = published::set;
        TicketEvent event = TicketEvent.of(TicketEventTypeEnum.TICKET_ASSIGNED, 10L, 1L);

        publisher.publishAfterCommit(event);

        assertEquals(event, published.get());
    }

    @Test
    public void testPublishAfterCommit_withTx_deferredUntilAfterCommit() {
        AtomicReference<TicketEvent> published = new AtomicReference<>();
        TicketEventPublisher publisher = published::set;
        TicketEvent event = TicketEvent.of(TicketEventTypeEnum.TICKET_ASSIGNED, 10L, 1L);

        TransactionSynchronizationManager.initSynchronization();
        try {
            publisher.publishAfterCommit(event);
            // 事务进行中：不能发（消费者会读到未提交数据）
            assertNull(published.get(), "事务未提交前不应发布事件");
            List<TransactionSynchronization> syncs = TransactionSynchronizationManager.getSynchronizations();
            assertEquals(1, syncs.size());
            syncs.get(0).afterCommit();
            // 提交后：发布
            assertEquals(event, published.get());
        } finally {
            TransactionSynchronizationManager.clearSynchronization();
        }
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
