package cn.iocoder.yudao.module.itsm.service.notify;

import cn.iocoder.yudao.module.itsm.dal.dataobject.TicketDO;
import cn.iocoder.yudao.module.itsm.enums.TicketNotifyTemplateEnum;
import cn.iocoder.yudao.module.system.service.notify.NotifySendService;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.springframework.core.io.ClassPathResource;
import cn.iocoder.yudao.framework.test.core.ut.BaseMockitoUnitTest;

import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;

/**
 * 站内信模板 SQL 与代码参数的契约测试
 *
 * 基座 {@code NotifySendServiceImpl#validateTemplateParams} 要求「模板 params 声明的参数
 * 在发送时一个都不能缺」；一旦 SQL 里的 params 与代码实际传入的参数漂移，生产上就是
 * {@code NOTIFY_SEND_TEMPLATE_PARAM_MISS} / {@code NOTIFY_TEMPLATE_NOT_EXISTS} 且通知全部丢失。
 *
 * 本测试读取 {@code resources/sql/itsm_notify_template.sql}（Task 12 会并入初始化脚本），
 * 用 Mock 的 NotifySendService 捕获代码实际传入的参数名，两边逐个模板比对。
 */
public class TicketNotifyTemplateSqlTest extends BaseMockitoUnitTest {

    @InjectMocks
    private TicketNotifyServiceImpl notifyService;

    @Mock
    private NotifySendService notifySendService;

    @Test
    public void testAssignedTemplateParamsMatchCode() throws Exception {
        Set<String> declared = loadDeclaredParams("itsm_ticket_assigned");
        assertEquals(Set.of("ticketId", "ticketNo", "title", "priority", "priorityName"), declared);
        // 代码实际传入
        Set<String> actual = captureParams(ticket -> notifyService.notifyTicketAssigned(ticket));
        assertEquals(declared, actual);
    }

    @Test
    public void testRejectedTemplateParamsMatchCode() throws Exception {
        Set<String> declared = loadDeclaredParams("itsm_ticket_rejected");
        assertEquals(Set.of("ticketId", "ticketNo", "title", "priority", "priorityName", "reason"), declared);
        Set<String> actual = captureParams(ticket -> notifyService.notifyTicketRejected(ticket, "原因"));
        assertEquals(declared, actual);
    }

    @Test
    public void testSlaTemplatesExistWithExpectedParams() throws Exception {
        // SLA 模板的参数由 SlaNotifierImpl#buildTemplateParams 提供（Task 6 已单测），这里只校验 SQL 侧契约
        assertEquals(Set.of("ticketId", "ticketNo", "title", "priority", "slaDueTime", "level"),
                loadDeclaredParams("itsm_sla_warning"));
        assertEquals(Set.of("ticketId", "ticketNo", "title", "priority", "slaDueTime", "level"),
                loadDeclaredParams("itsm_sla_overdue"));
    }

    @Test
    public void testAllFourTemplateCodesPresent() throws Exception {
        String sql = loadSql();
        for (TicketNotifyTemplateEnum template : TicketNotifyTemplateEnum.values()) {
            assertTrue(sql.contains("'" + template.getCode() + "'"),
                    "模板 SQL 缺少 " + template.getCode());
        }
    }

    @Test
    public void testInsertsAreIdempotentGuardedByNotExists() throws Exception {
        // 基座 system_notify_template 只有主键、code 上没有唯一约束（见 sql/mysql/ruoyi-vue-pro.sql），
        // 所以防重必须写在 SQL 里：每条 INSERT 都必须是 INSERT ... SELECT ... WHERE NOT EXISTS (code = ...)。
        // 一旦有人改回普通 INSERT ... VALUES，重跑脚本就会插出重复模板（站内信会发两份），这里直接失败。
        String sql = loadSql();
        for (TicketNotifyTemplateEnum template : TicketNotifyTemplateEnum.values()) {
            int codeIndex = sql.indexOf("'" + template.getCode() + "'");
            int statementStart = sql.lastIndexOf("INSERT INTO", codeIndex);
            int statementEnd = sql.indexOf(";", codeIndex);
            String statement = sql.substring(statementStart, statementEnd);
            String normalized = statement.replaceAll("\\s+", " ");
            assertTrue(!normalized.contains(") VALUES ("),
                    "模板 " + template.getCode() + " 必须用 INSERT ... SELECT 而不能用 VALUES：" + statement);
            assertTrue(normalized.contains("WHERE NOT EXISTS (SELECT 1 FROM `system_notify_template` WHERE `code` = '"
                            + template.getCode() + "')"),
                    "模板 " + template.getCode() + " 缺少 NOT EXISTS 防重：" + statement);
        }
    }

    /**
     * 读取 SQL 中某个模板声明的参数名集合
     */
    private static Set<String> loadDeclaredParams(String code) throws Exception {
        String sql = loadSql();
        // 每个模板一条 INSERT：从 code 所在位置向后找同一语句里的 params JSON
        int codeIndex = sql.indexOf("'" + code + "'");
        assertTrue(codeIndex >= 0, "模板 SQL 缺少 " + code);
        int statementEnd = sql.indexOf(";", codeIndex);
        String statement = sql.substring(codeIndex, statementEnd > 0 ? statementEnd : sql.length());
        Matcher matcher = Pattern.compile("'\\[([^\\]]*)\\]'").matcher(statement);
        assertTrue(matcher.find(), "模板 " + code + " 的 params 列格式不符：" + statement);
        Set<String> params = new TreeSet<>();
        for (String token : matcher.group(1).split(",")) {
            params.add(token.trim().replace("\"", ""));
        }
        return params;
    }

    private static String loadSql() throws Exception {
        ClassPathResource resource = new ClassPathResource("sql/itsm_notify_template.sql");
        return new String(resource.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
    }

    @SuppressWarnings("unchecked")
    private Set<String> captureParams(java.util.function.Consumer<TicketDO> invoker) {
        TicketDO ticket = new TicketDO().setId(10L).setTicketNo("T202612260001").setTitle("登录失败")
                .setPriority(4).setReporterId(1L).setAssigneeId(200L);
        invoker.accept(ticket);
        ArgumentCaptor<Map<String, Object>> captor = ArgumentCaptor.forClass(Map.class);
        verify(notifySendService).sendSingleNotifyToAdmin(eq(200L), anyStringSafe(), captor.capture());
        return new TreeSet<>(captor.getValue().keySet());
    }

    private static String anyStringSafe() {
        return org.mockito.ArgumentMatchers.anyString();
    }

}
