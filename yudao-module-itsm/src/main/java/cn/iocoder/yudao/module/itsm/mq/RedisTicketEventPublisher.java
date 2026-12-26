package cn.iocoder.yudao.module.itsm.mq;

import cn.iocoder.yudao.framework.mq.redis.core.RedisMQTemplate;
import cn.iocoder.yudao.framework.mq.redis.core.stream.AbstractRedisStreamMessage;
import cn.iocoder.yudao.framework.common.util.json.JsonUtils;
import cn.iocoder.yudao.module.itsm.enums.TicketMqModeEnum;
import com.fasterxml.jackson.annotation.JsonIgnore;
import lombok.Data;
import lombok.EqualsAndHashCode;
import lombok.NoArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

/**
 * Redis Streams 事件发布器：{@code gateway.itsm.mq.mode=redis}
 *
 * 用基座 {@code yudao-spring-boot-starter-mq} 的 {@link RedisMQTemplate#send(AbstractRedisStreamMessage)}
 * 往 Stream {@link TicketEventRedisMessage#STREAM_KEY} 写消息。消费侧由
 * {@link TicketEventRedisStreamListener}（继承基座 {@code AbstractRedisStreamMessageListener}）负责，
 * 基座容器会自动创建消费组、消费完 ack、pending 消息由 {@code RedisPendingMessageResendJob} 重投。
 *
 * 租户：基座 {@code TenantRedisMessageInterceptor} 发送前把租户写入消息头 {@code tenant-id}，
 * 消费前再写回 {@link cn.iocoder.yudao.framework.tenant.core.context.TenantContextHolder}。
 *
 * 序列化：基座 {@link JsonUtils}；消息里放的是「传输无关」的 {@link TicketEvent}，
 * 不直接让领域事件继承 MQ 消息类型。
 */
@Component
@ConditionalOnProperty(name = TicketMqModeEnum.PROPERTY_MQ_MODE, havingValue = TicketMqModeEnum.MODE_REDIS)
@Slf4j
public class RedisTicketEventPublisher implements TicketEventPublisher {

    private final RedisMQTemplate redisMQTemplate;

    public RedisTicketEventPublisher(RedisMQTemplate redisMQTemplate) {
        this.redisMQTemplate = redisMQTemplate;
    }

    @Override
    public void publish(TicketEvent event) {
        if (event == null) {
            return;
        }
        try {
            redisMQTemplate.send(TicketEventRedisMessage.from(event));
        } catch (Exception ex) {
            // 发布是旁路：Redis 不可用不能拖垮工单写入；记录日志后由全量同步 / 人工补发兜底
            log.error("[publish][Redis 工单事件({}) 发送失败]", event, ex);
        }
    }

    /**
     * Redis Stream 消息体：包一层 {@link TicketEvent}（领域事件不继承 MQ 类型）
     *
     * Stream key 固定为 {@code itsm_ticket_events}（基座默认是类名，改类名会丢消息）。
     */
    @Data
    @EqualsAndHashCode(callSuper = true)
    @NoArgsConstructor
    public static class TicketEventRedisMessage extends AbstractRedisStreamMessage {

        /**
         * Stream key（消费组由基座容器按 {@code spring.application.name} 自动创建）
         */
        public static final String STREAM_KEY = "itsm_ticket_events";

        /**
         * 工单事件（Jackson 序列化；LocalDateTime 只有时间戳 + 字段，纯 POJO 可稳反序列化）
         */
        private TicketEvent event;

        public static TicketEventRedisMessage from(TicketEvent event) {
            TicketEventRedisMessage message = new TicketEventRedisMessage();
            message.setEvent(event);
            return message;
        }

        @Override
        @JsonIgnore
        public String getStreamKey() {
            return STREAM_KEY;
        }

    }

}
