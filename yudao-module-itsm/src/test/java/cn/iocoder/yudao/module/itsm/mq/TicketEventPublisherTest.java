package cn.iocoder.yudao.module.itsm.mq;

import cn.iocoder.yudao.framework.common.util.json.JsonUtils;
import cn.iocoder.yudao.framework.mq.redis.core.RedisMQTemplate;
import cn.iocoder.yudao.framework.test.core.ut.BaseMockitoUnitTest;
import cn.iocoder.yudao.module.itsm.dal.dataobject.TicketDO;
import cn.iocoder.yudao.module.itsm.enums.TicketEventTypeEnum;
import cn.iocoder.yudao.module.itsm.mq.RedisTicketEventPublisher.TicketEventRedisMessage;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.context.ApplicationEventPublisher;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * {@link TicketEvent} 与三种发布器（local / redis / rabbitmq）的单元测试类
 *
 * 没有真实 Redis / RabbitMQ（设计文档 §6.10：代码完整 + mock 单测）：
 * {@link RedisMQTemplate}、{@code RabbitTemplate} 都是 Mock。
 */
public class TicketEventPublisherTest extends BaseMockitoUnitTest {

    // ========== TicketEvent 工厂 ==========

    @Test
    public void testEventOf_fromTicket_prefersTicketTenant() {
        TicketDO ticket = new TicketDO().setId(10L);
        ticket.setTenantId(2L);
        cn.iocoder.yudao.framework.tenant.core.context.TenantContextHolder.setTenantId(1L);
        try {
            TicketEvent event = TicketEvent.of(TicketEventTypeEnum.TICKET_ASSIGNED, ticket, null);
            assertEquals(TicketEventTypeEnum.TICKET_ASSIGNED, event.getType());
            assertEquals(10L, event.getTicketId());
            assertEquals(2L, event.getTenantId());
            assertNull(event.getReason());
        } finally {
            cn.iocoder.yudao.framework.tenant.core.context.TenantContextHolder.clear();
        }
    }

    @Test
    public void testEventOf_fromTicket_fallbackTenantContext() {
        TicketDO ticket = new TicketDO().setId(10L);
        cn.iocoder.yudao.framework.tenant.core.context.TenantContextHolder.setTenantId(3L);
        try {
            TicketEvent event = TicketEvent.of(TicketEventTypeEnum.TICKET_REJECTED, ticket, "不通过");
            assertEquals(3L, event.getTenantId());
            assertEquals("不通过", event.getReason());
        } finally {
            cn.iocoder.yudao.framework.tenant.core.context.TenantContextHolder.clear();
        }
    }

    @Test
    public void testEventOf_byId() {
        TicketEvent event = TicketEvent.of(TicketEventTypeEnum.TICKET_DELETED, 10L, 1L);
        assertEquals(TicketEventTypeEnum.TICKET_DELETED, event.getType());
        assertEquals(10L, event.getTicketId());
        assertEquals(1L, event.getTenantId());
    }

    // ========== local 发布器 ==========

    @Test
    public void testLocalPublisher_publishDelegates() {
        ApplicationEventPublisher springPublisher = org.mockito.Mockito.mock(ApplicationEventPublisher.class);
        LocalTicketEventPublisher publisher = new LocalTicketEventPublisher(springPublisher);
        TicketEvent event = TicketEvent.of(TicketEventTypeEnum.TICKET_ASSIGNED, 10L, 1L);

        publisher.publish(event);

        verify(springPublisher).publishEvent(event);
    }

    @Test
    public void testLocalPublisher_nullIgnored() {
        ApplicationEventPublisher springPublisher = org.mockito.Mockito.mock(ApplicationEventPublisher.class);
        new LocalTicketEventPublisher(springPublisher).publish(null);
        verify(springPublisher, never()).publishEvent(any(Object.class));
    }

    @Test
    public void testLocalPublisher_publishThrows_swallowed() {
        ApplicationEventPublisher springPublisher = org.mockito.Mockito.mock(ApplicationEventPublisher.class);
        doThrow(new RuntimeException("listener boom")).when(springPublisher).publishEvent(any(Object.class));
        // 调用不抛异常（事件是旁路）
        new LocalTicketEventPublisher(springPublisher)
                .publish(TicketEvent.of(TicketEventTypeEnum.TICKET_UPDATED, 10L, 1L));
        verify(springPublisher).publishEvent(any(Object.class));
    }

    // ========== redis 发布器 ==========

    @Test
    public void testRedisPublisher_wrapsMessageAndSendsToStream() {
        RedisMQTemplate redisMQTemplate = org.mockito.Mockito.mock(RedisMQTemplate.class);
        RedisTicketEventPublisher publisher = new RedisTicketEventPublisher(redisMQTemplate);
        TicketEvent event = TicketEvent.of(TicketEventTypeEnum.TICKET_ASSIGNED, 10L, 1L);

        publisher.publish(event);

        // 断言：发给基座 RedisMQTemplate（Redis Stream），stream key 固定，消息体里包着原始事件
        ArgumentCaptor<TicketEventRedisMessage> captor = ArgumentCaptor.forClass(TicketEventRedisMessage.class);
        verify(redisMQTemplate).send(captor.capture());
        TicketEventRedisMessage message = captor.getValue();
        assertEquals("itsm_ticket_events", message.getStreamKey());
        assertEquals(event, message.getEvent());
        // 断言：纯 POJO 事件能走基座 JsonUtils 序列化 / 反序列化（LocalDateTime 是时间戳，无问题）
        String json = JsonUtils.toJsonString(event);
        TicketEvent parsed = JsonUtils.parseObject(json, TicketEvent.class);
        assertEquals(TicketEventTypeEnum.TICKET_ASSIGNED, parsed.getType());
        assertEquals(10L, parsed.getTicketId());
        assertEquals(1L, parsed.getTenantId());
    }

    @Test
    public void testRedisPublisher_serializationRoundTripsThroughMessage() {
        // 验证 Redis Stream 消息体（含嵌套事件）序列化再反序列化后不丢字段
        TicketEvent event = TicketEvent.of(TicketEventTypeEnum.TICKET_REJECTED, 10L, 1L);
        event.setReason("问题未解决");
        String json = JsonUtils.toJsonString(TicketEventRedisMessage.from(event));
        TicketEventRedisMessage parsed = JsonUtils.parseObject(json, TicketEventRedisMessage.class);
        assertNotNull(parsed);
        assertNotNull(parsed.getEvent());
        assertEquals(TicketEventTypeEnum.TICKET_REJECTED, parsed.getEvent().getType());
        assertEquals("问题未解决", parsed.getEvent().getReason());
        assertEquals(1L, parsed.getEvent().getTenantId());
    }

    @Test
    public void testRedisPublisher_sendThrows_swallowed() {
        RedisMQTemplate redisMQTemplate = org.mockito.Mockito.mock(RedisMQTemplate.class);
        when(redisMQTemplate.send(any(TicketEventRedisMessage.class))).thenThrow(new RuntimeException("redis down"));
        // 调用不抛异常
        new RedisTicketEventPublisher(redisMQTemplate).publish(TicketEvent.of(TicketEventTypeEnum.TICKET_UPDATED, 10L, 1L));
        verify(redisMQTemplate).send(any(TicketEventRedisMessage.class));
    }

    // ========== rabbitmq 发布器 ==========

    @Test
    public void testRabbitPublisher_convertAndSend() {
        org.springframework.amqp.rabbit.core.RabbitTemplate rabbitTemplate =
                org.mockito.Mockito.mock(org.springframework.amqp.rabbit.core.RabbitTemplate.class);
        RabbitTicketEventPublisher publisher = new RabbitTicketEventPublisher(rabbitTemplate);
        TicketEvent event = TicketEvent.of(TicketEventTypeEnum.TICKET_ASSIGNED, 10L, 1L);

        publisher.publish(event);

        // 断言：显式发 JSON 字节（不走 Jackson2JsonMessageConverter 的 __TypeId__ 机制）
        org.mockito.ArgumentCaptor<org.springframework.amqp.core.Message> captor =
                org.mockito.ArgumentCaptor.forClass(org.springframework.amqp.core.Message.class);
        verify(rabbitTemplate).send(org.mockito.ArgumentMatchers.eq(RabbitTicketEventPublisher.EXCHANGE),
                org.mockito.ArgumentMatchers.eq(RabbitTicketEventPublisher.ROUTING_KEY), captor.capture());
        org.springframework.amqp.core.Message message = captor.getValue();
        org.junit.jupiter.api.Assertions.assertEquals(
                org.springframework.amqp.core.MessageProperties.CONTENT_TYPE_JSON,
                message.getMessageProperties().getContentType());
        TicketEvent parsed = cn.iocoder.yudao.framework.common.util.json.JsonUtils.parseObject(
                new String(message.getBody(), java.nio.charset.StandardCharsets.UTF_8), TicketEvent.class);
        org.junit.jupiter.api.Assertions.assertEquals(TicketEventTypeEnum.TICKET_ASSIGNED, parsed.getType());
        org.junit.jupiter.api.Assertions.assertEquals(10L, parsed.getTicketId());
    }

    @Test
    public void testRabbitPublisher_sendThrows_swallowed() {
        org.springframework.amqp.rabbit.core.RabbitTemplate rabbitTemplate =
                org.mockito.Mockito.mock(org.springframework.amqp.rabbit.core.RabbitTemplate.class);
        doThrow(new RuntimeException("broker down")).when(rabbitTemplate)
                .send(org.mockito.ArgumentMatchers.anyString(),
                        org.mockito.ArgumentMatchers.anyString(), any(org.springframework.amqp.core.Message.class));
        new RabbitTicketEventPublisher(rabbitTemplate).publish(TicketEvent.of(TicketEventTypeEnum.TICKET_DELETED, 10L, 1L));
        verify(rabbitTemplate).send(org.mockito.ArgumentMatchers.anyString(),
                org.mockito.ArgumentMatchers.anyString(), any(org.springframework.amqp.core.Message.class));
    }

    // ========== 消费者入口（redis / rabbitmq 监听器委托给 Processor） ==========

    @Test
    public void testRedisListener_delegatesToProcessor() {
        TicketEventProcessor processor = org.mockito.Mockito.mock(TicketEventProcessor.class);
        TicketEventRedisStreamListener listener = new TicketEventRedisStreamListener(processor);
        TicketEvent event = TicketEvent.of(TicketEventTypeEnum.TICKET_ASSIGNED, 10L, 1L);

        listener.onMessage(TicketEventRedisMessage.from(event));

        verify(processor).process(event);
    }

    @Test
    public void testRedisListener_nullEventIgnored() {
        TicketEventProcessor processor = org.mockito.Mockito.mock(TicketEventProcessor.class);
        new TicketEventRedisStreamListener(processor).onMessage(new TicketEventRedisMessage());
        verify(processor, never()).process(any());
    }

    @Test
    public void testRabbitListener_delegatesToProcessor() {
        TicketEventProcessor processor = org.mockito.Mockito.mock(TicketEventProcessor.class);
        TicketRabbitEventListener listener = new TicketRabbitEventListener(processor);
        TicketEvent event = TicketEvent.of(TicketEventTypeEnum.TICKET_ASSIGNED, 10L, 1L);

        listener.onMessage(org.springframework.amqp.core.MessageBuilder
                .withBody(cn.iocoder.yudao.framework.common.util.json.JsonUtils.toJsonByte(event))
                .setContentType(org.springframework.amqp.core.MessageProperties.CONTENT_TYPE_JSON)
                .build());

        verify(processor).process(event);
    }

    @Test
    public void testRabbitListener_emptyMessageIgnored() {
        TicketEventProcessor processor = org.mockito.Mockito.mock(TicketEventProcessor.class);
        TicketRabbitEventListener listener = new TicketRabbitEventListener(processor);
        listener.onMessage(null);
        listener.onMessage(org.springframework.amqp.core.MessageBuilder.withBody(new byte[0]).build());
        verify(processor, never()).process(any());
    }

}
