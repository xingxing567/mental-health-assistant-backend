package com.mindharbor.modules.chat.service.impl;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.mindharbor.modules.chat.entity.ChatMessage;
import com.mindharbor.modules.chat.entity.ChatSession;
import com.mindharbor.modules.chat.mapper.ChatMessageMapper;
import com.mindharbor.modules.chat.mapper.ChatSessionMapper;
import com.mindharbor.modules.chat.vo.ChatExportFileVO;
import com.mindharbor.security.CurrentUserProvider;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 会话导出的消息条数上限。
 *
 * <p>并发限制只管「同时几个人导」，管不了「一个人导多大」——一个几万条的会话
 * 照样能把 320M 的堆顶穿。这里的约束是：单次导出最多 N 条，超出只导最近 N 条，
 * 并且**必须在文件头写明被截断了**。静默截断比报错更糟：用户会以为数据丢了。
 *
 * <p>用 TXT 格式验证，避免依赖字体文件。
 */
@DisplayName("会话导出的消息上限")
class ChatExportServiceImplTest {

    @Test
    @DisplayName("低于上限：全部导出，不出现截断提示，也不查总数")
    void keepsEveryMessageWhenUnderLimit() {
        FakeMessages messages = new FakeMessages(descending(3), 3);

        String text = textOf(export(messages, 5));

        assertTrue(text.contains("m1内容"), "3 条都该导出");
        assertTrue(text.contains("m3内容"));
        assertTrue(!text.contains("此处导出最近"), "没截断就不该出现截断提示");
        assertTrue(!messages.countCalled, "没截断时 size() 就是总数，不该再多查一次 count");
    }

    @Test
    @DisplayName("超过上限：只导最近 N 条，并写明共多少条")
    void truncatesToLatestWhenOverLimit() {
        FakeMessages messages = new FakeMessages(descending(6), 6);

        String text = textOf(export(messages, 5));

        assertTrue(text.contains("共 6 条消息"), "必须告诉用户总数，否则会以为数据丢了");
        assertTrue(text.contains("最近 5 条"));
        assertTrue(text.contains("m6内容"), "最新的必须保留");
        assertTrue(!text.contains("m1内容"), "最早的那条应被截掉");
        assertTrue(messages.countCalled, "截断时才需要 count");
    }

    @Test
    @DisplayName("截断后仍按时间正序：最早的在最前面")
    void keepsChronologicalOrderAfterTruncation() {
        FakeMessages messages = new FakeMessages(descending(6), 6);

        String text = textOf(export(messages, 5));

        int posOfM2 = text.indexOf("m2内容");
        int posOfM6 = text.indexOf("m6内容");
        assertTrue(posOfM2 >= 0 && posOfM6 > posOfM2,
                "查的是倒序，导出必须翻回正序，否则对话读起来是反的");
    }

    @Test
    @DisplayName("提示里的条数跟随配置，不能写死 5000")
    void noteUsesConfiguredLimit() {
        FakeMessages messages = new FakeMessages(descending(2), 2);

        String text = textOf(export(messages, 1));

        assertTrue(text.contains("最近 1 条"), "改过配置后提示必须跟着变");
        assertTrue(!text.contains("5000"));
    }

    @Test
    @DisplayName("不再走全量查询：那条 SQL 会把整个会话拉进内存")
    void neverFallsBackToFullQuery() {
        FakeMessages messages = new FakeMessages(descending(3), 3);

        export(messages, 5);

        assertTrue(!messages.fullQueryCalled,
                "导出必须走带 LIMIT 的查询；回退到全量查询就失去了本次限制的意义");
    }

    // ---------------------------------------------------------------- 组装

    private static ChatExportFileVO export(FakeMessages messages, int maxMessages) {
        ChatExportServiceImpl service = new ChatExportServiceImpl(
                sessionMapper(),
                messages.asMapper(),
                currentUser(1L),
                "",
                2,
                2L,
                maxMessages);
        return service.export(1L, "txt");
    }

    /** 去掉 UTF-8 BOM，便于按字符串断言。 */
    private static String textOf(ChatExportFileVO file) {
        String raw = new String(file.getContent(), StandardCharsets.UTF_8);
        return raw.startsWith("\uFEFF") ? raw.substring(1) : raw;
    }

    /** 模拟数据库里的倒序结果：最新的排在最前（m3, m2, m1）。 */
    private static List<ChatMessage> descending(int count) {
        List<ChatMessage> messages = new ArrayList<>();
        for (int i = count; i >= 1; i--) {
            messages.add(message(i));
        }
        return messages;
    }

    private static ChatMessage message(int index) {
        ChatMessage message = new ChatMessage();
        message.setId((long) index);
        message.setSessionId(1L);
        message.setRole(index % 2 == 0 ? ChatMessage.Role.USER : ChatMessage.Role.ASSISTANT);
        message.setContent("m" + index + "内容");
        message.setCreatedAt(Instant.parse("2026-12-01T00:00:00Z").plusSeconds(index));
        return message;
    }

    private static ChatSessionMapper sessionMapper() {
        ChatSession session = new ChatSession();
        session.setId(1L);
        session.setUserId(1L);
        session.setName("测试会话");
        return (ChatSessionMapper) Proxy.newProxyInstance(
                ChatExportServiceImplTest.class.getClassLoader(),
                new Class<?>[] {ChatSessionMapper.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "findById" -> Optional.of(session);
                    default -> throw new UnsupportedOperationException(method.getName());
                });
    }

    /** 与项目其它 ServiceImpl 测试一致：CurrentUserProvider 是类，用匿名子类。 */
    private static CurrentUserProvider currentUser(Long userId) {
        return new CurrentUserProvider() {
            @Override
            public Long getUserId() {
                return userId;
            }
        };
    }

    private static final class FakeMessages {

        private final List<ChatMessage> rows;
        private final long total;
        private boolean countCalled;
        private boolean fullQueryCalled;

        private FakeMessages(List<ChatMessage> rows, long total) {
            this.rows = rows;
            this.total = total;
        }

        private ChatMessageMapper asMapper() {
            return (ChatMessageMapper) Proxy.newProxyInstance(
                    ChatExportServiceImplTest.class.getClassLoader(),
                    new Class<?>[] {ChatMessageMapper.class},
                    (proxy, method, args) -> switch (method.getName()) {
                        // 模拟 SQL 的 LIMIT：最多返回 limit 条
                        case "findLatestBySessionId" -> {
                            int limit = (int) args[1];
                            yield rows.size() <= limit ? rows : rows.subList(0, limit);
                        }
                        case "countBySessionId" -> {
                            countCalled = true;
                            yield total;
                        }
                        case "findBySessionIdOrderByCreatedAtAsc" -> {
                            fullQueryCalled = true;
                            yield rows;
                        }
                        default -> throw new UnsupportedOperationException(method.getName());
                    });
        }
    }
}
