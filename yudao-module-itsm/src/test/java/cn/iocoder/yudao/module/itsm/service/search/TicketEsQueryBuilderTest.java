package cn.iocoder.yudao.module.itsm.service.search;

import co.elastic.clients.elasticsearch._types.FieldValue;
import co.elastic.clients.elasticsearch._types.query_dsl.BoolQuery;
import co.elastic.clients.elasticsearch._types.query_dsl.MultiMatchQuery;
import co.elastic.clients.elasticsearch._types.query_dsl.Query;
import co.elastic.clients.elasticsearch._types.query_dsl.RangeQuery;
import co.elastic.clients.elasticsearch._types.query_dsl.TermQuery;
import co.elastic.clients.elasticsearch._types.query_dsl.TermsQuery;
import co.elastic.clients.elasticsearch.core.SearchRequest;
import cn.iocoder.yudao.framework.common.biz.system.permission.dto.DeptDataPermissionRespDTO;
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
import java.util.Set;
import java.util.stream.Collectors;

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

    // ========== 数据权限（设计文档 §6.7：三级可见范围，与 SQL 侧同一口径） ==========

    @Test
    public void testBuild_dataScope_self() {
        // 「我的」：reporterId = me OR assigneeId = me（整体是一个嵌套 OR，不影响其它过滤）
        LambdaEsQueryWrapper<TicketEsDO> wrapper = TicketEsQueryBuilder.build(new TicketSearchReqVO(),
                1L, new DeptDataPermissionRespDTO().setSelf(true), 77L);
        Query query = WrapperProcessor.buildSearchBuilder(wrapper, TicketEsDO.class).build().query();
        // 外层必须：租户 term + 一个 OR 的 bool（should 里恰好两个 term）
        List<Query> must = query.bool().must();
        assertTrue(terms(must).stream().anyMatch(t -> "tenantId".equals(t.field())
                && t.value().longValue() == 1L));
        BoolQuery scopeBool = singleScopeBool(query.bool());
        assertNotNull(scopeBool, "应有一个独立的 OR 组作为数据权限条件");
        assertEquals(2, scopeBool.should().size());
        List<TermQuery> scopeTerms = scopeBool.should().stream().filter(Query::isTerm).map(Query::term).toList();
        assertTrue(scopeTerms.stream().anyMatch(t -> "reporterId".equals(t.field())
                && t.value().longValue() == 77L));
        assertTrue(scopeTerms.stream().anyMatch(t -> "assigneeId".equals(t.field())
                && t.value().longValue() == 77L));
    }

    @Test
    public void testBuild_dataScope_dept() {
        // 「我部门」：reporterDeptId IN (deptIds)
        LambdaEsQueryWrapper<TicketEsDO> wrapper = TicketEsQueryBuilder.build(new TicketSearchReqVO(),
                1L, new DeptDataPermissionRespDTO().setDeptIds(Set.of(10L, 20L)), 77L);
        Query query = WrapperProcessor.buildSearchBuilder(wrapper, TicketEsDO.class).build().query();
        List<TermsQuery> termsQueries = termsQueries(query.bool());
        TermsQuery deptTerms = termsQueries.stream().filter(t -> "reporterDeptId".equals(t.field()))
                .findFirst().orElse(null);
        assertNotNull(deptTerms, "应包含 reporterDeptId 的 terms 过滤");
        Set<Long> values = deptTerms.terms().value().stream().map(FieldValue::longValue)
                .collect(Collectors.toSet());
        assertEquals(Set.of(10L, 20L), values);
        // 不应出现「我的」相关条件
        assertFalse(leaves(query.bool()).stream().anyMatch(q -> q.isTerm()
                && ("reporterId".equals(q.term().field()) || "assigneeId".equals(q.term().field()))));
    }

    @Test
    public void testBuild_dataScope_deptAndSelf_threeWayOr() {
        // 部门 + 我的：同一个 OR 组里三个条件
        LambdaEsQueryWrapper<TicketEsDO> wrapper = TicketEsQueryBuilder.build(new TicketSearchReqVO(),
                1L, new DeptDataPermissionRespDTO().setDeptIds(Set.of(10L)).setSelf(true), 77L);
        Query query = WrapperProcessor.buildSearchBuilder(wrapper, TicketEsDO.class).build().query();
        BoolQuery scopeBool = singleScopeBool(query.bool());
        assertNotNull(scopeBool);
        assertEquals(3, scopeBool.should().size());
        assertTrue(scopeBool.should().stream().anyMatch(q -> q.isTerms()
                && "reporterDeptId".equals(q.terms().field())));
        assertTrue(scopeBool.should().stream().anyMatch(q -> q.isTerm()
                && "reporterId".equals(q.term().field()) && q.term().value().longValue() == 77L));
        assertTrue(scopeBool.should().stream().anyMatch(q -> q.isTerm()
                && "assigneeId".equals(q.term().field()) && q.term().value().longValue() == 77L));
    }

    @Test
    public void testBuild_dataScope_all_noExtraCondition() {
        // 「全部」：不额外加数据权限条件（与 scope=null 的查询完全一致）
        SearchRequest all = WrapperProcessor.buildSearchBuilder(TicketEsQueryBuilder.build(new TicketSearchReqVO(),
                1L, new DeptDataPermissionRespDTO().setAll(true), 77L), TicketEsDO.class).build();
        SearchRequest none = WrapperProcessor.buildSearchBuilder(TicketEsQueryBuilder.build(new TicketSearchReqVO(),
                1L, null, null), TicketEsDO.class).build();
        assertEquals(String.valueOf(none.query()), String.valueOf(all.query()));
    }

    @Test
    public void testBuild_dataScope_noPermission_matchNothingSentinel() {
        // 既不能看部门也不能看自己：恒假哨兵 id = -1（对应 SQL 的 null = null）
        LambdaEsQueryWrapper<TicketEsDO> wrapper = TicketEsQueryBuilder.build(new TicketSearchReqVO(),
                1L, new DeptDataPermissionRespDTO(), 77L);
        Query query = WrapperProcessor.buildSearchBuilder(wrapper, TicketEsDO.class).build().query();
        List<TermQuery> termQueries = terms(query.bool());
        assertTrue(termQueries.stream().anyMatch(q -> "id".equals(q.field())
                && q.value().longValue() == -1L), "无权限时应加 id = -1 的恒假条件");
        assertFalse(termQueries.stream().anyMatch(q -> "reporterId".equals(q.field())
                || "assigneeId".equals(q.field())
                || "reporterDeptId".equals(q.field())));
    }

    @Test
    public void testBuild_dataScope_selfWithoutUserId_degradesToNoPermission() {
        // 边界：scope.self=true 但 userId 为 null（不应出现，防御处理）→ 不能拼出 reporterId = null 之类的条件
        LambdaEsQueryWrapper<TicketEsDO> wrapper = TicketEsQueryBuilder.build(new TicketSearchReqVO(),
                1L, new DeptDataPermissionRespDTO().setSelf(true), null);
        Query query = WrapperProcessor.buildSearchBuilder(wrapper, TicketEsDO.class).build().query();
        assertTrue(terms(query.bool()).stream().anyMatch(q -> "id".equals(q.field())
                && q.value().longValue() == -1L));
    }

    // ========== 工具方法 ==========

    /**
     * 找出外层 must 里唯一那个「数据权限 OR 组」：一个 bool 且没有 must / filter、only should 非空
     */
    private static BoolQuery singleScopeBool(BoolQuery outer) {
        List<BoolQuery> candidates = new java.util.ArrayList<>();
        for (Query q : outer.must()) {
            if (q.isBool() && q.bool().should() != null && !q.bool().should().isEmpty()
                    && (q.bool().must() == null || q.bool().must().isEmpty())) {
                candidates.add(q.bool());
            }
        }
        return candidates.size() == 1 ? candidates.get(0) : null;
    }

    private static List<Query> leaves(BoolQuery bool) {
        return collectLeaves(bool);
    }

    private static List<TermQuery> terms(List<Query> queries) {
        return queries.stream().filter(Query::isTerm).map(Query::term).toList();
    }

    private static List<TermQuery> terms(BoolQuery bool) {
        return terms(collectLeaves(bool));
    }

    private static List<TermsQuery> termsQueries(BoolQuery bool) {
        return collectLeaves(bool).stream().filter(Query::isTerms).map(Query::terms).toList();
    }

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
