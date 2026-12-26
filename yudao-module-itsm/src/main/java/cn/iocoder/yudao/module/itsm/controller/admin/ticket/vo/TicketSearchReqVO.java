package cn.iocoder.yudao.module.itsm.controller.admin.ticket.vo;

import io.swagger.v3.oas.annotations.media.Schema;

/**
 * 管理后台 - 工单搜索 Request VO
 *
 * 搜索与分页共用同一套查询形状（keyword / status / priority / createTime 范围），
 * 因此直接继承 {@link TicketPageReqVO}，避免两处字段漂移；
 * 单独一个类型是为了让 `GET /itsm/ticket/search` 的接口契约（可切换 db / elasticsearch 实现）
 * 与普通分页 `/itsm/ticket/page` 在文档与签名上区分开。
 */
@Schema(description = "管理后台 - 工单搜索 Request VO")
public class TicketSearchReqVO extends TicketPageReqVO {
}
