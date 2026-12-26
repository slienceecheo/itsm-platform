package cn.iocoder.yudao.module.itsm.service.search;

import cn.hutool.core.util.StrUtil;
import cn.iocoder.yudao.framework.common.pojo.PageResult;
import cn.iocoder.yudao.framework.datapermission.core.annotation.DataPermission;
import cn.iocoder.yudao.framework.mybatis.core.query.LambdaQueryWrapperX;
import cn.iocoder.yudao.module.itsm.controller.admin.ticket.vo.TicketSearchReqVO;
import cn.iocoder.yudao.module.itsm.dal.dataobject.TicketDO;
import cn.iocoder.yudao.module.itsm.dal.mysql.TicketMapper;
import jakarta.annotation.Resource;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;

import static cn.iocoder.yudao.module.itsm.enums.TicketSearchModeEnum.MODE_DB;
import static cn.iocoder.yudao.module.itsm.enums.TicketSearchModeEnum.PROPERTY_SEARCH_MODE;

/**
 * ITSM 工单搜索 Service - db 实现（默认）
 *
 * 口径与设计文档 §4.2 一致：MySQL `title LIKE %kw% OR content LIKE %kw%` + 条件过滤。
 * 不依赖任何 ES 容器，默认 `gateway.itsm.search.mode` 未配置或为 `db` 时生效。
 *
 * 注意：keyword 的 OR 条件必须用 `and(w -> ...)` 包成嵌套条件——
 * 未嵌套的 `like(title).or().like(content)` 在有 status/priority 过滤时会把 WHERE 优先级打乱
 * （变成 `status = ? AND title LIKE ? OR content LIKE ?`，content 命中即可绕过 status 过滤）。
 */
@Service
@ConditionalOnProperty(name = PROPERTY_SEARCH_MODE, havingValue = MODE_DB, matchIfMissing = true)
public class TicketSearchServiceDbImpl implements TicketSearchService {

    @Resource
    private TicketMapper ticketMapper;

    @Override
    @DataPermission
    public PageResult<TicketDO> search(TicketSearchReqVO req) {
        return ticketMapper.selectPage(req, new LambdaQueryWrapperX<TicketDO>()
                .eqIfPresent(TicketDO::getStatus, req.getStatus())
                .eqIfPresent(TicketDO::getPriority, req.getPriority())
                // 关键词：标题 OR 内容，模糊匹配（嵌套条件，保证与 status/priority 是 AND 关系）
                .and(StrUtil.isNotBlank(req.getKeyword()), wrapper -> wrapper
                        .like(TicketDO::getTitle, req.getKeyword())
                        .or()
                        .like(TicketDO::getContent, req.getKeyword()))
                .betweenIfPresent(TicketDO::getCreateTime, req.getCreateTime())
                .orderByDesc(TicketDO::getId));
    }

}
