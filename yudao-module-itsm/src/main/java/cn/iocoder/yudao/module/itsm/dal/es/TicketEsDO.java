package cn.iocoder.yudao.module.itsm.dal.es;

import lombok.Data;
import org.dromara.easyes.annotation.IndexField;
import org.dromara.easyes.annotation.IndexId;
import org.dromara.easyes.annotation.IndexName;
import org.dromara.easyes.annotation.rely.Analyzer;
import org.dromara.easyes.annotation.rely.FieldType;
import org.dromara.easyes.annotation.rely.IdType;

import java.time.LocalDateTime;

/**
 * ITSM 工单 ES 索引 DO（设计文档 §6.5）
 *
 * 字段与 {@link cn.iocoder.yudao.module.itsm.dal.dataobject.TicketDO} 的检索相关列对齐：
 * title / content 用 IK 分词（需要 ES 安装 analysis-ik 插件）以支持全文检索与相关度排序；
 * status / priority / tenantId 用 keyword 做等值过滤；createTime 用 date 支持范围过滤。
 *
 * 说明：包名必须为 `cn.iocoder.yudao.module.itsm.dal.es`——基座
 * {@code YudaoElasticsearchAutoConfiguration} 的 `@EsMapperScan("${yudao.info.base-package}.module.*.dal.es")`
 * 才能扫描到 {@link TicketEsMapper}。
 */
@IndexName(value = "itsm_ticket")
@Data
public class TicketEsDO {

    /**
     * 工单编号（等同于数据库主键；自定义为 ES 的 _id，便于幂等写入与按 id 删除）
     */
    @IndexId(type = IdType.CUSTOMIZE)
    private Long id;

    /**
     * 工单号（业务唯一，如 T2026120001）
     */
    @IndexField(fieldType = FieldType.KEYWORD)
    private String ticketNo;

    /**
     * 标题
     */
    @IndexField(fieldType = FieldType.TEXT, analyzer = Analyzer.IK_MAX_WORD, searchAnalyzer = Analyzer.IK_SMART)
    private String title;

    /**
     * 描述
     */
    @IndexField(fieldType = FieldType.TEXT, analyzer = Analyzer.IK_MAX_WORD, searchAnalyzer = Analyzer.IK_SMART)
    private String content;

    /**
     * 分类编号
     */
    @IndexField(fieldType = FieldType.LONG)
    private Long categoryId;

    /**
     * 优先级
     */
    @IndexField(fieldType = FieldType.INTEGER)
    private Integer priority;

    /**
     * 状态
     */
    @IndexField(fieldType = FieldType.INTEGER)
    private Integer status;

    /**
     * 租户编号
     */
    @IndexField(fieldType = FieldType.LONG)
    private Long tenantId;

    /**
     * 提交人编号
     */
    @IndexField(fieldType = FieldType.LONG)
    private Long reporterId;

    /**
     * 提交人部门编号（建单时快照）
     *
     * 保留该字段是为了 Task 11 的数据权限（「我部门」范围）能在 ES 侧过滤，而不是回表。
     */
    @IndexField(fieldType = FieldType.LONG)
    private Long reporterDeptId;

    /**
     * 处理人编号
     */
    @IndexField(fieldType = FieldType.LONG)
    private Long assigneeId;

    /**
     * SLA 状态：0 正常 / 1 即将超时 / 2 已超时
     */
    @IndexField(fieldType = FieldType.INTEGER)
    private Integer slaStatus;

    /**
     * 应完成时间（SLA 截止时间）
     */
    @IndexField(fieldType = FieldType.DATE, dateFormat = "yyyy-MM-dd HH:mm:ss")
    private LocalDateTime slaDueTime;

    /**
     * 创建时间
     */
    @IndexField(fieldType = FieldType.DATE, dateFormat = "yyyy-MM-dd HH:mm:ss")
    private LocalDateTime createTime;

}
