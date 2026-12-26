package cn.iocoder.yudao.module.itsm.enums;

import cn.hutool.core.util.ArrayUtil;
import cn.iocoder.yudao.framework.common.core.ArrayValuable;
import lombok.AllArgsConstructor;
import lombok.Getter;

import java.util.Arrays;

/**
 * 工单状态枚举
 *
 * 注意：它是 Flowable 流程状态的投影，不是独立状态机。参见设计文档 §6.3 状态投影
 */
@Getter
@AllArgsConstructor
public enum TicketStatusEnum implements ArrayValuable<Integer> {

    /**
     * 新建（创建工单，流程实例启动）
     */
    NEW(0, "新建"),
    /**
     * 已分配（分派节点任务创建 TASK_CREATED）
     */
    ASSIGNED(1, "已分配"),
    /**
     * 处理中（处理人接单，工单自己的动作，写 accepted_time）
     */
    PROCESSING(2, "处理中"),
    /**
     * 待验收（处理人提交后，验收节点任务创建 TASK_CREATED）
     */
    PENDING_ACCEPT(3, "待验收"),
    /**
     * 已关闭（验收通过，流程结束）
     */
    CLOSED(4, "已关闭");

    public static final Integer[] ARRAYS = Arrays.stream(values()).map(TicketStatusEnum::getStatus).toArray(Integer[]::new);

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

    public static TicketStatusEnum valueOf(Integer status) {
        return ArrayUtil.firstMatch(item -> item.getStatus().equals(status), values());
    }

}
