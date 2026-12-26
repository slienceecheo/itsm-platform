package cn.iocoder.yudao.module.itsm.service.search;

import cn.iocoder.yudao.framework.common.pojo.PageResult;
import cn.iocoder.yudao.framework.common.util.object.BeanUtils;
import cn.iocoder.yudao.module.itsm.controller.admin.ticket.vo.TicketSearchReqVO;
import cn.iocoder.yudao.module.itsm.dal.dataobject.TicketDO;
import cn.iocoder.yudao.module.itsm.dal.es.TicketEsDO;
import cn.iocoder.yudao.module.itsm.dal.es.TicketEsMapper;
import jakarta.annotation.Resource;
import lombok.extern.slf4j.Slf4j;
import org.dromara.easyes.core.biz.EsPageInfo;
import org.dromara.easyes.core.conditions.select.LambdaEsQueryWrapper;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;

import java.util.List;

import static cn.iocoder.yudao.module.itsm.enums.TicketSearchModeEnum.MODE_ELASTICSEARCH;
import static cn.iocoder.yudao.module.itsm.enums.TicketSearchModeEnum.PROPERTY_SEARCH_MODE;

/**
 * ITSM 工单搜索 Service - Elasticsearch 实现
 *
 * 仅在 {@code gateway.itsm.search.mode=elasticsearch} 时装配（设计文档 §4.2 / §6.5）。
 * 使用基座 {@code yudao-spring-boot-starter-elasticsearch} 的 Easy-ES：
 * {@link TicketEsMapper} 由 {@code @EsMapperScan("${yudao.info.base-package}.module.*.dal.es")} 注册。
 *
 * 启动 fail fast：ES 不可用时**不允许静默降级到 db**（设计文档 §6.5）。
 * 失败检测放在 {@link TicketSearchModeValidator} 的启动校验里，而不是本类构造器——
 * 这样本类可以在没有 ES 的单测里正常实例化（只测查询条件构建与分页转换）。
 */
@Service
@ConditionalOnProperty(name = PROPERTY_SEARCH_MODE, havingValue = MODE_ELASTICSEARCH)
@Slf4j
public class TicketSearchServiceEsImpl implements TicketSearchService {

    /**
     * 单页上限：与 PageParam 的 @Max(200) 对齐，避免越过 ES index.max_result_window
     */
    private static final int MAX_PAGE_SIZE = 200;

    /**
     * 默认每页条数：与 PageParam.PAGE_SIZE 一致
     */
    private static final int DEFAULT_PAGE_SIZE = 10;

    @Resource
    private TicketEsMapper ticketEsMapper;

    @Override
    public PageResult<TicketDO> search(TicketSearchReqVO req) {
        // 0. 租户校验：ES 没有基座租户拦截器，必须显式拒绝「无租户 / 忽略租户」的查询（与 db 路径 fail fast 对齐）
        Long tenantId = TenantSearchGuard.requireTenantId();
        // 1. 构建查询条件（ES 没有基座的租户拦截器，租户条件在 Builder 里手动加）
        LambdaEsQueryWrapper<TicketEsDO> wrapper = TicketEsQueryBuilder.build(req, tenantId);
        // 2. 分页查询（Easy-ES 页码从 1 开始，与 PageParam 一致）
        Integer pageNo = req.getPageNo() != null && req.getPageNo() >= 1 ? req.getPageNo() : 1;
        Integer pageSize = req.getPageSize() != null && req.getPageSize() > 0
                ? Math.min(req.getPageSize(), MAX_PAGE_SIZE) : DEFAULT_PAGE_SIZE;
        EsPageInfo<TicketEsDO> page = ticketEsMapper.pageQuery(wrapper, pageNo, pageSize);
        if (page == null) {
            return PageResult.empty();
        }
        // 3. 转回 TicketDO（PageResult<TicketDO> 是 TicketSearchService 的统一接口约定）
        List<TicketDO> list = BeanUtils.toBean(page.getList(), TicketDO.class);
        return new PageResult<>(list, page.getTotal());
    }

    /**
     * 探测 ES 是否可达（供 {@link TicketSearchModeValidator} 启动校验调用）
     *
     * 说明：用 existsIndex 走一次真实请求——ES 连不上时 Easy-ES 会抛异常，这里视为不可达。
     * 索引不存在也算 ES 可达（返回 false 但不抛异常即可）。
     *
     * @return true 表示 ES 可达
     */
    public boolean ping() {
        try {
            Boolean exists = ticketEsMapper.existsIndex("itsm_ticket");
            return exists != null;
        } catch (Exception e) {
            log.error("[ping][gateway.itsm.search.mode=elasticsearch 但连接 ES 失败]", e);
            return false;
        }
    }

}
