package cn.iocoder.yudao.module.itsm.service.sla;

import cn.iocoder.yudao.module.itsm.dal.dataobject.TicketDO;
import cn.iocoder.yudao.module.itsm.enums.SlaNotifyLevelEnum;

/**
 * SLA 通知器：SLA 预警 / 超时后的通知发送入口
 *
 * 为什么单独抽一个接口（设计文档 §6.4 / §6.6）：
 * 1. SLA 扫描只负责「算」与「改状态」，通知渠道（基座站内信 / 未来的 MQ、SSE）是可替换的；
 * 2. 站内信模板在数据库里（Task 8 负责初始化模板），模板缺失时通知会抛异常——
 *    SLA 状态必须已经落库，通知失败只能记录日志，不能回滚扫描。接口让默认实现能吞掉这类异常，
 *    也便于单元测试用 Mock 断言「通知了谁、什么级别」。
 */
public interface SlaNotifier {

    /**
     * 通知一条工单的 SLA 变化
     *
     * 通知对象（设计文档 §6.4）：处理人 + 处理人所在部门负责人；工单还没分派处理人时，
     * 通知提交人 + 提交人所在部门负责人。**不改派处理人**。
     *
     * @param ticket 工单（slaStatus 已被置为目标级别）
     * @param level  通知级别（warning / overdue）
     */
    void notify(TicketDO ticket, SlaNotifyLevelEnum level);

}
