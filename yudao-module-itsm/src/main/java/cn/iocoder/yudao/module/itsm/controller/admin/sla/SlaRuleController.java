package cn.iocoder.yudao.module.itsm.controller.admin.sla;

import cn.iocoder.yudao.framework.common.pojo.CommonResult;
import cn.iocoder.yudao.framework.common.util.object.BeanUtils;
import cn.iocoder.yudao.module.itsm.controller.admin.sla.vo.SlaRuleRespVO;
import cn.iocoder.yudao.module.itsm.controller.admin.sla.vo.SlaRuleSaveReqVO;
import cn.iocoder.yudao.module.itsm.dal.dataobject.SlaRuleDO;
import cn.iocoder.yudao.module.itsm.service.sla.SlaService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.annotation.Resource;
import jakarta.validation.Valid;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

import static cn.iocoder.yudao.framework.common.pojo.CommonResult.success;

/**
 * 管理后台 - ITSM SLA 规则
 *
 * 权限口径与 TicketController / TicketTaskController 保持一致：查询用 {@code itsm:sla:query}，
 * 配置（增删改）用 {@code itsm:sla:update}。与前序任务相同，菜单/权限 SQL 由 Task 12 统一补齐。
 */
@Tag(name = "管理后台 - ITSM SLA 规则")
@RestController
@RequestMapping("/itsm/sla-rule")
@Validated
public class SlaRuleController {

    @Resource
    private SlaService slaService;

    @PostMapping("/create")
    @Operation(summary = "新增 SLA 规则")
    @PreAuthorize("@ss.hasPermission('itsm:sla:update')")
    public CommonResult<Long> createSlaRule(@Valid @RequestBody SlaRuleSaveReqVO createReqVO) {
        return success(slaService.createSlaRule(createReqVO));
    }

    @PutMapping("/update")
    @Operation(summary = "更新 SLA 规则")
    @PreAuthorize("@ss.hasPermission('itsm:sla:update')")
    public CommonResult<Boolean> updateSlaRule(@Valid @RequestBody SlaRuleSaveReqVO updateReqVO) {
        slaService.updateSlaRule(updateReqVO);
        return success(true);
    }

    @DeleteMapping("/delete")
    @Operation(summary = "删除 SLA 规则")
    @Parameter(name = "id", description = "规则编号", required = true, example = "1024")
    @PreAuthorize("@ss.hasPermission('itsm:sla:update')")
    public CommonResult<Boolean> deleteSlaRule(@RequestParam("id") Long id) {
        slaService.deleteSlaRule(id);
        return success(true);
    }

    @GetMapping("/get")
    @Operation(summary = "查询 SLA 规则")
    @Parameter(name = "id", description = "规则编号", required = true, example = "1024")
    @PreAuthorize("@ss.hasPermission('itsm:sla:query')")
    public CommonResult<SlaRuleRespVO> getSlaRule(@RequestParam("id") Long id) {
        SlaRuleDO rule = slaService.getSlaRule(id);
        return success(BeanUtils.toBean(rule, SlaRuleRespVO.class));
    }

    @GetMapping("/list")
    @Operation(summary = "查询 SLA 规则列表", description = "规则数量很少，不分页，直接返回全部")
    @PreAuthorize("@ss.hasPermission('itsm:sla:query')")
    public CommonResult<List<SlaRuleRespVO>> getSlaRuleList() {
        List<SlaRuleDO> list = slaService.getSlaRuleList();
        return success(BeanUtils.toBean(list, SlaRuleRespVO.class));
    }

}
