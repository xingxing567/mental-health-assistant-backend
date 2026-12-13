package com.mindharbor.modules.chat.service.impl;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.mindharbor.modules.chat.entity.ChatMessage;
import com.mindharbor.modules.chat.entity.ChatSession;
import com.mindharbor.modules.chat.mapper.ChatMessageMapper;
import java.lang.reflect.Proxy;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 历史对话按 token 预算裁剪，而不是固定条数。
 *
 * <p>原来的 {@code HISTORY_CONTEXT_LIMIT = 6} 是「按条数」，问题有两个：
 * 一条长消息能独吞整个窗口；反过来 6 条 ≈ 3 个来回，对话稍长就失忆。
 * 改成按 token 估算后，长短消息按实际占用公平竞争，窗口能容纳更多轮次。
 *
 * <p>估算规则偏保守（中文 1 字按 1 token，实际分词器多为 0.6~0.9），
 * 所以断言里用的是「数量关系」而不是精确的 token 值。
 */
@DisplayName("历史对话的 token 预算")
class ChatHistoryWindowTest {

    @Test
    @DisplayName("总量没超预算：全部进历史")
    void keepsEverythingWithinBudget() {
        // 10 条 × 100 字 ≈ 1000 token，预算 2000
        FakeMessages messages = FakeMessages.of(10, 100);

        String history = historyOf(messages, 2000, 20);

        assertTrue(history.contains("m01"), "总量远低于预算，最早的也该保留");
        assertTrue(history.contains("m10"));
    }

    @Test
    @DisplayName("超预算：从最新往回取，取到装不下为止")
    void trimsFromOldestWhenOverBudget() {
        // 30 条 × 200 字 ≈ 6000 token，预算 2000 → 约能放 9 条
        FakeMessages messages = FakeMessages.of(30, 200);

        String history = historyOf(messages, 2000, 20);

        assertTrue(history.contains("m30"), "最新的必须保留");
        assertTrue(history.contains("m22"), "预算内应尽量多取");
        assertTrue(!history.contains("m21"), "再往前一条就超预算了");
    }

    @Test
    @DisplayName("最新一条本身就超预算：仍保留它，不能让历史全空")
    void keepsLatestEvenIfItAloneExceedsBudget() {
        // 一条 3000 字 ≈ 3000 token，预算只有 500
        FakeMessages messages = FakeMessages.of(1, 3000);

        String history = historyOf(messages, 500, 20);

        assertTrue(history.contains("m01"),
                "历史全空等于让模型完全失忆，一条超预算也好过什么都不给");
    }

    @Test
    @DisplayName("条数兜底生效：token 远未超但条数到顶")
    void messageCountCapsFloodOfShortMessages() {
        // 25 条 × 3 字符，总 token 远低于预算，但条数上限是 20
        FakeMessages messages = FakeMessages.of(25, 3);

        String history = historyOf(messages, 2000, 20);

        assertTrue(history.contains("m25"));
        assertTrue(history.contains("m06"), "20 条窗口：m06..m25");
        assertTrue(!history.contains("m05"), "第 21 条起被条数上限挡掉——一堆碎片会淹没模型");
    }

    @Test
    @DisplayName("拼出来的历史是时间正序：最早的在前")
    void historyIsChronological() {
        FakeMessages messages = FakeMessages.of(30, 200);

        String history = historyOf(messages, 2000, 20);

        int posOfOldest = history.indexOf("m22");
        int posOfNewest = history.indexOf("m30");
        assertTrue(posOfOldest >= 0 && posOfNewest > posOfOldest,
                "从新到旧挑完必须反转，否则模型看到的对话是倒着念的");
    }

    @Test
    @DisplayName("token 估算：中文按 1 字 1 token，英文按 4 字符 1 token")
    void estimateTokensCountsCjkFully() {
        // 10 个汉字：10 + 0 + 4 = 14
        assertEquals(14, ChatServiceImpl.estimateTokens("一二三四五六七八九十"));
        // 8 个 ASCII：0 + 8/4 + 4 = 6
        assertEquals(6, ChatServiceImpl.estimateTokens("abcdefgh"));
        // 空内容只剩标签开销
        assertEquals(4, ChatServiceImpl.estimateTokens(null));
    }

    // ---------------------------------------------------------------- 组装

    private static String historyOf(FakeMessages messages, int maxTokens, int maxMessages) {
        ChatSession session = new ChatSession();
        session.setId(1L);
        session.setUserId(1L);
        ChatServiceImpl service = new ChatServiceImpl(
                null,
                messages.asMapper(),
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                maxTokens,
                maxMessages);
        // currentMessageId 传 null：本测试只关心窗口裁剪，不涉及「排除本轮」
        return service.buildKnowledgeContext("本轮问题", session, null);
    }

    private static final class FakeMessages {

        private final List<ChatMessage> rows = new ArrayList<>();

        /** 每条内容 = 定宽标记 + 中文填充，保证 m01 不会被 m010 之类的子串误匹配。 */
        private static FakeMessages of(int count, int charsPerMessage) {
            FakeMessages fake = new FakeMessages();
            for (int i = 1; i <= count; i++) {
                StringBuilder content = new StringBuilder(String.format("m%02d", i));
                while (content.length() < charsPerMessage) {
                    content.append('字');
                }
                ChatMessage message = new ChatMessage();
                message.setId((long) i);
                message.setSessionId(1L);
                message.setRole(ChatMessage.Role.USER);
                message.setContent(content.toString());
                message.setCreatedAt(Instant.parse("2026-12-01T00:00:00Z").plusSeconds(i));
                fake.rows.add(message);
            }
            return fake;
        }

        private ChatMessageMapper asMapper() {
            return (ChatMessageMapper) Proxy.newProxyInstance(
                    ChatHistoryWindowTest.class.getClassLoader(),
                    new Class<?>[] {ChatMessageMapper.class},
                    (proxy, method, args) -> switch (method.getName()) {
                        case "findBySessionIdOrderByCreatedAtAsc" -> rows;
                        default -> throw new UnsupportedOperationException(method.getName());
                    });
        }
    }
}
