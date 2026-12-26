package cn.iocoder.yudao.module.itsm.convert.ticket;

import cn.iocoder.yudao.framework.common.pojo.PageResult;
import cn.iocoder.yudao.module.itsm.controller.admin.ticket.vo.TicketCreateReqVO;
import cn.iocoder.yudao.module.itsm.controller.admin.ticket.vo.TicketRespVO;
import cn.iocoder.yudao.module.itsm.dal.dataobject.TicketDO;
import org.mapstruct.Mapper;
import org.mapstruct.ReportingPolicy;
import org.mapstruct.factory.Mappers;

import java.util.List;

/**
 * ITSM 工单 Convert
 */
@Mapper(unmappedTargetPolicy = ReportingPolicy.IGNORE)
public interface TicketConvert {

    TicketConvert INSTANCE = Mappers.getMapper(TicketConvert.class);

    TicketDO convert(TicketCreateReqVO bean);

    TicketRespVO convert(TicketDO bean);

    List<TicketRespVO> convertList(List<TicketDO> list);

    PageResult<TicketRespVO> convertPage(PageResult<TicketDO> page);

}
