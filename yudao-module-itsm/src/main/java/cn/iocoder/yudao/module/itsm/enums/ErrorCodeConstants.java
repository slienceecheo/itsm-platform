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

}
