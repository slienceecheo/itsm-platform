package cn.iocoder.yudao.module.itsm.service.search;

import cn.hutool.core.util.StrUtil;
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
 *     <li>排序：createTime desc。</li>
 * </ul>
 */
public final class TicketEsQueryBuilder {

    /**
     * 全文检索字段
     */
    private static final String[] KEYWORD_FIELDS = {"title", "content"};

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
        // 4. 排序：创建时间倒序（与 db 实现 order by id desc 的效果一致）
        wrapper.orderByDesc(TicketEsDO::getCreateTime);
        return wrapper;
    }

}
