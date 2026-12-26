package cn.iocoder.yudao.module.itsm.dal.dataobject;

import cn.iocoder.yudao.framework.tenant.core.db.TenantBaseDO;
import cn.iocoder.yudao.module.itsm.enums.TicketStatusEnum;
import com.baomidou.mybatisplus.annotation.KeySequence;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * ITSM 工单 DO
 */
@TableName("itsm_ticket")
@KeySequence("itsm_ticket_seq") // 用于 Oracle、PostgreSQL、Kingbase、DB2、H2 数据库的主键自增。如果是 MySQL 等数据库，可不写。
@Data
public class TicketDO extends TenantBaseDO {

    /**
     * 工单编号
     */
    @TableId
    private Long id;
    /**
     * 工单号（业务唯一，如 T2026120001）
     */
    private String ticketNo;
    /**
     * 标题
     */
    private String title;
    /**
     * 描述
     */
    private String content;
    /**
     * 分类编号
     */
    private Long categoryId;
    /**
     * 优先级（低 / 中 / 高 / 紧急）
     */
    private Integer priority;
    /**
     * 状态
     *
     * 枚举 {@link TicketStatusEnum}
     */
    private Integer status;
    /**
     * 提交人编号
     */
    private Long reporterId;
    /**
     * 提交人部门编号（建单时快照，不实时 join 用户表）
     */
    private Long reporterDeptId;
    /**
     * 处理人编号
     */
    private Long assigneeId;
    /**
     * Flowable 流程实例编号
     */
    private String processInstanceId;
    /**
     * 应完成时间（SLA 截止时间）
     */
    private LocalDateTime slaDueTime;
    /**
     * SLA 状态：0 正常 / 1 即将超时 / 2 已超时
     */
    private Integer slaStatus;
    /**
     * 接单时间（处理人接单，状态 1 已分配 → 2 处理中）
     */
    private LocalDateTime acceptedTime;
    /**
     * 解决时间（SLA 按解决停表）
     */
    private LocalDateTime resolvedTime;
    /**
     * 关闭时间
     */
    private LocalDateTime closedTime;

}
