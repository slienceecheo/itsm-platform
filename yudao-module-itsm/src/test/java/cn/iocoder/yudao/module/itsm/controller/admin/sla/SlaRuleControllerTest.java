package cn.iocoder.yudao.module.itsm.controller.admin.sla;

import cn.iocoder.yudao.framework.common.pojo.CommonResult;
import cn.iocoder.yudao.framework.test.core.ut.BaseMockitoUnitTest;
import cn.iocoder.yudao.module.itsm.controller.admin.sla.vo.SlaRuleRespVO;
import cn.iocoder.yudao.module.itsm.controller.admin.sla.vo.SlaRuleSaveReqVO;
import cn.iocoder.yudao.module.itsm.dal.dataobject.SlaRuleDO;
import cn.iocoder.yudao.module.itsm.service.sla.SlaService;
import org.junit.jupiter.api.Test;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestMapping;

import java.lang.reflect.Method;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * {@link SlaRuleController} 的单元测试类：只测接口约定（URL / 权限 / VO 转换）与委托
 */
public class SlaRuleControllerTest extends BaseMockitoUnitTest {

    @InjectMocks
    private SlaRuleController slaRuleController;

    @Mock
    private SlaService slaService;

    @Test
    public void testRequestMapping() {
        assertEquals("/itsm/sla-rule", SlaRuleController.class.getAnnotation(RequestMapping.class).value()[0]);
    }

    @Test
    public void testCreateSlaRule_contract() throws NoSuchMethodException {
        Method method = SlaRuleController.class.getMethod("createSlaRule", SlaRuleSaveReqVO.class);
        assertEquals("/create", method.getAnnotation(PostMapping.class).value()[0]);
        assertEquals("@ss.hasPermission('itsm:sla:update')", method.getAnnotation(PreAuthorize.class).value());
    }

    @Test
    public void testUpdateSlaRule_contract() throws NoSuchMethodException {
        Method method = SlaRuleController.class.getMethod("updateSlaRule", SlaRuleSaveReqVO.class);
        assertEquals("/update", method.getAnnotation(PutMapping.class).value()[0]);
        assertEquals("@ss.hasPermission('itsm:sla:update')", method.getAnnotation(PreAuthorize.class).value());
    }

    @Test
    public void testDeleteSlaRule_contract() throws NoSuchMethodException {
        Method method = SlaRuleController.class.getMethod("deleteSlaRule", Long.class);
        assertEquals("/delete", method.getAnnotation(DeleteMapping.class).value()[0]);
        assertEquals("@ss.hasPermission('itsm:sla:update')", method.getAnnotation(PreAuthorize.class).value());
    }

    @Test
    public void testGetSlaRule_contract() throws NoSuchMethodException {
        Method method = SlaRuleController.class.getMethod("getSlaRule", Long.class);
        assertEquals("/get", method.getAnnotation(GetMapping.class).value()[0]);
        assertEquals("@ss.hasPermission('itsm:sla:query')", method.getAnnotation(PreAuthorize.class).value());
    }

    @Test
    public void testGetSlaRuleList_contract() throws NoSuchMethodException {
        Method method = SlaRuleController.class.getMethod("getSlaRuleList");
        assertEquals("/list", method.getAnnotation(GetMapping.class).value()[0]);
        assertEquals("@ss.hasPermission('itsm:sla:query')", method.getAnnotation(PreAuthorize.class).value());
    }

    @Test
    public void testCreateSlaRule_success() {
        SlaRuleSaveReqVO reqVO = new SlaRuleSaveReqVO().setCategoryId(10L).setPriority(3)
                .setDurationMinutes(240).setWarnMinutesBefore(30);
        when(slaService.createSlaRule(reqVO)).thenReturn(5L);

        CommonResult<Long> result = slaRuleController.createSlaRule(reqVO);

        assertEquals(0, result.getCode());
        assertEquals(5L, result.getData());
        verify(slaService).createSlaRule(eq(reqVO));
    }

    @Test
    public void testUpdateSlaRule_success() {
        SlaRuleSaveReqVO reqVO = new SlaRuleSaveReqVO().setId(5L).setCategoryId(10L).setPriority(3)
                .setDurationMinutes(120).setWarnMinutesBefore(15);
        CommonResult<Boolean> result = slaRuleController.updateSlaRule(reqVO);
        assertEquals(true, result.getData());
        verify(slaService).updateSlaRule(reqVO);
    }

    @Test
    public void testDeleteSlaRule_success() {
        CommonResult<Boolean> result = slaRuleController.deleteSlaRule(5L);
        assertEquals(true, result.getData());
        verify(slaService).deleteSlaRule(5L);
    }

    @Test
    public void testGetSlaRule_success() {
        SlaRuleDO rule = new SlaRuleDO().setId(5L).setCategoryId(10L).setPriority(3)
                .setDurationMinutes(240).setWarnMinutesBefore(30);
        when(slaService.getSlaRule(5L)).thenReturn(rule);

        CommonResult<SlaRuleRespVO> result = slaRuleController.getSlaRule(5L);

        assertEquals(5L, result.getData().getId());
        assertEquals(10L, result.getData().getCategoryId());
        assertEquals(3, result.getData().getPriority());
        assertEquals(240, result.getData().getDurationMinutes());
        assertEquals(30, result.getData().getWarnMinutesBefore());
    }

    @Test
    public void testGetSlaRule_notExists() {
        when(slaService.getSlaRule(5L)).thenReturn(null);
        CommonResult<SlaRuleRespVO> result = slaRuleController.getSlaRule(5L);
        assertEquals(0, result.getCode());
        assertNull(result.getData());
    }

    @Test
    public void testGetSlaRuleList_success() {
        SlaRuleDO rule1 = new SlaRuleDO().setId(5L).setCategoryId(10L).setPriority(3)
                .setDurationMinutes(240).setWarnMinutesBefore(30);
        SlaRuleDO rule2 = new SlaRuleDO().setId(6L).setCategoryId(10L).setPriority(1)
                .setDurationMinutes(480).setWarnMinutesBefore(60);
        when(slaService.getSlaRuleList()).thenReturn(List.of(rule1, rule2));

        CommonResult<List<SlaRuleRespVO>> result = slaRuleController.getSlaRuleList();

        assertEquals(2, result.getData().size());
        assertEquals(5L, result.getData().get(0).getId());
        assertEquals(6L, result.getData().get(1).getId());
    }

}
