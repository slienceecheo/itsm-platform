package cn.iocoder.yudao.module.itsm.dal.mysql.dto;

import lombok.Data;

/**
 * ITSM 报表：分组计数（Mapper 聚合查询结果）
 *
 * 用于按状态 / 按分类 / 按处理人三种 GROUP BY 聚合：{@code groupId} 为分组键（状态值、分类编号、处理人编号），
 * {@code groupName} 为可选的展示名（分类名），{@code count} 为工单数量。
 *
 * 说明：字段使用驼峰，Mapper 的注解 SQL 用 {@code group_id} / {@code group_name} / {@code count} 别名，
 * 由 MyBatis 的 map-underscore-to-camel-case 完成映射（MyBatis-Plus 默认开启）。
 */
@Data
public class TicketReportGroupCountDTO {

    /**
     * 分组键
     */
    private Long groupId;
    /**
     * 分组展示名（可空）
     */
    private String groupName;
    /**
     * 工单数量
     */
    private Long count;

}
