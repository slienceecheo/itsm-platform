package cn.iocoder.yudao.module.itsm.dal.mysql;

import cn.iocoder.yudao.framework.test.core.ut.BaseDbUnitTest;
import cn.iocoder.yudao.module.itsm.dal.dataobject.SlaRuleDO;
import cn.iocoder.yudao.module.itsm.enums.TicketPriorityEnum;
import jakarta.annotation.Resource;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

/**
 * {@link SlaRuleMapper} 的单元测试类
 */
public class SlaRuleMapperTest extends BaseDbUnitTest {

    @Resource
    private SlaRuleMapper slaRuleMapper;

    @Test
    public void testInsertAndSelectByCategoryIdAndPriority() {
        SlaRuleDO rule = buildRule(10L, TicketPriorityEnum.HIGH.getPriority());
        slaRuleMapper.insert(rule);
        assertNotNull(rule.getId());

        SlaRuleDO result = slaRuleMapper.selectByCategoryIdAndPriority(10L, TicketPriorityEnum.HIGH.getPriority());
        assertNotNull(result);
        assertEquals(rule.getId(), result.getId());
        assertEquals(240, result.getDurationMinutes());
        assertEquals(30, result.getWarnMinutesBefore());
        // 不匹配的组合返回 null
        assertNull(slaRuleMapper.selectByCategoryIdAndPriority(10L, TicketPriorityEnum.LOW.getPriority()));
        assertNull(slaRuleMapper.selectByCategoryIdAndPriority(99L, TicketPriorityEnum.HIGH.getPriority()));
    }

    @Test
    public void testSelectByCategoryIdAndPriorityExcludeId() {
        SlaRuleDO rule = buildRule(10L, TicketPriorityEnum.HIGH.getPriority());
        slaRuleMapper.insert(rule);
        // 排除自身 → 不冲突
        assertNull(slaRuleMapper.selectByCategoryIdAndPriorityExcludeId(rule.getId(), 10L,
                TicketPriorityEnum.HIGH.getPriority()));
        // 不排除（排除一个不存在的 id）→ 查到冲突
        SlaRuleDO conflict = slaRuleMapper.selectByCategoryIdAndPriorityExcludeId(999L, 10L,
                TicketPriorityEnum.HIGH.getPriority());
        assertNotNull(conflict);
        assertEquals(rule.getId(), conflict.getId());
    }

    @Test
    public void testSelectListOrderById() {
        SlaRuleDO rule1 = buildRule(10L, TicketPriorityEnum.HIGH.getPriority());
        SlaRuleDO rule2 = buildRule(10L, TicketPriorityEnum.LOW.getPriority());
        slaRuleMapper.insert(rule1);
        slaRuleMapper.insert(rule2);
        var list = slaRuleMapper.selectListOrderById();
        assertEquals(2, list.size());
        assertEquals(rule1.getId(), list.get(0).getId());
        assertEquals(rule2.getId(), list.get(1).getId());
    }

    private static SlaRuleDO buildRule(Long categoryId, Integer priority) {
        SlaRuleDO rule = new SlaRuleDO().setCategoryId(categoryId).setPriority(priority)
                .setDurationMinutes(240).setWarnMinutesBefore(30);
        rule.setTenantId(1L);
        return rule;
    }

}
