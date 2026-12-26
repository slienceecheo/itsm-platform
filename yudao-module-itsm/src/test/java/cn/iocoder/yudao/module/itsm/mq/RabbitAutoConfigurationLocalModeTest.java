package cn.iocoder.yudao.module.itsm.mq;

import org.junit.jupiter.api.Test;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.autoconfigure.amqp.RabbitAutoConfiguration;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

/**
 * 依赖契约测试：{@code spring-boot-starter-amqp} 在 classpath（本模块 compile 依赖）时，
 * 默认 {@code gateway.itsm.mq.mode=local} 不能因为 RabbitMQ 没起而启动失败。
 *
 * 背景：设计文档 §4.2 要求「默认不依赖 RabbitMQ」。RabbitAutoConfiguration 的
 * CachingConnectionFactory 是懒连接、RabbitAdmin 只注册连接监听器不建连，
 * 所以 local 模式下没有 @RabbitListener 消费者时，启动不会连 broker。
 *
 * 验证方式：把 host 指向必然连不上的端口（1），只加载 RabbitAutoConfiguration；
 * 若启动成功且能拿到 RabbitTemplate，说明「装配不等于连接」，默认模式不依赖 RabbitMQ。
 */
public class RabbitAutoConfigurationLocalModeTest {

    @Test
    public void testRabbitAutoConfiguration_doesNotConnectAtStartup() {
        new ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(RabbitAutoConfiguration.class))
                .withPropertyValues(
                        "spring.rabbitmq.host=127.0.0.1",
                        "spring.rabbitmq.port=1", // 必然连不上的端口：任何启动期建连都会失败
                        "spring.rabbitmq.connection-timeout=200ms")
                .run(context -> {
                    assertNull(context.getStartupFailure(),
                            "RabbitAutoConfiguration 不应在启动期连接 broker，实际失败：" + context.getStartupFailure());
                    assertNotNull(context.getBean(RabbitTemplate.class));
                });
    }

}
