package cn.iocoder.yudao.module.itsm.framework.datapermission;

import cn.hutool.core.collection.CollUtil;
import cn.hutool.core.util.ObjUtil;
import cn.iocoder.yudao.framework.common.biz.system.permission.PermissionCommonApi;
import cn.iocoder.yudao.framework.common.biz.system.permission.dto.DeptDataPermissionRespDTO;
import cn.iocoder.yudao.framework.common.enums.UserTypeEnum;
import cn.iocoder.yudao.framework.common.util.collection.CollectionUtils;
import cn.iocoder.yudao.framework.common.util.json.JsonUtils;
import cn.iocoder.yudao.framework.datapermission.core.rule.DataPermissionRule;
import cn.iocoder.yudao.framework.mybatis.core.util.MyBatisUtils;
import cn.iocoder.yudao.framework.security.core.LoginUser;
import cn.iocoder.yudao.framework.security.core.util.SecurityFrameworkUtils;
import cn.iocoder.yudao.module.itsm.dal.dataobject.TicketDO;
import lombok.extern.slf4j.Slf4j;
import net.sf.jsqlparser.expression.Alias;
import net.sf.jsqlparser.expression.Expression;
import net.sf.jsqlparser.expression.LongValue;
import net.sf.jsqlparser.expression.operators.conditional.OrExpression;
import net.sf.jsqlparser.expression.operators.relational.EqualsTo;
import net.sf.jsqlparser.expression.operators.relational.ExpressionList;
import net.sf.jsqlparser.expression.operators.relational.InExpression;
import net.sf.jsqlparser.expression.operators.relational.ParenthesedExpressionList;
import org.springframework.stereotype.Component;

import java.util.Objects;
import java.util.Set;

/**
 * ITSM 工单的数据权限规则（设计文档 §6.7「三级可见范围」）
 *
 * <p>为什么不用基座的 {@code DeptDataPermissionRule}：它一张表只能配置一个部门列、一个用户列，
 * 而工单的「我自己」是两列 OR（{@code reporter_id OR assignee_id}），「我部门」又是第三列
 * （{@code reporter_dept_id}，建单时快照）。所以这里自定义 {@link DataPermissionRule}。
 *
 * <p><b>三级可见范围 → 基座 {@link DeptDataPermissionRespDTO} 的映射</b>（与基座
 * {@code DeptDataPermissionRule} 语义保持一致：多个角色的数据范围取并集）：
 * <table border="1">
 *     <caption>映射关系</caption>
 *     <tr><th>角色数据范围（{@code system_role.data_scope}）</th><th>生成的 WHERE 片段</th></tr>
 *     <tr><td>全部数据（ALL，{@code all = true}）</td><td>不拼接条件（看全部）</td></tr>
 *     <tr><td>仅本人（SELF，{@code self = true}）</td><td>{@code (reporter_id = 我 OR assignee_id = 我)}</td></tr>
 *     <tr><td>本部门 / 本部门及以下 / 指定部门（{@code deptIds} 非空）</td>
 *         <td>{@code reporter_dept_id IN (部门树)}</td></tr>
 *     <tr><td>同时有 SELF 和部门（多角色）</td>
 *         <td>{@code (reporter_dept_id IN (...) OR reporter_id = 我 OR assignee_id = 我)}</td></tr>
 *     <tr><td>既无部门又无本人</td><td>{@code null = null}（恒假，查不到任何数据）</td></tr>
 * </table>
 *
 * <p><b>系统上下文（无登录用户 / 非管理员用户类型）不拼接条件</b>：Quartz 的 SLA 扫描、Flowable
 * 事件监听器、MQ 消费者、缓存回源都没有「当前用户」，它们必须看到全部工单，否则会漏扫描 / 漏投影。
 *
 * <p><b>为什么列表页用「我部门」而不是实时 join 用户表</b>：{@code reporter_dept_id} 是建单时的快照，
 * 部门调整不改写历史工单（设计文档 §6.7）；实时 join 会让历史工单在人员调动后凭空消失。
 *
 * <p><b>缓存 / ES 路径</b>：{@link #isVisible(TicketDO)} 与 {@link #getCurrentUserScope()} 暴露了与 SQL 条件
 * 同一口径的判定，供「不经过 MyBatis 拦截器」的读路径使用（详情缓存按 id 命中缓存、ES 搜索走索引），
 * 否则这两条路径会绕过数据权限。
 *
 * @see <a href="docs/superpowers/specs/2026-12-26-itsm-design.md">设计文档 §6.7 权限与数据权限</a>
 */
@Component
@Slf4j
public class ItsmTicketDataPermissionRule implements DataPermissionRule {

    /**
     * {@link LoginUser} 的 Context 缓存 Key
     *
     * 与基座 {@code DeptDataPermissionRule} 用不同的 key：两者语义不同（基座是 dept_id / user_id 两列），
     * 互不覆盖。
     */
    public static final String CONTEXT_KEY = ItsmTicketDataPermissionRule.class.getSimpleName();

    /**
     * 工单表
     */
    private static final String TICKET_TABLE = "itsm_ticket";
    /**
     * 提交人列（「我的」的第一半）
     */
    private static final String REPORTER_COLUMN = "reporter_id";
    /**
     * 处理人列（「我的」的另一半）
     */
    private static final String ASSIGNEE_COLUMN = "assignee_id";
    /**
     * 提交人部门列（「我部门」，建单时快照）
     */
    private static final String REPORTER_DEPT_COLUMN = "reporter_dept_id";

    private static final Set<String> TABLE_NAMES = Set.of(TICKET_TABLE);

    private final PermissionCommonApi permissionApi;

    public ItsmTicketDataPermissionRule(PermissionCommonApi permissionApi) {
        this.permissionApi = permissionApi;
    }

    @Override
    public Set<String> getTableNames() {
        return TABLE_NAMES;
    }

    @Override
    public Expression getExpression(String tableName, Alias tableAlias) {
        // 1. 无登录用户 / 非管理员用户类型（定时任务 / Flowable 事件 / MQ 消费者）：系统上下文，不加条件
        LoginUser loginUser = getDataPermissionLoginUser();
        if (loginUser == null) {
            return null;
        }
        DeptDataPermissionRespDTO scope = getScope(loginUser);
        // 2. 「全部」：不加条件
        if (Boolean.TRUE.equals(scope.getAll())) {
            return null;
        }
        // 3. 既不能看部门、又不能看自己 → 恒假，保证返回空集（与基座 DeptDataPermissionRule 一致）
        if (CollUtil.isEmpty(scope.getDeptIds()) && !Boolean.TRUE.equals(scope.getSelf())) {
            return new EqualsTo(null, null); // WHERE null = null
        }
        // 4. 逐个维度构建条件：部门可见 + 自己可见（我提交的、我处理的）
        Expression deptExpression = buildDeptExpression(tableName, tableAlias, scope.getDeptIds());
        EqualsTo reporterExpression = buildUserColumnExpression(tableName, tableAlias, REPORTER_COLUMN,
                scope.getSelf(), loginUser.getId());
        EqualsTo assigneeExpression = buildUserColumnExpression(tableName, tableAlias, ASSIGNEE_COLUMN,
                scope.getSelf(), loginUser.getId());
        if (deptExpression == null && reporterExpression == null) {
            log.warn("[getExpression][Table({}) Alias({}) DeptDataPermission({}) 构建的条件为空，按无数据权限处理]",
                    tableName, tableAlias == null ? null : tableAlias.getName(), JsonUtils.toJsonString(scope));
            return new EqualsTo(null, null);
        }
        // 5. 组合：所有维度取 OR，整体带括号，避免与外层的 status / tenant_id 条件串成错误的优先级
        Expression orExpression = deptExpression;
        for (Expression expression : new Expression[]{reporterExpression, assigneeExpression}) {
            if (expression == null) {
                continue;
            }
            orExpression = orExpression == null ? expression : new OrExpression(orExpression, expression);
        }
        if (orExpression instanceof OrExpression) {
            return new ParenthesedExpressionList(orExpression);
        }
        return orExpression;
    }

    // ========== 非 SQL 读路径的判定（详情缓存 / ES / 详情） ==========

    /**
     * 判断当前登录用户能否看到指定工单（与 SQL 条件同一口径）
     *
     * 使用场景：{@code TicketServiceImpl#getTicket} 走了 Redis 缓存（不经过 MyBatis 拦截器），
     * 以及 ES 搜索（走索引，不是 SQL）。
     *
     * @param ticket 工单
     * @return 是否可见；无登录用户（系统上下文）恒为 true
     */
    public boolean isVisible(TicketDO ticket) {
        if (ticket == null) {
            return false;
        }
        LoginUser loginUser = getDataPermissionLoginUser();
        // 系统上下文（无登录用户 / 非管理员）
        if (loginUser == null) {
            return true;
        }
        DeptDataPermissionRespDTO scope = getScope(loginUser);
        // 「全部」数据权限
        if (Boolean.TRUE.equals(scope.getAll())) {
            return true;
        }
        // 「我的」：我提交的 OR 我处理的；与 SQL 分支 buildUserColumnExpression 保持同一守卫：
        // 没有登录用户编号时不授予「我的」可见性
        Long userId = loginUser.getId();
        if (Boolean.TRUE.equals(scope.getSelf()) && userId != null
                && (Objects.equals(ticket.getReporterId(), userId)
                || Objects.equals(ticket.getAssigneeId(), userId))) {
            return true;
        }
        // 「我部门」：建单时快照的部门在可见部门树内（IN 条件不会命中 null，这里同样按不可见处理）
        return ticket.getReporterDeptId() != null && CollUtil.contains(scope.getDeptIds(), ticket.getReporterDeptId());
    }

    /**
     * 获得当前登录用户的数据范围
     *
     * @return 数据范围；无登录用户 / 非管理员用户类型返回 {@code null}（调用方按「不过滤」处理）
     */
    public DeptDataPermissionRespDTO getCurrentUserScope() {
        LoginUser loginUser = getDataPermissionLoginUser();
        return loginUser != null ? getScope(loginUser) : null;
    }

    /**
     * 获得参与数据权限过滤的登录用户
     *
     * 只有登录用户、且是管理员类型，才进行数据权限处理（与基座 DeptDataPermissionRule 一致）。
     *
     * @return 登录用户；不参与数据权限过滤时返回 {@code null}
     */
    private LoginUser getDataPermissionLoginUser() {
        LoginUser loginUser = SecurityFrameworkUtils.getLoginUser();
        if (loginUser == null) {
            return null;
        }
        if (ObjUtil.notEqual(loginUser.getUserType(), UserTypeEnum.ADMIN.getValue())) {
            return null;
        }
        return loginUser;
    }

    /**
     * 获得登录用户的数据范围（优先读 LoginUser 上下文缓存）
     *
     * @param loginUser 登录用户（管理员类型）
     * @return 数据范围
     */
    private DeptDataPermissionRespDTO getScope(LoginUser loginUser) {
        // 优先读 LoginUser 上下文：同一请求的多条 SQL（延迟关联的外层 + 内层、报表的 5 个聚合）只查一次权限
        DeptDataPermissionRespDTO scope = loginUser.getContext(CONTEXT_KEY, DeptDataPermissionRespDTO.class);
        if (scope != null) {
            return scope;
        }
        scope = permissionApi.getDeptDataPermission(loginUser.getId());
        if (scope == null) {
            // 与基座一致：权限 API 返回 null 说明系统状态异常，快速失败而不是静默放行全部数据
            log.error("[getScope][LoginUser({}) 获取数据权限为 null]", JsonUtils.toJsonString(loginUser));
            throw new NullPointerException(String.format("LoginUser(%d) 未返回数据权限", loginUser.getId()));
        }
        loginUser.setContext(CONTEXT_KEY, scope);
        return scope;
    }

    // ========== 条件构建 ==========

    /**
     * 构建「我部门」条件：{@code reporter_dept_id IN (...)}
     *
     * @param tableName  表名
     * @param tableAlias 别名（可空）
     * @param deptIds    可见部门编号
     * @return 条件；部门为空时返回 null（表示不从这个维度加条件）
     */
    private Expression buildDeptExpression(String tableName, Alias tableAlias, Set<Long> deptIds) {
        if (CollUtil.isEmpty(deptIds)) {
            return null;
        }
        return new InExpression(MyBatisUtils.buildColumn(tableName, tableAlias, REPORTER_DEPT_COLUMN),
                // Parenthesis 的目的，是提供 (1,2,3) 的 () 左右括号
                new ParenthesedExpressionList(new ExpressionList<LongValue>(
                        CollectionUtils.convertList(deptIds, LongValue::new))));
    }

    /**
     * 构建「我的」的单列条件：{@code {column} = 当前用户}
     *
     * @param tableName  表名
     * @param tableAlias 别名（可空）
     * @param columnName 列名（reporter_id / assignee_id）
     * @param self       是否可查看自己的数据
     * @return 条件；self 不为 true，或没有登录用户编号时返回 null
     */
    private EqualsTo buildUserColumnExpression(String tableName, Alias tableAlias, String columnName,
                                               Boolean self, Long userId) {
        if (!Boolean.TRUE.equals(self) || userId == null) {
            return null;
        }
        return new EqualsTo(MyBatisUtils.buildColumn(tableName, tableAlias, columnName), new LongValue(userId));
    }

}
