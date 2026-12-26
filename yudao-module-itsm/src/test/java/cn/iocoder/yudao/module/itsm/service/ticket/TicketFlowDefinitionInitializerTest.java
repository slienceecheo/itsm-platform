package cn.iocoder.yudao.module.itsm.service.ticket;

import cn.iocoder.yudao.framework.common.biz.system.tenant.TenantCommonApi;
import cn.iocoder.yudao.framework.tenant.core.context.TenantContextHolder;
import cn.iocoder.yudao.framework.test.core.ut.BaseMockitoUnitTest;
import cn.iocoder.yudao.module.bpm.controller.admin.definition.vo.model.BpmModelSaveReqVO;
import cn.iocoder.yudao.module.bpm.service.definition.BpmModelService;
import cn.iocoder.yudao.module.bpm.service.definition.BpmProcessDefinitionService;
import org.flowable.engine.repository.Model;
import org.flowable.engine.repository.ProcessDefinition;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * {@link TicketFlowDefinitionInitializer} 的单元测试
 */
public class TicketFlowDefinitionInitializerTest extends BaseMockitoUnitTest {

    @InjectMocks
    private TicketFlowDefinitionInitializer initializer;

    @Mock
    private BpmModelService bpmModelService;
    @Mock
    private BpmProcessDefinitionService bpmProcessDefinitionService;
    @Mock
    private TenantCommonApi tenantCommonApi;

    @AfterEach
    public void tearDown() {
        TenantContextHolder.clear();
    }

    @Test
    public void testRun_deployForEachTenant() {
        // 准备参数：两个租户都没有流程定义
        when(tenantCommonApi.getTenantIdList()).thenReturn(List.of(1L, 2L));
        when(bpmProcessDefinitionService.getActiveProcessDefinition(eq(TicketFlowService.PROCESS_DEFINITION_KEY)))
                .thenReturn(null);
        when(bpmModelService.getModelList(null)).thenReturn(List.of());
        when(bpmModelService.createModel(any())).thenReturn("model-1");

        // 调用
        initializer.run(null);

        // 断言：两个租户各创建 + 部署一次
        verify(bpmModelService, org.mockito.Mockito.times(2)).createModel(any());
        verify(bpmModelService, org.mockito.Mockito.times(2)).deployModel(1L, "model-1");
        // 断言：模型参数（key / name / BPMN XML）
        ArgumentCaptor<BpmModelSaveReqVO> captor = ArgumentCaptor.forClass(BpmModelSaveReqVO.class);
        verify(bpmModelService, org.mockito.Mockito.times(2)).createModel(captor.capture());
        BpmModelSaveReqVO reqVO = captor.getAllValues().get(0);
        assertEquals(TicketFlowService.PROCESS_DEFINITION_KEY, reqVO.getKey());
        assertEquals(TicketFlowDefinitionInitializer.PROCESS_DEFINITION_NAME, reqVO.getName());
        assertEquals(List.of(1L), reqVO.getManagerUserIds());
        org.junit.jupiter.api.Assertions.assertTrue(reqVO.getBpmnXml().contains("itsm_ticket_flow"));
    }

    @Test
    public void testRun_alreadyDeployedSkip() {
        // 准备参数：租户 1 已有活跃流程定义
        when(tenantCommonApi.getTenantIdList()).thenReturn(List.of(1L));
        when(bpmProcessDefinitionService.getActiveProcessDefinition(eq(TicketFlowService.PROCESS_DEFINITION_KEY)))
                .thenReturn(mock(ProcessDefinition.class));

        // 调用
        initializer.run(null);

        // 断言：跳过部署
        verify(bpmModelService, never()).createModel(any());
        verify(bpmModelService, never()).deployModel(any(), anyString());
    }

    @Test
    public void testRun_deployFailedNotBlockStartup() {
        // 准备参数：部署异常（例如 BPM 表未初始化）
        when(tenantCommonApi.getTenantIdList()).thenReturn(List.of(1L));
        when(bpmProcessDefinitionService.getActiveProcessDefinition(anyString())).thenThrow(new RuntimeException("表不存在"));

        // 调用：不抛异常
        initializer.run(null);

        // 断言：没有创建模型
        verify(bpmModelService, never()).createModel(any());
    }

    @Test
    public void testRun_modelExists_reuseAndDeploy() {
        // 准备参数：模型已存在（上次部署失败），流程定义仍不存在
        when(tenantCommonApi.getTenantIdList()).thenReturn(List.of(1L));
        when(bpmProcessDefinitionService.getActiveProcessDefinition(eq(TicketFlowService.PROCESS_DEFINITION_KEY)))
                .thenReturn(null);
        Model model = mock(Model.class);
        when(model.getKey()).thenReturn(TicketFlowService.PROCESS_DEFINITION_KEY);
        when(model.getId()).thenReturn("model-exists");
        when(bpmModelService.getModelList(null)).thenReturn(List.of(model));

        // 调用
        initializer.run(null);

        // 断言：不重复创建模型，直接部署已有模型
        verify(bpmModelService, never()).createModel(any());
        verify(bpmModelService).deployModel(1L, "model-exists");
    }

    @Test
    public void testRun_noTenants_fallbackGlobalTenant() {
        // 准备参数：没有任何租户时兜底平台租户 0
        when(tenantCommonApi.getTenantIdList()).thenReturn(List.of());
        when(bpmProcessDefinitionService.getActiveProcessDefinition(anyString())).thenReturn(null);
        when(bpmModelService.getModelList(null)).thenReturn(List.of());
        when(bpmModelService.createModel(any())).thenReturn("model-1");

        // 调用
        initializer.run(null);

        // 断言：仍会尝试部署一次
        verify(bpmModelService).deployModel(1L, "model-1");
    }

}
