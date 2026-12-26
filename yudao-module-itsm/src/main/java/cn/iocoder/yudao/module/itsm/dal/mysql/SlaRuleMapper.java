package cn.iocoder.yudao.module.itsm.dal.mysql;

import cn.iocoder.yudao.framework.mybatis.core.mapper.BaseMapperX;
import cn.iocoder.yudao.module.itsm.dal.dataobject.SlaRuleDO;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import org.apache.ibatis.annotations.Mapper;

import java.util.List;

/**
 * ITSM SLA 规则 Mapper
 */
@Mapper
public interface SlaRuleMapper extends BaseMapperX<SlaRuleDO> {

    /**
     * 按「分类 + 优先级」查询匹配的 SLA 规则
     *
     * 用 selectFirstOne 而不是 selectOne：表上没有 (tenant_id, category_id, priority) 唯一索引，
     * 万一存在重复脏数据，取第 1 条而不是抛 TooManyResultsException。
     *
     * @param categoryId 分类编号
     * @param priority   优先级
     * @return SLA 规则；不存在返回 null
     */
    default SlaRuleDO selectByCategoryIdAndPriority(Long categoryId, Integer priority) {
        return selectFirstOne(SlaRuleDO::getCategoryId, categoryId, SlaRuleDO::getPriority, priority);
    }

    /**
     * 按「分类 + 优先级」查询匹配的 SLA 规则，排除指定编号（用于更新时的唯一性校验）
     *
     * @param id         排除的规则编号
     * @param categoryId 分类编号
     * @param priority   优先级
     * @return 冲突的 SLA 规则；不存在返回 null
     */
    default SlaRuleDO selectByCategoryIdAndPriorityExcludeId(Long id, Long categoryId, Integer priority) {
        return selectFirstOne(new LambdaQueryWrapper<SlaRuleDO>()
                .eq(SlaRuleDO::getCategoryId, categoryId)
                .eq(SlaRuleDO::getPriority, priority)
                .ne(SlaRuleDO::getId, id));
    }

    /**
     * 查询全部 SLA 规则（按编号升序）
     *
     * SLA 扫描时按规则逐条计算「即将超时」窗口（每条规则的 warn_minutes_before 不同）。
     *
     * @return SLA 规则列表
     */
    default List<SlaRuleDO> selectListOrderById() {
        return selectList(new LambdaQueryWrapper<SlaRuleDO>().orderByAsc(SlaRuleDO::getId));
    }

}
