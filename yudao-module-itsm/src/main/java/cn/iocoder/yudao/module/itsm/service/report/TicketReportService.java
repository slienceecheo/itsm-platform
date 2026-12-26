package cn.iocoder.yudao.module.itsm.service.report;

import cn.iocoder.yudao.module.itsm.controller.admin.ticket.vo.TicketAssigneeRankRespVO;
import cn.iocoder.yudao.module.itsm.controller.admin.ticket.vo.TicketCountRespVO;
import cn.iocoder.yudao.module.itsm.controller.admin.ticket.vo.TicketReportExcelVO;
import cn.iocoder.yudao.module.itsm.controller.admin.ticket.vo.TicketReportSummaryRespVO;

import java.util.List;

/**
 * ITSM 工单报表 Service 接口（Task 10，实施文档 §8.1 五个指标）
 *
 * 所有指标都只统计**当前租户**（{@code TenantContextHolder.getRequiredTenantId()}）且逻辑未删除的工单；
 * 没有租户上下文时直接抛 {@link NullPointerException}（与工单深分页口径一致，不静默返回 0 或全租户数据）。
 */
public interface TicketReportService {

    /**
     * 报表汇总：一次返回全部五个指标
     *
     * 等价于依次调用 {@link #countByStatus()}、{@link #countByCategory()}、{@link #slaAchieveRate()}、
     * {@link #avgResolveMinutes()}、{@link #countByAssigneeTop(int)}（默认前 10），
     * 外加工单总量 = 各状态数量之和。
     *
     * @return 报表汇总
     */
    TicketReportSummaryRespVO getSummary();

    /**
     * 按状态分布：固定按 {@code TicketStatusEnum} 顺序（0 新建 → 4 已关闭）返回 5 行，数量为 0 的状态也返回
     *
     * @return 每个状态的工单数（groupId = 状态值，groupName = 状态名）
     */
    List<TicketCountRespVO> countByStatus();

    /**
     * 按分类分布：统计当前租户每个分类的工单数，含「未分类」（groupId 为空）分组
     *
     * 分类名经 {@code itsm_ticket_category} 左连接拼接（同租户且未删除才拼接，否则 groupName 为空）。
     * 按数量倒序，数量相同按分类编号升序（含未分类的 null 分组，数量相同时其相对位置由数据库 NULL 排序规则决定）；
     * 没有工单时返回空列表。
     *
     * @return 每个分类的工单数（groupId = 分类编号，groupName = 分类名）
     */
    List<TicketCountRespVO> countByCategory();

    /**
     * SLA 达成率（0 ~ 1）
     *
     * 口径（设计文档 §6.4：SLA 按解决停表，{@code resolved_time} 记录处理完成时间）：
     * <ul>
     *     <li>分母：已关闭（status = 4 已关闭）且配置了 SLA（{@code sla_due_time IS NOT NULL}）的工单数；</li>
     *     <li>分子：分母中 {@code resolved_time IS NOT NULL AND resolved_time <= sla_due_time} 的工单数；</li>
     *     <li>分母为 0（没有已关闭且有 SLA 的工单）时返回 {@code 0.0}，不返回 null / NaN；</li>
     *     <li>未关闭的工单（含处理中、待验收）不参与达成率——验收驳回回到处理中后 {@code resolved_time} 会被清空，
     *         只有最终关闭的工单才有稳定的解决时间。</li>
     * </ul>
     *
     * @return SLA 达成率（0 ~ 1）；分母为 0 时返回 0.0
     */
    double slaAchieveRate();

    /**
     * 平均处理时长（分钟）
     *
     * 口径：对 {@code resolved_time IS NOT NULL} 的工单，取 {@code resolved_time - create_time} 的平均值
     * （SQL 侧按秒求差求平均，再除以 60 换算为分钟）；没有已解决工单时返回 {@code 0.0}，不返回 null。
     *
     * @return 平均处理时长（分钟）；没有已解决工单时返回 0.0
     */
    double avgResolveMinutes();

    /**
     * 按处理人排行：按工单的 {@code assignee_id} 分组计数，数量倒序（相同按处理人编号升序）取前 limit 名
     *
     * 未分配（{@code assignee_id IS NULL}）的工单不计入；昵称经 {@code AdminUserApi#getUserList} 批量拼接，
     * 用户不存在时昵称为 null。limit <= 0 时返回空列表。
     *
     * @param limit 最多返回条数
     * @return 处理人排行
     */
    List<TicketAssigneeRankRespVO> countByAssigneeTop(int limit);

    /**
     * 报表汇总拍平为 Excel 导出行（指标 / 分组 / 数值）
     *
     * @return 导出行列表（顺序稳定：总量 → 按状态 → 按分类 → 平均处理时长 → SLA 达成率 → 按处理人排行）
     */
    List<TicketReportExcelVO> getExcelRows();

}