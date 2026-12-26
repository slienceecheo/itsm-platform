package cn.iocoder.yudao.module.itsm.service.ticket;

import cn.hutool.core.collection.CollUtil;
import cn.hutool.core.util.StrUtil;
import cn.iocoder.yudao.framework.common.pojo.PageResult;
import cn.iocoder.yudao.framework.common.util.object.BeanUtils;
import cn.iocoder.yudao.framework.mybatis.core.query.LambdaQueryWrapperX;
import cn.iocoder.yudao.framework.tenant.core.util.TenantUtils;
import cn.iocoder.yudao.module.itsm.controller.admin.ticket.vo.TicketCreateReqVO;
import cn.iocoder.yudao.module.itsm.controller.admin.ticket.vo.TicketPageReqVO;
import cn.iocoder.yudao.module.itsm.dal.dataobject.TicketDO;
import cn.iocoder.yudao.module.itsm.dal.mysql.TicketMapper;
import cn.iocoder.yudao.module.itsm.enums.TicketStatusEnum;
import jakarta.annotation.Resource;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.validation.annotation.Validated;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.List;

import static cn.iocoder.yudao.framework.common.exception.util.ServiceExceptionUtil.exception;
import static cn.iocoder.yudao.module.itsm.enums.ErrorCodeConstants.TICKET_NOT_EXISTS;
import static cn.iocoder.yudao.module.itsm.enums.ErrorCodeConstants.TICKET_NO_EXCEED;
import static cn.iocoder.yudao.module.itsm.enums.ErrorCodeConstants.TICKET_STATUS_CHANGED;
import static cn.iocoder.yudao.module.itsm.enums.ErrorCodeConstants.TICKET_STATUS_INVALID;

/**
 * ITSM 工单 Service 实现类
 */
@Service
@Validated
@Slf4j
public class TicketServiceImpl implements TicketService {

    /**
     * 工单号前缀格式：T + yyyyMMdd
     */
    private static final DateTimeFormatter TICKET_NO_DATE_FORMATTER = DateTimeFormatter.ofPattern("yyyyMMdd");
    /**
     * 工单号序号位数
     */
    private static final int TICKET_NO_SEQ_LENGTH = 4;
    /**
     * 工单号序号上限（4 位数字）
     */
    private static final int TICKET_NO_SEQ_MAX = 9999;
    /**
     * SLA 状态：正常
     */
    private static final Integer SLA_STATUS_NORMAL = 0;

    @Resource
    private TicketMapper ticketMapper;

    @Resource
    private TicketFlowService ticketFlowService;

    @Override
    @Transactional(rollbackFor = Exception.class)
    public Long createTicket(Long reporterId, Long reporterDeptId, TicketCreateReqVO createReqVO) {
        // 1. 插入工单
        TicketDO ticket = BeanUtils.toBean(createReqVO, TicketDO.class);
        ticket.setTicketNo(generateTicketNo());
        ticket.setStatus(TicketStatusEnum.NEW.getStatus());
        ticket.setReporterId(reporterId);
        ticket.setReporterDeptId(reporterDeptId);
        ticket.setSlaStatus(SLA_STATUS_NORMAL);
        ticketMapper.insert(ticket);
        // 2. 启动 Flowable 流程实例，回写 processInstanceId（同一事务：发起失败则整单回滚）
        //    注意：启动时会同步触发 assign 节点的 TASK_CREATED，此时 processInstanceId 还没回写，
        //    TicketFlowListener 用流程实例的 businessKey（= 工单编号）兜底查工单并投影为「已分配」。
        String processInstanceId = ticketFlowService.startFlow(ticket);
        ticketMapper.updateById(new TicketDO().setId(ticket.getId()).setProcessInstanceId(processInstanceId));
        return ticket.getId();
    }

    @Override
    public PageResult<TicketDO> getTicketPage(TicketPageReqVO pageReqVO) {
        return ticketMapper.selectPage(pageReqVO, new LambdaQueryWrapperX<TicketDO>()
                .eqIfPresent(TicketDO::getStatus, pageReqVO.getStatus())
                .eqIfPresent(TicketDO::getPriority, pageReqVO.getPriority())
                // 关键词：标题 OR 内容，模糊匹配
                .and(StrUtil.isNotBlank(pageReqVO.getKeyword()), wrapper -> wrapper
                        .like(TicketDO::getTitle, pageReqVO.getKeyword())
                        .or()
                        .like(TicketDO::getContent, pageReqVO.getKeyword()))
                .betweenIfPresent(TicketDO::getCreateTime, pageReqVO.getCreateTime())
                .orderByDesc(TicketDO::getId));
    }

    @Override
    public TicketDO getTicket(Long id) {
        return ticketMapper.selectById(id);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void updateTicketStatus(Long id, TicketStatusEnum from, TicketStatusEnum to) {
        // 1. 校验参数
        if (from == to) {
            throw exception(TICKET_STATUS_INVALID);
        }
        // 2. 校验工单存在（CAS 更新影响 0 行时，需要区分「不存在」和「状态已变更」）
        if (ticketMapper.selectById(id) == null) {
            throw exception(TICKET_NOT_EXISTS);
        }
        // 3. CAS 条件更新：只有当前状态等于 from 时才更新为 to，防止并发改乱状态
        //    注意：这是「并发控制」，不是「幂等」——幂等由 Controller 的 @Idempotent 负责
        int updateCount = ticketMapper.updateStatus(id, from.getStatus(), to.getStatus());
        if (updateCount == 0) {
            throw exception(TICKET_STATUS_CHANGED);
        }
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void acceptTicket(Long ticketId, Long userId) {
        // 1. 校验工单存在（CAS 影响 0 行时，需要区分「不存在」和「状态不是已分配」）
        if (ticketMapper.selectById(ticketId) == null) {
            throw exception(TICKET_NOT_EXISTS);
        }
        // 2. CAS 条件更新：只有当前状态是「已分配」时才更新为「处理中」，并写入接单时间
        //    重复接单 / 并发接单时只有一次能成功，其余抛 TICKET_STATUS_CHANGED（设计文档 §6.3/§6.8.3）
        //    注意：userId 目前在 Task 4 只用于日志（审计字段按登录用户自动填充）；
        //    「只能是分派人接单」的权限校验在 Task 5 的接单接口里做（届时 assigneeId 才有值）
        log.debug("[acceptTicket][工单({}) 由用户({}) 接单]", ticketId, userId);
        LocalDateTime acceptedTime = LocalDateTime.now();
        int updateCount = ticketMapper.accept(ticketId, acceptedTime);
        if (updateCount == 0) {
            throw exception(TICKET_STATUS_CHANGED);
        }
    }

    /**
     * 生成工单号：T{yyyyMMdd}{4 位序号}
     *
     * 实现说明：取当日已有工单号的最大值 + 1（不依赖 Redis）。
     * 1. 查询时忽略租户：uk_ticket_no 是「工单号」单列唯一索引（设计 §5.1），跨租户也不能重号；
     * 2. 已知风险：并发创建时可能生成相同工单号，由 uk_ticket_no 唯一索引兜底（插入失败 → 事务回滚）；
     *    后续可改用 Redis INCR 或数据库序列表消除冲突。
     */
    private String generateTicketNo() {
        String prefix = "T" + LocalDate.now().format(TICKET_NO_DATE_FORMATTER);
        List<TicketDO> lastTickets = TenantUtils.executeIgnore(() -> ticketMapper.selectListLimitN(
                new LambdaQueryWrapperX<TicketDO>()
                        .likeRight(TicketDO::getTicketNo, prefix)
                        .orderByDesc(TicketDO::getTicketNo), 1));
        int seq = 1;
        TicketDO lastTicket = CollUtil.getFirst(lastTickets);
        if (lastTicket != null) {
            String lastSeq = StrUtil.subSuf(lastTicket.getTicketNo(), prefix.length());
            // 前缀相同但后缀不是纯数字时（脏数据），按 1 重新开始，避免 NumberFormatException
            if (StrUtil.isNumeric(lastSeq)) {
                seq = Integer.parseInt(lastSeq) + 1;
            }
        }
        if (seq > TICKET_NO_SEQ_MAX) {
            throw exception(TICKET_NO_EXCEED, prefix);
        }
        return prefix + StrUtil.padPre(String.valueOf(seq), TICKET_NO_SEQ_LENGTH, '0');
    }

}
