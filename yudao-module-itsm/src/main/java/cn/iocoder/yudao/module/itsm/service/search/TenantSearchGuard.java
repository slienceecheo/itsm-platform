package cn.iocoder.yudao.module.itsm.service.search;

import cn.iocoder.yudao.framework.tenant.core.context.TenantContextHolder;

/**
 * ES 侧租户校验（补 Task 7 评审 Important 项）
 *
 * 背景：db 搜索走 MyBatis-Plus 租户拦截器——{@code TenantContextHolder} 没有租户编号时
 * {@code TenantDatabaseInterceptor#getTenantId()} 会抛 {@code NullPointerException}（fail fast），
 * 绝不会查全租户。但 ES 没有这层拦截器：若 {@link TicketEsQueryBuilder#build} 在
 * {@code tenantId == null} 时不加租户过滤，搜索会**静默返回所有租户的工单**（跨租户数据泄露）。
 *
 * 这里把 ES 路径对齐为与 db 一致：没有租户编号（或处于忽略租户的上下文）时直接抛
 * {@link IllegalStateException}，而不是放行。
 *
 * 为什么连 {@code TenantContextHolder.isIgnore()} 也拒绝：db 路径的「忽略租户」由
 * {@code TenantDatabaseInterceptor#ignoreTable} 放开，是后台/定时任务的显式行为；
 * ES 搜索是面向用户的读接口（Controller 一定带租户上下文），不存在「合法地跨租户搜索」的场景。
 */
final class TenantSearchGuard {

    private TenantSearchGuard() {
    }

    /**
     * 校验当前上下文存在租户编号且未忽略租户
     *
     * @return 当前租户编号
     * @throws IllegalStateException 没有租户编号或忽略租户时
     */
    static Long requireTenantId() {
        Long tenantId = TenantContextHolder.getTenantId();
        if (tenantId == null) {
            throw new IllegalStateException(
                    "ES 搜索缺少租户上下文（TenantContextHolder.tenantId 为空），拒绝跨租户查询；"
                            + "请确认请求经过租户过滤器 / 调用方已设置租户编号");
        }
        if (TenantContextHolder.isIgnore()) {
            throw new IllegalStateException(
                    "ES 搜索不允许在忽略租户（TenantContextHolder.ignore=true）的上下文中执行，拒绝跨租户查询");
        }
        return tenantId;
    }

}
