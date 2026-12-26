package cn.iocoder.yudao.module.itsm.service.search;

import cn.iocoder.yudao.framework.common.pojo.PageResult;
import cn.iocoder.yudao.module.itsm.controller.admin.ticket.vo.TicketSearchReqVO;
import cn.iocoder.yudao.module.itsm.dal.dataobject.TicketDO;

/**
 * ITSM 工单搜索 Service 接口
 *
 * 按 {@code gateway.itsm.search.mode} 选择实现（设计文档 §6.5）：
 * <ul>
 *     <li>{@code db}（默认）：{@link TicketSearchServiceDbImpl}，MySQL LIKE；</li>
 *     <li>{@code elasticsearch}：{@link TicketSearchServiceEsImpl}，Easy-ES 索引检索。</li>
 * </ul>
 */
public interface TicketSearchService {

    /**
     * 搜索工单（分页）
     *
     * @param req 搜索条件：keyword（标题 OR 内容模糊匹配）、status、priority、createTime 范围、分页参数
     * @return 工单分页
     */
    PageResult<TicketDO> search(TicketSearchReqVO req);

}
