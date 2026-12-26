package cn.iocoder.yudao.module.itsm.enums;

import cn.hutool.core.util.ArrayUtil;
import cn.iocoder.yudao.framework.common.core.ArrayValuable;
import lombok.AllArgsConstructor;
import lombok.Getter;

import java.util.Arrays;

/**
 * 工单 SLA 状态枚举（设计文档 §5.2）
 *
 * 0 正常 / 1 即将超时 / 2 已超时
 */
@Getter
@AllArgsConstructor
public enum SlaStatusEnum implements ArrayValuable<Integer> {

    NORMAL(0, "正常"),
    WARNING(1, "即将超时"),
    OVERDUE(2, "已超时");

    public static final Integer[] ARRAYS = Arrays.stream(values()).map(SlaStatusEnum::getStatus).toArray(Integer[]::new);

    /**
     * 状态值
     */
    private final Integer status;
    /**
     * 状态名
     */
    private final String name;

    @Override
    public Integer[] array() {
        return ARRAYS;
    }

    public static SlaStatusEnum valueOf(Integer status) {
        return ArrayUtil.firstMatch(item -> item.getStatus().equals(status), values());
    }

}
