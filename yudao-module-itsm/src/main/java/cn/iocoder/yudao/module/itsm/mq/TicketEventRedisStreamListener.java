package cn.iocoder.yudao.module.itsm.mq;

import cn.iocoder.yudao.framework.mq.redis.core.stream.AbstractRedisStreamMessageListener;
import cn.iocoder.yudao.module.itsm.mq.RedisTicketEventPublisher.TicketEventRedisMessage;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

/**
 * Redis Streams 工单事件消费者：{@code gateway.itsm.mq.mode=redis}
 *
 * 继承基座 {@link AbstractRedisStreamMessageListener}（集群消费：同一消费组内每条消息只会被一个实例处理），
 * 由基座 {@code YudaoRedisMQConsumerAutoConfiguration} 的 {@code StreamMessageListenerContainer} 自动注册：
 * 创建消费组、读取 {@link TicketEventRedisMessage#STREAM_KEY}、消费完成后 ack；
 * 未 ack 的 pending 消息由基座 {@code RedisPendingMessageResendJob} 定时重投。
 *
 * 消费逻辑委托给 {@link TicketEventProcessor}，与 local / rabbitmq 三个入口共享同一套处理代码。
 *
 * 测试说明：没有真实 Redis 容器，单测直接调用 {@link #onMessage(TicketEventRedisMessage)} 验证委托；
 * 容器的消费组 / ack 行为由基座保证（未联调，README 需说明）。
 */
@Component
@ConditionalOnProperty(name = cn.iocoder.yudao.module.itsm.enums.TicketMqModeEnum.PROPERTY_MQ_MODE,
        havingValue = cn.iocoder.yudao.module.itsm.enums.TicketMqModeEnum.MODE_REDIS)
@Slf4j
public class TicketEventRedisStreamListener extends AbstractRedisStreamMessageListener<TicketEventRedisMessage> {

    private final TicketEventProcessor ticketEventProcessor;

    public TicketEventRedisStreamListener(TicketEventProcessor ticketEventProcessor) {
        super();
        this.ticketEventProcessor = ticketEventProcessor;
    }

    @Override
    public void onMessage(TicketEventRedisMessage message) {
        if (message == null || message.getEvent() == null) {
            log.warn("[onMessage][收到空的 Redis 工单事件消息，跳过]");
            return;
        }
        ticketEventProcessor.process(message.getEvent());
    }

}
