package cn.iocoder.yudao.module.itsm.enums;

import lombok.AllArgsConstructor;
import lombok.Getter;

/**
 * ITSM 工单搜索模式枚举
 *
 * 对应设计文档 §4.2 / §6.5 的开关：`gateway.itsm.search.mode`
 * <ul>
 *     <li>{@link #DB}（默认）：MySQL LIKE，零外部依赖；</li>
 *     <li>{@link #ELASTICSEARCH}：Easy-ES 的 {@code TicketEsMapper}，需要真实 ES（启动时连不上就失败，不做静默降级）。</li>
 * </ul>
 *
 * 注意：{@link #PROPERTY_SEARCH_MODE}、{@link #MODE_DB}、{@link #MODE_ELASTICSEARCH} 是编译期常量，
 * 可直接用于 {@code @ConditionalOnProperty} 注解，避免「注解里一份字符串、校验里又一份」漂移。
 */
@Getter
@AllArgsConstructor
public enum TicketSearchModeEnum {

    DB("db"),
    ELASTICSEARCH("elasticsearch");

    /**
     * 工单搜索模式的配置项
     */
    public static final String PROPERTY_SEARCH_MODE = "gateway.itsm.search.mode";
    /**
     * 默认模式：db
     */
    public static final String MODE_DB = "db";
    public static final String MODE_ELASTICSEARCH = "elasticsearch";

    /**
     * 模式值（配置项里的字符串）
     */
    private final String mode;

    /**
     * 按配置值查找枚举
     *
     * @param mode 配置值
     * @return 枚举；配置值不合法时返回 null（由调用方抛出带提示的异常，避免启动时只有 NPE）
     */
    public static TicketSearchModeEnum findByMode(String mode) {
        for (TicketSearchModeEnum value : values()) {
            if (value.mode.equals(mode)) {
                return value;
            }
        }
        return null;
    }

}
