package cn.iocoder.yudao.module.itsm.dal.es;

import org.dromara.easyes.core.kernel.BaseEsMapper;

/**
 * ITSM 工单 ES Mapper（Easy-ES）
 *
 * 注意：不要加 `@Mapper`（MyBatis 注解）——基座 {@code YudaoMybatisAutoConfiguration} 会按
 * `@Mapper` 扫描整个 base-package，误把 ES Mapper 注册成 MyBatis Mapper。Easy-ES 由
 * {@code @EsMapperScan("${yudao.info.base-package}.module.*.dal.es")} 单独注册，无需 Spring 注解。
 */
public interface TicketEsMapper extends BaseEsMapper<TicketEsDO> {
}
