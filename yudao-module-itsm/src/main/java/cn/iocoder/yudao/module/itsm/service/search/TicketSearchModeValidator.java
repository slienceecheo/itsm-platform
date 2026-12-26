package cn.iocoder.yudao.module.itsm.service.search;

import cn.iocoder.yudao.module.itsm.enums.TicketSearchModeEnum;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;

/**
 * ITSM 工单搜索模式启动校验
 *
 * 对应设计文档 §4.2 / §6.5 / §6.10：
 * <ol>
 *     <li>配置值合法性：`gateway.itsm.search.mode` 只能是 `db` 或 `elasticsearch`；
 *         配成其它值（如 `foobar`）时两个 {@code TicketSearchService} 实现都不会装配，
 *         这里在启动阶段直接抛异常并给出明确提示，而不是等第一次请求才报 NoSuchBeanDefinition；</li>
 *     <li>ES fail fast：模式为 `elasticsearch` 但 ES 连不上时**启动失败**，不静默降级到 db。</li>
 * </ol>
 */
@Configuration
@Slf4j
public class TicketSearchModeValidator {

    private final Environment environment;

    public TicketSearchModeValidator(Environment environment) {
        this.environment = environment;
        validateMode(environment);
    }

    /**
     * 校验配置值是否合法（构造期即校验，非法值让启动直接失败）
     *
     * 未配置（null）= 默认 db，合法；但「配置了键、值为空白」（如 `mode: ""`）不合法：
     * `@ConditionalOnProperty(havingValue = "db", matchIfMissing = true)` 在键存在但值为空时
     * **不匹配**，两个实现都不会装配；这里在构造期就给出明确提示，而不是等运行时 NoSuchBeanDefinition。
     */
    static void validateMode(Environment environment) {
        String mode = environment.getProperty(TicketSearchModeEnum.PROPERTY_SEARCH_MODE);
        if (mode == null) {
            return;
        }
        if (mode.isBlank()) {
            throw new IllegalStateException(String.format(
                    "配置项 %s 的值为空白 [%s]，不合法；请设置为 [%s] 或 [%s]，或删除该配置项使用默认值 [%s]",
                    TicketSearchModeEnum.PROPERTY_SEARCH_MODE, mode,
                    TicketSearchModeEnum.MODE_DB, TicketSearchModeEnum.MODE_ELASTICSEARCH,
                    TicketSearchModeEnum.MODE_DB));
        }
        TicketSearchModeEnum modeEnum = TicketSearchModeEnum.findByMode(mode.trim());
        if (modeEnum == null) {
            throw new IllegalStateException(String.format(
                    "配置项 %s 的值 [%s] 不合法，只能为 [%s] 或 [%s]",
                    TicketSearchModeEnum.PROPERTY_SEARCH_MODE, mode,
                    TicketSearchModeEnum.MODE_DB, TicketSearchModeEnum.MODE_ELASTICSEARCH));
        }
    }

    /**
     * 启动后校验 ES 可达性：模式为 elasticsearch 但连不上 ES → 抛异常让启动失败
     *
     * 用 {@link SmartInitializingSingleton} 保证在单例初始化完成后执行，
     * 此时 {@link TicketSearchServiceEsImpl} 一定是已装配好的单例。
     */
    @Bean
    public SmartInitializingSingleton ticketSearchEsHealthCheck(
            ObjectProvider<TicketSearchService> searchServiceProvider) {
        return () -> {
            String mode = environment.getProperty(TicketSearchModeEnum.PROPERTY_SEARCH_MODE);
            if (!TicketSearchModeEnum.MODE_ELASTICSEARCH.equals(mode == null ? null : mode.trim())) {
                return;
            }
            TicketSearchService searchService = searchServiceProvider.getIfAvailable();
            if (!(searchService instanceof TicketSearchServiceEsImpl)) {
                throw new IllegalStateException(String.format(
                        "配置项 %s=%s，但未装配 TicketSearchServiceEsImpl（检查 yudao-spring-boot-starter-elasticsearch 依赖与 easy-es.enable 配置）",
                        TicketSearchModeEnum.PROPERTY_SEARCH_MODE, mode));
            }
            if (!((TicketSearchServiceEsImpl) searchService).ping()) {
                throw new IllegalStateException(String.format(
                        "配置项 %s=%s，但 Elasticsearch 不可达；请确认 easy-es.address 配置且 ES 已启动"
                                + "（设计文档 §6.5：ES 模式连不上 ES 必须启动失败，不允许静默降级到 db）",
                        TicketSearchModeEnum.PROPERTY_SEARCH_MODE, mode));
            }
        };
    }

}
