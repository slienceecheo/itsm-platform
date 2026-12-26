package cn.iocoder.yudao.module.itsm.enums;

import cn.iocoder.yudao.framework.common.exception.ErrorCode;

/**
 * ITSM 错误码枚举类
 *
 * itsm 系统，使用 1-070-000-000 段
 */
public interface ErrorCodeConstants {

    // ========== 工单 1-070-000-000 ==========
    ErrorCode TICKET_NOT_EXISTS = new ErrorCode(1_070_000_000, "工单不存在");
    ErrorCode TICKET_STATUS_CHANGED = new ErrorCode(1_070_000_001, "工单状态已变更，请刷新后重试");
    ErrorCode TICKET_STATUS_INVALID = new ErrorCode(1_070_000_002, "工单状态流转不正确");
    ErrorCode TICKET_NO_EXCEED = new ErrorCode(1_070_000_003, "工单号【{}】当日序号已用尽（上限 9999），请联系管理员");
    ErrorCode TICKET_FLOW_NOT_STARTED = new ErrorCode(1_070_000_004, "工单未启动流程，无法执行流转操作");
    ErrorCode TICKET_FLOW_TASK_NOT_EXISTS = new ErrorCode(1_070_000_005, "工单当前没有【{}】任务，可能已被处理，请刷新后重试");
    ErrorCode TICKET_NOT_ASSIGNEE = new ErrorCode(1_070_000_006, "只有被分派的处理人可以接单");
    ErrorCode TICKET_ASSIGNEE_INVALID = new ErrorCode(1_070_000_007, "处理人不存在或已被禁用");

    // ========== SLA 规则 1-070-001-000 ==========
    ErrorCode SLA_RULE_NOT_EXISTS = new ErrorCode(1_070_001_000, "SLA 规则不存在");
    ErrorCode SLA_RULE_DUPLICATE = new ErrorCode(1_070_001_001, "该分类与优先级的 SLA 规则已存在");

}
