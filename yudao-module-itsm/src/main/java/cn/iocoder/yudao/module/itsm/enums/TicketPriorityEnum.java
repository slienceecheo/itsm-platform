package cn.iocoder.yudao.module.itsm.enums;

import cn.hutool.core.util.ArrayUtil;
import cn.iocoder.yudao.framework.common.core.ArrayValuable;
import lombok.AllArgsConstructor;
import lombok.Getter;

import java.util.Arrays;

/**
 * 工单优先级枚举
 *
 * 低 / 中 / 高 / 紧急，数值越大越紧急（用于列表排序、SLA 规则匹配）
 */
@Getter
@AllArgsConstructor
public enum TicketPriorityEnum implements ArrayValuable<Integer> {

    LOW(1, "低"),
    MEDIUM(2, "中"),
    HIGH(3, "高"),
    URGENT(4, "紧急");

    public static final Integer[] ARRAYS = Arrays.stream(values())
            .map(TicketPriorityEnum::getPriority).toArray(Integer[]::new);

    /**
     * 优先级
     */
    private final Integer priority;
    /**
     * 名称
     */
    private final String name;

    @Override
    public Integer[] array() {
        return ARRAYS;
    }

    public static TicketPriorityEnum valueOf(Integer priority) {
        return ArrayUtil.firstMatch(item -> item.getPriority().equals(priority), values());
    }

}
