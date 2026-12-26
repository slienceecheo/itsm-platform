package cn.iocoder.yudao.module.itsm.service.ticket;

import cn.hutool.core.collection.CollUtil;
import cn.hutool.core.io.resource.ResourceUtil;
import cn.hutool.core.util.StrUtil;
import cn.iocoder.yudao.framework.common.biz.system.tenant.TenantCommonApi;
import cn.iocoder.yudao.framework.tenant.core.util.TenantUtils;
import cn.iocoder.yudao.module.bpm.controller.admin.definition.vo.model.BpmModelSaveReqVO;
import cn.iocoder.yudao.module.bpm.enums.definition.BpmModelFormTypeEnum;
import cn.iocoder.yudao.module.bpm.enums.definition.BpmModelTypeEnum;
import cn.iocoder.yudao.module.bpm.service.definition.BpmModelService;
import cn.iocoder.yudao.module.bpm.service.definition.BpmProcessDefinitionService;
import jakarta.annotation.Resource;
import lombok.extern.slf4j.Slf4j;
import org.flowable.engine.repository.ProcessDefinition;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Objects;

/**
 * ITSM 工单流程定义初始化器：应用启动时，为每个租户幂等部署 {@code bpmn/itsm_ticket_flow.bpmn20.xml}
 *
 * 为什么需要它？
 * 1. 芋道基座在 application.yaml 中关闭了 Flowable 的自动部署（{@code flowable.check-process-definitions: false}），
 *    且 {@code BpmProcessInstanceUpdateServiceImpl#createProcessInstance0} 要求流程定义在
 *    {@code bpm_process_definition_info} 中有拓展记录（{@code BpmModelService#deployModel} 会写入）；
 * 2. 所以生产环境的流程定义必须通过基座 BPM 的模型 API（createModel + deployModel）部署，不能只把 XML 放进 classpath；
 * 3. 启动时检查当前租户是否已有活跃的 {@code itsm_ticket_flow} 流程定义：有则跳过（幂等），无则部署。
 *
 * 失败处理：部署失败（例如 BPM 表尚未初始化、流程分类停用）只记录 warn，不阻断应用启动；
 * 下次启动会重试。测试环境不会触发（TicketFlowTest 自行部署，且本类在 @SpringBootTest 的 @Import 中未引入）。
 */
@Component
@Slf4j
public class TicketFlowDefinitionInitializer implements ApplicationRunner {

    /**
     * BPMN 资源路径（classpath）
     */
    public static final String BPMN_RESOURCE = "bpmn/itsm_ticket_flow.bpmn20.xml";
    /**
     * 流程定义名称（需与 BPMN 中 process 的 name 一致，否则基座校验不通过）
     */
    public static final String PROCESS_DEFINITION_NAME = "ITSM 工单标准流程";
    /**
     * 流程分类编码：仅用于模型展示；bpm_category 中没有该分类时基座不校验（只有停用的分类才拒绝部署）
     */
    public static final String PROCESS_DEFINITION_CATEGORY = "ITSM";
    /**
     * 部署时使用的用户编号：同时作为流程模型的管理员（deployModel 校验当前用户是模型管理员）
     */
    public static final Long DEPLOY_USER_ID = 1L;

    @Resource
    private BpmModelService bpmModelService;
    @Resource
    private BpmProcessDefinitionService bpmProcessDefinitionService;
    @Resource
    private TenantCommonApi tenantCommonApi;

    @Override
    public void run(ApplicationArguments args) {
        // 1. 获取全部租户；额外兜底平台租户 0（TenantContextHolder 为空时 FlowableUtils 使用 "0"）
        List<Long> tenantIds = CollUtil.defaultIfEmpty(tenantCommonApi.getTenantIdList(), List.of(TenantUtils.GLOBAL_TENANT_ID));
        // 2. 逐租户幂等部署
        for (Long tenantId : tenantIds) {
            if (tenantId == null) {
                continue;
            }
            try {
                TenantUtils.execute(tenantId, () -> deployIfAbsent(tenantId));
            } catch (Exception ex) {
                // 不阻断启动：例如 BPM 表尚未初始化时
                log.warn("[run][租户({}) 部署流程定义({}) 失败，跳过]", tenantId, TicketFlowService.PROCESS_DEFINITION_KEY, ex);
            }
        }
    }

    /**
     * 当前租户没有活跃的流程定义时，才创建模型并部署（幂等）
     *
     * @param tenantId 租户编号（仅用于日志）
     */
    protected void deployIfAbsent(Long tenantId) {
        ProcessDefinition active = bpmProcessDefinitionService
                .getActiveProcessDefinition(TicketFlowService.PROCESS_DEFINITION_KEY);
        if (active != null) {
            log.info("[deployIfAbsent][租户({}) 流程定义({}) 已存在，跳过部署]",
                    tenantId, TicketFlowService.PROCESS_DEFINITION_KEY);
            return;
        }
        String bpmnXml = ResourceUtil.readUtf8Str(BPMN_RESOURCE);
        if (StrUtil.isEmpty(bpmnXml)) {
            throw new IllegalStateException("BPMN 资源不存在：" + BPMN_RESOURCE);
        }
        // 模型已存在（例如上次创建成功但部署失败）：复用，不重复创建
        String modelId = findModelId();
        if (modelId == null) {
            BpmModelSaveReqVO reqVO = new BpmModelSaveReqVO();
            reqVO.setBpmnXml(bpmnXml);
            reqVO.setKey(TicketFlowService.PROCESS_DEFINITION_KEY);
            reqVO.setName(PROCESS_DEFINITION_NAME);
            reqVO.setCategory(PROCESS_DEFINITION_CATEGORY);
            reqVO.setType(BpmModelTypeEnum.BPMN.getType());
            reqVO.setFormType(BpmModelFormTypeEnum.CUSTOM.getType());
            reqVO.setFormCustomCreatePath("/itsm/ticket/create");
            reqVO.setFormCustomViewPath("/itsm/ticket/detail");
            reqVO.setVisible(true);
            reqVO.setManagerUserIds(List.of(DEPLOY_USER_ID));
            modelId = bpmModelService.createModel(reqVO);
        }
        bpmModelService.deployModel(DEPLOY_USER_ID, modelId);
        log.info("[deployIfAbsent][租户({}) 流程定义({}) 部署成功，modelId={}]",
                tenantId, TicketFlowService.PROCESS_DEFINITION_KEY, modelId);
    }

    /**
     * 查找当前租户已存在的流程模型编号（按 key 精确匹配）
     *
     * @return 模型编号；不存在时返回 null
     */
    private String findModelId() {
        return bpmModelService.getModelList(null).stream()
                .filter(model -> Objects.equals(TicketFlowService.PROCESS_DEFINITION_KEY, model.getKey()))
                .map(org.flowable.engine.repository.Model::getId)
                .findFirst().orElse(null);
    }

}
