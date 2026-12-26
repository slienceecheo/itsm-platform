package cn.iocoder.yudao.module.itsm.service.search;

import co.elastic.clients.elasticsearch._types.query_dsl.BoolQuery;
import co.elastic.clients.elasticsearch._types.query_dsl.MultiMatchQuery;
import co.elastic.clients.elasticsearch._types.query_dsl.Query;
import co.elastic.clients.elasticsearch._types.query_dsl.RangeQuery;
import co.elastic.clients.elasticsearch._types.query_dsl.TermQuery;
import co.elastic.clients.elasticsearch.core.SearchRequest;
import cn.iocoder.yudao.module.itsm.controller.admin.ticket.vo.TicketSearchReqVO;
import cn.iocoder.yudao.module.itsm.dal.es.TicketEsDO;
import org.dromara.easyes.common.property.GlobalConfig;
import org.dromara.easyes.core.cache.GlobalConfigCache;
import org.dromara.easyes.core.conditions.select.LambdaEsQueryWrapper;
import org.dromara.easyes.core.kernel.WrapperProcessor;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link TicketEsQueryBuilder} 的单元测试类
 *
 * 不需要真实 ES：只构建 Easy-ES 的 wrapper，再用 Easy-ES 自己的 {@link WrapperProcessor}
 * 生成 {@link SearchRequest} 断言 DSL 条件（multi_match / term / range / sort）。
 *
 * 断言方式：Easy-ES 把条件包在外层 bool 的 must/filter 里，可能还有嵌套 bool；
 * 因此递归遍历所有 bool 子句（must / filter / should）收集底层叶子查询再断言。
 */
public class TicketEsQueryBuilderTest {

    @BeforeAll
    public static void initEasyEsGlobalConfig() {
        // Easy-ES 的 FieldUtils 需要 GlobalConfig（默认 mapUnderscoreToCamelCase=false，字段名与 Java 属性名同名）
        GlobalConfig globalConfig = new GlobalConfig();
        globalConfig.setDbConfig(new GlobalConfig.DbConfig());
        GlobalConfigCache.setGlobalConfig(globalConfig);
    }

    @Test
    public void testBuild_fullQuery() {
        // 准备参数：keyword + status + priority + createTime + tenantId
        TicketSearchReqVO reqVO = new TicketSearchReqVO();
        reqVO.setKeyword("登录");
        reqVO.setStatus(1);
        reqVO.setPriority(2);
        LocalDateTime begin = LocalDateTime.of(2026, 12, 1, 0, 0, 0);
        LocalDateTime end = LocalDateTime.of(2026, 12, 26, 23, 59, 59);
        reqVO.setCreateTime(new LocalDateTime[]{begin, end});
        // 调用
        LambdaEsQueryWrapper<TicketEsDO> wrapper = TicketEsQueryBuilder.build(reqVO, 1L);
        SearchRequest request = WrapperProcessor.buildSearchBuilder(wrapper, TicketEsDO.class).build();
        // 断言：DSL 里查询的索引是 itsm_ticket（Easy-ES 在真正 search 时才从 EntityInfo 取默认索引名，buildSearchBuilder 里不填）
        assertEquals("itsm_ticket", WrapperProcessor.getIndexName(TicketEsDO.class, (String) null));
        // 断言：包含 multi_match（字段 title / content，关键词「登录」）
        Query query = request.query();
        assertNotNull(query);
        assertTrue(query.isBool());
        List<Query> leaves = collectLeaves(query.bool());
        MultiMatchQuery multiMatch = leaves.stream().filter(Query::isMultiMatch)
                .map(Query::multiMatch).findFirst().orElse(null);
        assertNotNull(multiMatch, "应包含 multi_match 全文检索条件");
        assertEquals("登录", multiMatch.query());
        assertEquals(List.of("title", "content"), multiMatch.fields());
        // 断言：status / priority / tenantId 是 term 等值过滤
        List<TermQuery> terms = leaves.stream().filter(Query::isTerm).map(Query::term).toList();
        assertTrue(terms.stream().anyMatch(t -> "status".equals(t.field())
                && t.value().longValue() == 1L));
        assertTrue(terms.stream().anyMatch(t -> "priority".equals(t.field())
                && t.value().longValue() == 2L));
        assertTrue(terms.stream().anyMatch(t -> "tenantId".equals(t.field())
                && t.value().longValue() == 1L));
        // 断言：createTime 是 range 查询，且上下界都带上了值
        List<RangeQuery> ranges = leaves.stream().filter(Query::isRange).map(Query::range).toList();
        assertEquals(1, ranges.size());
        assertEquals("createTime", ranges.get(0).field());
        assertNotNull(ranges.get(0).gte(), "range 下界不应为空");
        assertNotNull(ranges.get(0).lte(), "range 上界不应为空");
    }

    @Test
    public void testBuild_keywordOnly_noFilters() {
        TicketSearchReqVO reqVO = new TicketSearchReqVO();
        reqVO.setKeyword("VPN");
        LambdaEsQueryWrapper<TicketEsDO> wrapper = TicketEsQueryBuilder.build(reqVO, null);
        SearchRequest request = WrapperProcessor.buildSearchBuilder(wrapper, TicketEsDO.class).build();
        List<Query> leaves = collectLeaves(request.query().bool());
        // 只有 multi_match，没有 term / range
        assertTrue(leaves.stream().anyMatch(Query::isMultiMatch));
        assertFalse(leaves.stream().anyMatch(Query::isTerm));
        assertFalse(leaves.stream().anyMatch(Query::isRange));
    }

    @Test
    public void testBuild_noKeyword_noFilters_returnsMatchAllOrEmptyBool() {
        LambdaEsQueryWrapper<TicketEsDO> wrapper = TicketEsQueryBuilder.build(new TicketSearchReqVO(), null);
        SearchRequest request = WrapperProcessor.buildSearchBuilder(wrapper, TicketEsDO.class).build();
        // 断言：不抛异常；没有任何过滤条件
        assertNotNull(request.query());
        if (request.query().isBool()) {
            List<Query> leaves = collectLeaves(request.query().bool());
            assertFalse(leaves.stream().anyMatch(q -> q.isMultiMatch() || q.isTerm() || q.isRange()));
        }
    }

    @Test
    public void testBuild_blankKeywordNotTreatedAsMatch() {
        TicketSearchReqVO reqVO = new TicketSearchReqVO();
        reqVO.setKeyword("   ");
        LambdaEsQueryWrapper<TicketEsDO> wrapper = TicketEsQueryBuilder.build(reqVO, null);
        SearchRequest request = WrapperProcessor.buildSearchBuilder(wrapper, TicketEsDO.class).build();
        List<Query> leaves = collectLeaves(request.query().bool());
        assertFalse(leaves.stream().anyMatch(Query::isMultiMatch), "空白关键词不应拼出 match 条件");
    }

    // ========== 工具方法 ==========

    /**
     * 递归收集 bool 里的所有叶子查询（must / filter / should）
     */
    private static List<Query> collectLeaves(BoolQuery bool) {
        List<Query> result = new java.util.ArrayList<>();
        for (Query q : bool.must()) {
            addLeaf(q, result);
        }
        for (Query q : bool.filter()) {
            addLeaf(q, result);
        }
        for (Query q : bool.should()) {
            addLeaf(q, result);
        }
        return result;
    }

    private static void addLeaf(Query query, List<Query> result) {
        if (query.isBool()) {
            result.addAll(collectLeaves(query.bool()));
        } else {
            result.add(query);
        }
    }

}
