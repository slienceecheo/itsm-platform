package cn.iocoder.yudao.module.itsm.service.search;

import cn.iocoder.yudao.framework.common.biz.system.permission.dto.DeptDataPermissionRespDTO;
import cn.iocoder.yudao.framework.common.pojo.PageResult;
import cn.iocoder.yudao.framework.common.util.object.BeanUtils;
import cn.iocoder.yudao.framework.datapermission.core.annotation.DataPermission;
import cn.iocoder.yudao.framework.security.core.LoginUser;
import cn.iocoder.yudao.framework.security.core.util.SecurityFrameworkUtils;
import cn.iocoder.yudao.module.itsm.controller.admin.ticket.vo.TicketSearchReqVO;
import cn.iocoder.yudao.module.itsm.dal.dataobject.TicketDO;
import cn.iocoder.yudao.module.itsm.dal.es.TicketEsDO;
import cn.iocoder.yudao.module.itsm.dal.es.TicketEsMapper;
import cn.iocoder.yudao.module.itsm.framework.datapermission.ItsmTicketDataPermissionRule;
import jakarta.annotation.Resource;
import lombok.extern.slf4j.Slf4j;
import org.dromara.easyes.core.biz.EsPageInfo;
import org.dromara.easyes.core.conditions.select.LambdaEsQueryWrapper;
import org.springframework.beans.factory.ObjectProvider;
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

    /**
     * 工单数据权限规则（软依赖：单测切片可能没有装配）
     */
    @Resource
    private ObjectProvider<ItsmTicketDataPermissionRule> dataPermissionRuleProvider;

    @Override
    @DataPermission(enable = false) // ES 查询不走 MyBatis 拦截器；数据范围在 TicketEsQueryBuilder 里显式按 ItsmTicketDataPermissionRule 拼进 DSL
    public PageResult<TicketDO> search(TicketSearchReqVO req) {
        // 0. 租户校验：ES 没有基座租户拦截器，必须显式拒绝「无租户 / 忽略租户」的查询（与 db 路径 fail fast 对齐）
        Long tenantId = TenantSearchGuard.requireTenantId();
        // 1. 构建查询条件（ES 没有基座的租户拦截器，租户条件在 Builder 里手动加；
        //    数据权限同理：ES 不走 MyBatis DataPermissionInterceptor，必须按当前用户的数据范围显式拼进 DSL）
        ItsmTicketDataPermissionRule rule = dataPermissionRuleProvider != null
                ? dataPermissionRuleProvider.getIfAvailable() : null;
        DeptDataPermissionRespDTO scope = rule != null ? rule.getCurrentUserScope() : null;
        LoginUser loginUser = SecurityFrameworkUtils.getLoginUser();
        Long userId = loginUser != null ? loginUser.getId() : null;
        LambdaEsQueryWrapper<TicketEsDO> wrapper = TicketEsQueryBuilder.build(req, tenantId, scope, userId);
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
