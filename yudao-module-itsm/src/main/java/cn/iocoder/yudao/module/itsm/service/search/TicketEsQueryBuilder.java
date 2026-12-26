package cn.iocoder.yudao.module.itsm.service.search;

import cn.hutool.core.collection.CollUtil;
import cn.hutool.core.util.StrUtil;
import cn.iocoder.yudao.framework.common.biz.system.permission.dto.DeptDataPermissionRespDTO;
import cn.iocoder.yudao.module.itsm.controller.admin.ticket.vo.TicketSearchReqVO;
import cn.iocoder.yudao.module.itsm.dal.es.TicketEsDO;
import org.dromara.easyes.core.conditions.select.LambdaEsQueryWrapper;
import org.dromara.easyes.core.kernel.EsWrappers;

/**
 * ITSM 工单 ES 查询条件构建器
 *
 * 从 {@link TicketSearchServiceEsImpl} 抽出来单独成类，是为了**在没有真实 ES 时也能单测**：
 * 直接对 Easy-ES 的 wrapper 调用 {@code WrapperProcessor.buildSearchBuilder(...)}，
 * 即可断言最终 DSL 里的 multi_match / term / range 条件，而不需要任何网络连接。
 *
 * 条件口径与 db 实现保持一致：
 * <ul>
 *     <li>keyword：title / content 的 multi_match（OR 语义、相关度打分），而不是 term 精确匹配；</li>
 *     <li>status / priority / tenantId：term 等值过滤；</li>
 *     <li>createTime：range 闭区间；</li>
 *     <li>排序：createTime desc；</li>
 *     <li><b>数据权限</b>（设计文档 §6.7，与 {@code ItsmTicketDataPermissionRule} 同一口径，见
 *         {@link #applyDataScope}）：ES 查询不走 MyBatis 的 {@code DataPermissionInterceptor}，
 *         必须在 DSL 里显式拼上可见范围，否则搜索会绕过数据权限。</li>
 * </ul>
 */
public final class TicketEsQueryBuilder {

    /**
     * 全文检索字段
     */
    private static final String[] KEYWORD_FIELDS = {"title", "content"};

    /**
     * 「无可见数据」的恒假哨兵条件（与 SQL 侧 {@code WHERE null = null} 对应）
     *
     * Easy-ES 不支持 {@code match_none}；es id 是正整数，{@code eq(id, -1)} 不可能命中任何文档。
     */
    private static final Long NO_PERMISSION_SENTINEL_ID = -1L;

    private TicketEsQueryBuilder() {
    }

    /**
     * 构建 ES 查询条件
     *
     * @param req      搜索条件
     * @param tenantId 租户编号；为空时不加租户过滤（ES 没有基座的租户拦截器，必须手动加）
     * @return Easy-ES 查询 wrapper
     */
    public static LambdaEsQueryWrapper<TicketEsDO> build(TicketSearchReqVO req, Long tenantId) {
        return build(req, tenantId, null, null);
    }

    /**
     * 构建 ES 查询条件（带数据权限）
     *
     * @param req      搜索条件
     * @param tenantId 租户编号；为空时不加租户过滤
     * @param scope    当前用户的数据范围；{@code null}（系统上下文 / 无登录用户）或 {@code all=true} 表示不限制
     * @param userId   当前登录用户编号（{@code scope != null} 时使用）
     * @return Easy-ES 查询 wrapper
     */
    public static LambdaEsQueryWrapper<TicketEsDO> build(TicketSearchReqVO req, Long tenantId,
                                                        DeptDataPermissionRespDTO scope, Long userId) {
        LambdaEsQueryWrapper<TicketEsDO> wrapper = EsWrappers.lambdaQuery(TicketEsDO.class);
        // 1. 关键词：title / content 的全文检索（multi_match，OR 语义 + 相关度打分）
        wrapper.multiMatchQuery(StrUtil.isNotBlank(req.getKeyword()), req.getKeyword(),
                KEYWORD_FIELDS);
        // 2. 等值过滤：状态 / 优先级 / 租户
        wrapper.eq(req.getStatus() != null, TicketEsDO::getStatus, req.getStatus());
        wrapper.eq(req.getPriority() != null, TicketEsDO::getPriority, req.getPriority());
        wrapper.eq(tenantId != null, TicketEsDO::getTenantId, tenantId);
        // 3. 创建时间范围（闭区间）
        if (req.getCreateTime() != null && req.getCreateTime().length == 2
                && req.getCreateTime()[0] != null && req.getCreateTime()[1] != null) {
            wrapper.between(TicketEsDO::getCreateTime, req.getCreateTime()[0], req.getCreateTime()[1]);
        }
        // 4. 数据权限（设计文档 §6.7）：三级可见范围
        applyDataScope(wrapper, scope, userId);
        // 5. 排序：创建时间倒序（与 db 实现 order by id desc 的效果一致）
        wrapper.orderByDesc(TicketEsDO::getCreateTime);
        return wrapper;
    }

    /**
     * 把三级可见范围拼进 ES 查询（与 {@code ItsmTicketDataPermissionRule} 的 SQL 条件同一口径）
     *
     * <ul>
     *     <li>{@code scope == null} 或 {@code all = true}：不限制（系统上下文 / 全部数据权限）；</li>
     *     <li>既无 {@code deptIds} 又无 {@code self}：恒假哨兵（查不到任何文档）；</li>
     *     <li>「我部门」：{@code reporterDeptId IN (deptIds)}；</li>
     *     <li>「我的」：{@code reporterId = me OR assigneeId = me}；</li>
     *     <li>两者同时存在：整体一个 OR 组（一个 {@code and(w -> ... or ... or ...)} 嵌套 bool，
     *         与其它过滤条件（租户 / 状态等）是 AND 关系，不会串成错误的优先级）。</li>
     * </ul>
     *
     * @param wrapper 查询 wrapper
     * @param scope   数据范围（可空）
     * @param userId  当前用户编号
     */
    private static void applyDataScope(LambdaEsQueryWrapper<TicketEsDO> wrapper,
                                       DeptDataPermissionRespDTO scope, Long userId) {
        if (scope == null || Boolean.TRUE.equals(scope.getAll())) {
            return;
        }
        boolean hasDept = CollUtil.isNotEmpty(scope.getDeptIds());
        boolean hasSelf = Boolean.TRUE.equals(scope.getSelf()) && userId != null;
        if (!hasDept && !hasSelf) {
            // 与 SQL 侧 {@code WHERE null = null} 对应：恒假哨兵，保证查不到任何数据
            wrapper.eq(TicketEsDO::getId, NO_PERMISSION_SENTINEL_ID);
            return;
        }
        if (hasDept && hasSelf) {
            wrapper.and(w -> w.in(TicketEsDO::getReporterDeptId, scope.getDeptIds())
                    .or().eq(TicketEsDO::getReporterId, userId)
                    .or().eq(TicketEsDO::getAssigneeId, userId));
            return;
        }
        if (hasDept) {
            wrapper.in(TicketEsDO::getReporterDeptId, scope.getDeptIds());
            return;
        }
        // 仅「我的」：两个等值条件 OR，包在一个嵌套 bool 里，保证是 (reporterId = me OR assigneeId = me)
        wrapper.and(w -> w.eq(TicketEsDO::getReporterId, userId)
                .or().eq(TicketEsDO::getAssigneeId, userId));
    }

}
