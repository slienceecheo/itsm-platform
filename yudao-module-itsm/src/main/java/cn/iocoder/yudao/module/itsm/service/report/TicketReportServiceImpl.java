package cn.iocoder.yudao.module.itsm.service.report;

import cn.hutool.core.collection.CollUtil;
import cn.iocoder.yudao.framework.common.util.collection.CollectionUtils;
import cn.iocoder.yudao.framework.datapermission.core.annotation.DataPermission;
import cn.iocoder.yudao.framework.tenant.core.context.TenantContextHolder;
import cn.iocoder.yudao.module.itsm.controller.admin.ticket.vo.TicketAssigneeRankRespVO;
import cn.iocoder.yudao.module.itsm.controller.admin.ticket.vo.TicketCountRespVO;
import cn.iocoder.yudao.module.itsm.controller.admin.ticket.vo.TicketReportExcelVO;
import cn.iocoder.yudao.module.itsm.controller.admin.ticket.vo.TicketReportSummaryRespVO;
import cn.iocoder.yudao.module.itsm.dal.mysql.TicketMapper;
import cn.iocoder.yudao.module.itsm.dal.mysql.dto.TicketReportGroupCountDTO;
import cn.iocoder.yudao.module.itsm.dal.mysql.dto.TicketReportSlaStatDTO;
import cn.iocoder.yudao.module.itsm.enums.TicketStatusEnum;
import cn.iocoder.yudao.module.system.api.user.AdminUserApi;
import cn.iocoder.yudao.module.system.api.user.dto.AdminUserRespDTO;
import jakarta.annotation.Resource;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.Objects;

import static cn.iocoder.yudao.framework.common.util.collection.CollectionUtils.convertList;
import static cn.iocoder.yudao.framework.common.util.collection.CollectionUtils.convertSet;

/**
 * ITSM 工单报表 Service 实现（Task 10，实施文档 §8.1）
 *
 * 实现要点：
 * <ul>
 *     <li>聚合 SQL 全部在 {@link TicketMapper} 中以注解 {@code @Select} 编写（见「报表统计」小节），
 *         显式带 {@code tenant_id = #{tenantId} AND deleted = 0}；Service 统一用
 *         {@code TenantContextHolder.getRequiredTenantId()} 取当前租户并传入（与工单深分页口径一致，
 *         没有租户上下文直接抛 NPE 快速失败）；</li>
 *     <li>不依赖基座租户拦截器：注解 SQL 的租户改写依赖 JSqlParser，显式租户条件更稳，也能在 BaseDbUnitTest 切片里单测隔离；</li>
 *     <li>countByStatus 固定补齐 0..4 五个状态（0 条也返回），countByCategory 返回实际存在的分组（含未分类 null）；</li>
 *     <li>处理人昵称通过基座 {@link AdminUserApi#getUserList(java.util.Collection)} 批量拼接（一次调用），
 *         用户不存在时昵称为 null。</li>
 * </ul>
 */
@Service
@DataPermission(enable = false) // 报表是租户级全量统计（权限 itsm:report:query 单独控制），不按工单三级可见范围过滤
public class TicketReportServiceImpl implements TicketReportService {

    /**
     * 按处理人排行默认取前 N 名
     */
    public static final int DEFAULT_ASSIGNEE_TOP_N = 10;

    @Resource
    private TicketMapper ticketMapper;

    @Resource
    private AdminUserApi adminUserApi;

    @Override
    public TicketReportSummaryRespVO getSummary() {
        Long tenantId = TenantContextHolder.getRequiredTenantId();
        List<TicketCountRespVO> statusCounts = countByStatus(tenantId);
        long totalCount = statusCounts.stream().mapToLong(TicketCountRespVO::getCount).sum();
        return new TicketReportSummaryRespVO()
                .setTotalCount(totalCount)
                .setStatusCounts(statusCounts)
                .setCategoryCounts(countByCategory(tenantId))
                .setAvgResolveMinutes(avgResolveMinutes(tenantId))
                .setSlaAchieveRate(slaAchieveRate(tenantId))
                .setAssigneeRanks(countByAssigneeTop(tenantId, DEFAULT_ASSIGNEE_TOP_N));
    }

    @Override
    public List<TicketCountRespVO> countByStatus() {
        return countByStatus(TenantContextHolder.getRequiredTenantId());
    }

    private List<TicketCountRespVO> countByStatus(Long tenantId) {
        List<TicketReportGroupCountDTO> grouped = ticketMapper.selectCountGroupByStatus(tenantId);
        // 固定按枚举顺序补齐 0..4，数量为 0 的状态也返回（前端图表直接渲染）
        List<TicketCountRespVO> result = new ArrayList<>(TicketStatusEnum.values().length);
        for (TicketStatusEnum statusEnum : TicketStatusEnum.values()) {
            long count = grouped.stream()
                    .filter(dto -> Objects.equals(dto.getGroupId(), statusEnum.getStatus().longValue()))
                    .mapToLong(dto -> dto.getCount() == null ? 0L : dto.getCount())
                    .sum();
            result.add(new TicketCountRespVO()
                    .setGroupId(statusEnum.getStatus().longValue())
                    .setGroupName(statusEnum.getName())
                    .setCount(count));
        }
        return result;
    }

    @Override
    public List<TicketCountRespVO> countByCategory() {
        return countByCategory(TenantContextHolder.getRequiredTenantId());
    }

    private List<TicketCountRespVO> countByCategory(Long tenantId) {
        List<TicketReportGroupCountDTO> grouped = ticketMapper.selectCountGroupByCategory(tenantId);
        return convertList(grouped, dto -> new TicketCountRespVO()
                .setGroupId(dto.getGroupId())
                .setGroupName(dto.getGroupName())
                .setCount(dto.getCount() == null ? 0L : dto.getCount()));
    }

    @Override
    public double slaAchieveRate() {
        return slaAchieveRate(TenantContextHolder.getRequiredTenantId());
    }

    private double slaAchieveRate(Long tenantId) {
        TicketReportSlaStatDTO stat = ticketMapper.selectSlaAchieveStat(tenantId);
        if (stat == null || stat.getTotal() == null || stat.getTotal() <= 0L) {
            return 0.0;
        }
        long achieved = stat.getAchieved() == null ? 0L : stat.getAchieved();
        return (double) achieved / stat.getTotal();
    }

    @Override
    public double avgResolveMinutes() {
        return avgResolveMinutes(TenantContextHolder.getRequiredTenantId());
    }

    private double avgResolveMinutes(Long tenantId) {
        Double avgSeconds = ticketMapper.selectAvgResolveSeconds(tenantId);
        if (avgSeconds == null) {
            return 0.0;
        }
        return avgSeconds / 60.0;
    }

    @Override
    public List<TicketAssigneeRankRespVO> countByAssigneeTop(int limit) {
        return countByAssigneeTop(TenantContextHolder.getRequiredTenantId(), limit);
    }

    private List<TicketAssigneeRankRespVO> countByAssigneeTop(Long tenantId, int limit) {
        if (limit <= 0) {
            return new ArrayList<>();
        }
        List<TicketReportGroupCountDTO> grouped = ticketMapper.selectCountGroupByAssignee(tenantId, limit);
        if (CollUtil.isEmpty(grouped)) {
            return new ArrayList<>();
        }
        // 昵称：一次批量查询 AdminUserApi（避免 N+1）
        Set<Long> assigneeIds = convertSet(grouped, TicketReportGroupCountDTO::getGroupId);
        Map<Long, AdminUserRespDTO> userMap = CollUtil.isEmpty(assigneeIds)
                ? Map.of() : CollectionUtils.convertMap(adminUserApi.getUserList(assigneeIds),
                AdminUserRespDTO::getId, user -> user);
        return convertList(grouped, dto -> {
            AdminUserRespDTO user = userMap.get(dto.getGroupId());
            return new TicketAssigneeRankRespVO()
                    .setAssigneeId(dto.getGroupId())
                    .setAssigneeNickname(user == null ? null : user.getNickname())
                    .setCount(dto.getCount() == null ? 0L : dto.getCount());
        });
    }

    @Override
    public List<TicketReportExcelVO> getExcelRows() {
        TicketReportSummaryRespVO summary = getSummary();
        List<TicketReportExcelVO> rows = new ArrayList<>();
        // 1. 工单总量
        rows.add(buildExcelRow("工单总量", "全部", String.valueOf(summary.getTotalCount())));
        // 2. 按状态分布
        for (TicketCountRespVO vo : summary.getStatusCounts()) {
            rows.add(buildExcelRow("按状态分布", vo.getGroupName(), String.valueOf(vo.getCount())));
        }
        // 3. 按分类分布
        for (TicketCountRespVO vo : summary.getCategoryCounts()) {
            rows.add(buildExcelRow("按分类分布", formatCategoryGroup(vo), String.valueOf(vo.getCount())));
        }
        // 4. 平均处理时长（分钟，保留两位小数）
        rows.add(buildExcelRow("平均处理时长（分钟）", "全部",
                BigDecimal.valueOf(summary.getAvgResolveMinutes()).setScale(2, RoundingMode.HALF_UP).toPlainString()));
        // 5. SLA 达成率（百分比，保留两位小数）
        rows.add(buildExcelRow("SLA 达成率（%）", "全部",
                BigDecimal.valueOf(summary.getSlaAchieveRate() * 100).setScale(2, RoundingMode.HALF_UP).toPlainString()));
        // 6. 按处理人排行
        for (TicketAssigneeRankRespVO vo : summary.getAssigneeRanks()) {
            rows.add(buildExcelRow("按处理人排行", formatAssigneeGroup(vo), String.valueOf(vo.getCount())));
        }
        return rows;
    }

    /**
     * 分类分组展示名：优先分类名，分类不存在 / 已删除时退回「分类#{id}」，未分类显示「未分类」
     */
    private static String formatCategoryGroup(TicketCountRespVO vo) {
        if (vo.getGroupName() != null) {
            return vo.getGroupName();
        }
        return vo.getGroupId() == null ? "未分类" : "分类#" + vo.getGroupId();
    }

    /**
     * 处理人分组展示名：优先昵称，用户不存在时退回「用户#{id}」
     */
    private static String formatAssigneeGroup(TicketAssigneeRankRespVO vo) {
        if (vo.getAssigneeNickname() != null) {
            return vo.getAssigneeNickname();
        }
        return vo.getAssigneeId() == null ? "未知" : "用户#" + vo.getAssigneeId();
    }

    private static TicketReportExcelVO buildExcelRow(String metric, String group, String value) {
        return new TicketReportExcelVO().setMetric(metric).setGroup(group).setValue(value);
    }

}
