package com.mindharbor.modules.chat.service.impl;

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
 * 拼装模型参考资料时，本轮用户消息不能混进「历史对话」。
 *
 * <p>{@code stream()} 先把用户消息落库（高危预警要用它的 id 组 alertId），
 * 随后才拼 context；此时查「最近 6 条」必然把刚插的这条也捞进来，
 * 于是同一句话既出现在「历史对话」又作为「用户问题」传一遍。
 *
 * <p>后果不算致命（模型能处理重复），但每次多花几个 token，而且「历史对话」
 * 的语义是脏的——它应该只含本轮之前已完成的轮次。新会话第一句时更明显：
 * 那段会变成「只有一句 USER、没有对应 ASSISTANT」的残缺记录。
 */
@DisplayName("对话上下文的注入边界")
class ChatContextInjectionTest {

    @Test
    @DisplayName("本轮这条不进历史：库里 3 条时只剩前 2 条")
    void excludesCurrentMessage() {
        FakeMessages messages = new FakeMessages(3);

        String context = serviceWith(messages).buildKnowledgeContext("本轮问题", session(), 3L);

        assertTrue(context.contains("msg-01"), "本轮之前的消息应当保留");
        assertTrue(context.contains("msg-02"));
        assertTrue(!context.contains("msg-03"),
                "本轮这条不能同时出现在「历史对话」和「用户问题」里");
    }

    @Test
    @DisplayName("新会话第一句：历史段为空，显示「无」")
    void emptyHistoryWhenFirstMessage() {
        FakeMessages messages = new FakeMessages(1);

        String context = serviceWith(messages).buildKnowledgeContext("第一句话", session(), 1L);

        assertTrue(!context.contains("msg-01"), "库里只有这一条，且它就是本轮，历史应为空");
        assertTrue(context.contains("无"), "空历史要显示「无」而不是留一行空白");
    }

    @Test
    @DisplayName("排除本轮之后仍取满窗口（不是少一条）")
    void keepsFullWindowAfterExcluding() {
        // 窗口按条数卡到 6，便于直接验证「排除后仍然取满」
        FakeMessages messages = new FakeMessages(10);

        String context = serviceWith(messages, 2000, 6)
                .buildKnowledgeContext("本轮问题", session(), 10L);

        // 10 条排除第 10 条后剩 9 条，窗口 6 条 → msg-04..msg-09
        assertTrue(context.contains("msg-09"));
        assertTrue(context.contains("msg-04"));
        assertTrue(!context.contains("msg-03"), "窗口外的更早消息不该出现");
        assertTrue(!context.contains("msg-10"), "本轮这条被排除后不应再出现");
    }

    @Test
    @DisplayName("currentMessageId 为 null 时退化为不排除，不抛 NPE")
    void nullCurrentMessageKeepsAll() {
        FakeMessages messages = new FakeMessages(3);

        String context = serviceWith(messages).buildKnowledgeContext("本轮问题", session(), null);

        assertTrue(context.contains("msg-03"), "拿不到 id 时按旧行为处理，不能崩");
    }

    // ---------------------------------------------------------------- 组装

    private static ChatSession session() {
        ChatSession session = new ChatSession();
        session.setId(1L);
        session.setUserId(1L);
        return session;
    }

    /**
     * 只 fake 消息 mapper：vectorStore 传 null，{@code similaritySearch} 抛的 NPE
     * 被方法内部的 catch 吞掉，等价于「向量库不可用」这条分支。
     */
    private static ChatServiceImpl serviceWith(FakeMessages messages) {
        return serviceWith(messages, 2000, 20);
    }

    /**
     * 只 fake 消息 mapper：vectorStore 传 null，{@code similaritySearch} 抛的 NPE
     * 被方法内部的 catch 吞掉，等价于「向量库不可用」这条分支。
     */
    private static ChatServiceImpl serviceWith(
            FakeMessages messages, int maxTokens, int maxMessages) {
        return new ChatServiceImpl(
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
    }

    private static final class FakeMessages {

        private final List<ChatMessage> rows = new ArrayList<>();

        private FakeMessages(int count) {
            for (int i = 1; i <= count; i++) {
                ChatMessage message = new ChatMessage();
                message.setId((long) i);
                message.setSessionId(1L);
                message.setRole(ChatMessage.Role.USER);
                // 定宽编号，避免 msg-01 被 msg-010 之类的子串误匹配
                message.setContent("msg-" + String.format("%02d", i));
                message.setCreatedAt(Instant.parse("2026-12-01T00:00:00Z").plusSeconds(i));
                rows.add(message);
            }
        }

        private ChatMessageMapper asMapper() {
            return (ChatMessageMapper) Proxy.newProxyInstance(
                    ChatContextInjectionTest.class.getClassLoader(),
                    new Class<?>[] {ChatMessageMapper.class},
                    (proxy, method, args) -> switch (method.getName()) {
                        case "findBySessionIdOrderByCreatedAtAsc" -> rows;
                        default -> throw new UnsupportedOperationException(method.getName());
                    });
        }
    }
}
