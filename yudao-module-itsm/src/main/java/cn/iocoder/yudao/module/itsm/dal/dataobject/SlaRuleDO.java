package cn.iocoder.yudao.module.itsm.dal.dataobject;

import cn.iocoder.yudao.framework.tenant.core.db.TenantBaseDO;
import cn.iocoder.yudao.module.itsm.enums.TicketPriorityEnum;
import com.baomidou.mybatisplus.annotation.KeySequence;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

/**
 * ITSM SLA 规则 DO
 *
 * 规则含义：某分类 + 某优先级 → 解决时限（分钟）+ 预警提前量（分钟）（设计文档 §5.1）
 *
 * 匹配口径：按 (categoryId, priority) 精确匹配；同一租户下同一 (categoryId, priority) 只应有一条规则
 * （由 Service 层唯一性校验保证，表上暂未建唯一索引）。
 */
@TableName("itsm_sla_rule")
@KeySequence("itsm_sla_rule_seq") // 用于 Oracle、PostgreSQL、Kingbase、DB2、H2 数据库的主键自增。如果是 MySQL 等数据库，可不写。
@Data
public class SlaRuleDO extends TenantBaseDO {

    /**
     * 规则编号
     */
    @TableId
    private Long id;
    /**
     * 分类编号
     */
    private Long categoryId;
    /**
     * 优先级
     *
     * 枚举 {@link TicketPriorityEnum}
     */
    private Integer priority;
    /**
     * 解决时限（分钟）：建单后多少分钟内应解决，决定工单的 sla_due_time = create_time + duration_minutes
     */
    private Integer durationMinutes;
    /**
     * 预警提前量（分钟）：sla_due_time 落在 [now, now + warn_minutes_before] 内时标记「即将超时」并预警
     */
    private Integer warnMinutesBefore;

}
