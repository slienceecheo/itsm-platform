package cn.iocoder.yudao.module.itsm.service.ticket;

import cn.iocoder.yudao.framework.tenant.core.context.TenantContextHolder;
import cn.iocoder.yudao.module.bpm.api.task.BpmProcessInstanceApi;
import cn.iocoder.yudao.module.bpm.api.task.dto.BpmProcessInstanceCreateReqDTO;
import cn.iocoder.yudao.module.itsm.dal.dataobject.TicketDO;
import jakarta.annotation.Resource;
import org.springframework.stereotype.Service;
import org.springframework.validation.annotation.Validated;

import java.util.HashMap;
import java.util.Map;

/**
 * ITSM 工单流程 Service 实现类
 *
 * 只负责「发起流程实例」；工单状态由 Flowable 事件监听器投影回写（Task 4）。
 */
@Service
@Validated
public class TicketFlowServiceImpl implements TicketFlowService {

    @Resource
    private BpmProcessInstanceApi bpmProcessInstanceApi;

    @Override
    public String startFlow(TicketDO ticket) {
        // 1. 组装流程变量：与设计文档 §6.2 一致
        Map<String, Object> variables = new HashMap<>();
        variables.put(VARIABLE_TICKET_ID, ticket.getId());
        variables.put(VARIABLE_PRIORITY, ticket.getPriority());
        variables.put(VARIABLE_CATEGORY_ID, ticket.getCategoryId());
        // 租户编号：DO 上的 tenantId 由 MyBatis-Plus 租户拦截器自动填充，插入后的内存对象上可能仍为 null，用上下文兜底
        Long tenantId = ticket.getTenantId() != null ? ticket.getTenantId() : TenantContextHolder.getTenantId();
        variables.put(VARIABLE_TENANT_ID, tenantId);

        // 2. 发起流程实例：businessKey 使用工单编号，便于反查；发起人 = 提交人
        return bpmProcessInstanceApi.createProcessInstance(ticket.getReporterId(),
                new BpmProcessInstanceCreateReqDTO()
                        .setProcessDefinitionKey(PROCESS_DEFINITION_KEY)
                        .setBusinessKey(String.valueOf(ticket.getId()))
                        .setVariables(variables));
    }

}

