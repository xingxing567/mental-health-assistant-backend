package com.mindharbor.modules.chat.service.impl;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.mindharbor.common.PageResult;
import com.mindharbor.common.ResourceNotFoundException;
import com.mindharbor.modules.chat.dto.ChatMessageRequest;
import com.mindharbor.modules.chat.dto.ChatSettingsRequest;
import com.mindharbor.modules.chat.dto.CreateSessionRequest;
import com.mindharbor.modules.chat.entity.ChatMessage;
import com.mindharbor.modules.chat.entity.ChatSession;
import com.mindharbor.modules.chat.mapper.ChatMessageMapper;
import com.mindharbor.modules.chat.mapper.ChatSessionMapper;
import com.mindharbor.modules.chat.service.AiConversationService;
import com.mindharbor.modules.chat.service.ChatService;
import com.mindharbor.modules.chat.service.SensitiveWordService;
import com.mindharbor.modules.chat.vo.ChatSessionVO;
import com.mindharbor.modules.chat.vo.FavoriteMessageVO;
import com.mindharbor.modules.chat.vo.SensitiveCheckVO;
import com.mindharbor.modules.risk.service.RiskAlertService;
import com.mindharbor.modules.user.entity.User;
import com.mindharbor.modules.user.mapper.UserMapper;
import com.mindharbor.security.CurrentUserProvider;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.document.Document;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Lazy;
import org.springframework.stereotype.Service;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;
import reactor.core.publisher.Flux;

/** 会话与消息业务实现，包含归属校验、SSE 流式回复和高危内容拦截。 */
@Service
public class ChatServiceImpl implements ChatService {

    private static final Logger log = LoggerFactory.getLogger(ChatServiceImpl.class);

    private static final String DEFAULT_SESSION_NAME = "新的对话";

    private static final String EMPTY_SESSION_PREVIEW = "还没有消息";

    private static final int KNOWLEDGE_CONTEXT_LIMIT = 3;

    private static final int PREVIEW_MAX_LENGTH = 255;

    private static final int DEFAULT_PAGE_SIZE = 20;

    private static final int MAX_PAGE_SIZE = 50;

    /** 与日记等模块同口径：会话命名里的日期按东八区算。 */
    private static final ZoneId APP_ZONE = ZoneId.of("Asia/Shanghai");

    private static final DateTimeFormatter SESSION_DATE = DateTimeFormatter.ofPattern("MM-dd");

    private static final int MAX_KEYWORD_LENGTH = 50;

    private final ChatSessionMapper chatSessionMapper;
    private final ChatMessageMapper chatMessageMapper;
    private final UserMapper userMapper;
    private final AiConversationService aiConversationService;
    private final SensitiveWordService sensitiveWordService;
    private final CurrentUserProvider currentUserProvider;
    private final ObjectMapper objectMapper;
    private final VectorStore vectorStore;
    private final RiskAlertService riskAlertService;

    /** 历史对话的 token 预算。按估算值从新到旧累加，避免一条长消息吃掉整个窗口。 */
    private final int historyMaxTokens;

    /** 历史对话的条数兜底。防「几十条『嗯』『好』」——token 不超，但碎片会把模型淹没。 */
    private final int historyMaxMessages;

    public ChatServiceImpl(
            ChatSessionMapper chatSessionMapper,
            ChatMessageMapper chatMessageMapper,
            UserMapper userMapper,
            AiConversationService aiConversationService,
            SensitiveWordService sensitiveWordService,
            CurrentUserProvider currentUserProvider,
            ObjectMapper objectMapper,
            @Lazy VectorStore vectorStore,
            RiskAlertService riskAlertService,
            @Value("${chat.history.max-tokens:2000}") int historyMaxTokens,
            @Value("${chat.history.max-messages:20}") int historyMaxMessages) {
        this.chatSessionMapper = chatSessionMapper;
        this.chatMessageMapper = chatMessageMapper;
        this.userMapper = userMapper;
        this.aiConversationService = aiConversationService;
        this.sensitiveWordService = sensitiveWordService;
        this.currentUserProvider = currentUserProvider;
        this.objectMapper = objectMapper;
        this.vectorStore = vectorStore;
        this.riskAlertService = riskAlertService;
        // 配成 0 或负数会让窗口变空，兜到至少 1。
        this.historyMaxTokens = Math.max(historyMaxTokens, 1);
        this.historyMaxMessages = Math.max(historyMaxMessages, 1);
    }

    private User currentUser() {
        return userMapper.findById(currentUserProvider.getUserId())
                .orElseThrow(() -> new IllegalStateException("当前没有可用用户"));
    }

    @Override
    public ChatSessionVO create(CreateSessionRequest request) {
        User user = currentUser();
        ChatSession session = new ChatSession();
        session.setUserId(user.getId());
        session.setUser(user);
        session.setName(request == null || request.getName() == null || request.getName().isBlank()
                ? DEFAULT_SESSION_NAME
                : request.getName());
        session.setPreview(EMPTY_SESSION_PREVIEW);
        chatSessionMapper.insert(session);
        return toView(session);
    }

    @Override
    public List<ChatSessionVO> list() {
        return chatSessionMapper.findByUserIdOrderByLatestMessageAtDesc(currentUser().getId())
                .stream()
                .filter(session -> session.getPreview() != null
                        && !EMPTY_SESSION_PREVIEW.equals(session.getPreview()))
                .map(this::toView)
                .toList();
    }

    /** 查看已归档会话，先判断是否存在该用户 */
    @Override
    public List<ChatSessionVO> archived() {
        return chatSessionMapper.findArchivedByUserIdOrderByLatestMessageAtDesc(currentUser().getId())
                .stream()
                .map(this::toView)
                .toList();
    }

    private ChatSessionVO toView(ChatSession session) {
        ChatSessionVO view = new ChatSessionVO();
        view.setId(session.getId());
        view.setName(session.getName());
        view.setPreview(session.getPreview());
        view.setLatestMessageAt(session.getLatestMessageAt());
        view.setMode(session.getMode());
        view.setPinned(session.isPinned());
        view.setArchived(session.isArchived());
        return view;
    }

    /** 查询会话历史消息，先校验会话归属再读取消息。 */
    @Override
    public List<ChatMessage> history(long sessionId) {
        getOwnedSession(sessionId);
        return chatMessageMapper.findBySessionIdOrderByCreatedAtAsc(sessionId);
    }

    /** 删除已归档会话及其全部消息。 */
    @Override
    public void delete(long sessionId) {
        ChatSession session = getOwnedSession(sessionId);
        if (!session.isArchived()) {
            throw new IllegalArgumentException("请先归档会话后再删除");
        }
        chatMessageMapper.deleteBySessionId(sessionId);
        chatSessionMapper.deleteById(sessionId);
    }

    @Override
    public void clearContext(long id) {
        ChatSession session = getOwnedSession(id);
        session.setContextCleared(true);
        chatSessionMapper.updateById(session);
    }

    @Override
    public void updateSettings(long sessionId, ChatSettingsRequest request) {
        ChatSession session = getOwnedSession(sessionId);
        session.setMode(request.getMode());
        chatSessionMapper.updateById(session);
    }

    @Override
    public ChatSessionVO rename(long sessionId, CreateSessionRequest request) {
        ChatSession session = getOwnedSession(sessionId);
        String name = request == null ? "" : request.getName();
        if (name == null || name.isBlank()) {
            throw new IllegalArgumentException("会话名称不能为空");
        }
        session.setName(name.trim());
        chatSessionMapper.updateById(session);
        return toView(session);
    }

    @Override
    public ChatSessionVO togglePin(long sessionId) {
        ChatSession session = getOwnedSession(sessionId);
        session.setPinned(!session.isPinned());
        chatSessionMapper.updateById(session);
        return toView(session);
    }

    @Override
    public ChatSessionVO archive(long sessionId) {
        ChatSession session = getOwnedSession(sessionId);
        session.setArchived(true);
        session.setPinned(false);
        chatSessionMapper.updateById(session);
        return toView(session);
    }

    @Override
    public ChatSessionVO unarchive(long sessionId) {
        ChatSession session = getOwnedSession(sessionId);
        session.setArchived(false);
        chatSessionMapper.updateById(session);
        return toView(session);
    }

    @Override
    public void favoriteMessage(long messageId, boolean favorite) {
        ChatMessage message = getOwnedAssistantMessage(messageId);
        message.setFavorite(favorite);
        chatMessageMapper.updateById(message);
    }

    @Override
    public void removeFavorite(long messageId) {
        ChatMessage message = getOwnedAssistantMessage(messageId);
        message.setFavorite(false);
        chatMessageMapper.updateById(message);
    }

    @Override
    public PageResult<FavoriteMessageVO> favoriteMessages(
            int page,
            int size,
            String keyword,
            Long sessionId) {
        Long userId = currentUserProvider.getUserId();
        int safePage = Math.max(page, 0);
        int safeSize = normalizePageSize(size);
        String normalizedKeyword = normalizeKeyword(keyword);
        long total = chatMessageMapper.countFavorites(userId, sessionId, normalizedKeyword);
        List<FavoriteMessageVO> items = chatMessageMapper
                .findFavorites(userId, sessionId, normalizedKeyword, safeSize, (long) safePage * safeSize)
                .stream()
                .map(message -> new FavoriteMessageVO(
                        message.getId(),
                        message.getContent(),
                        message.getSessionId(),
                        message.getCreatedAt()))
                .toList();
        return new PageResult<>(items, safePage, safeSize, total, totalPages(total, safeSize));
    }

    private ChatMessage getOwnedAssistantMessage(long messageId) {
        ChatMessage message = chatMessageMapper.findById(messageId)
                .orElseThrow(() -> new ResourceNotFoundException("消息不存在"));
        getOwnedSession(message.getSessionId());
        if (message.getRole() != ChatMessage.Role.ASSISTANT) {
            throw new IllegalArgumentException("只能收藏 AI 消息");
        }
        return message;
    }

    private int normalizePageSize(int size) {
        if (size <= 0) {
            return DEFAULT_PAGE_SIZE;
        }
        return Math.min(size, MAX_PAGE_SIZE);
    }

    private String normalizeKeyword(String keyword) {
        if (keyword == null || keyword.isBlank()) {
            return null;
        }
        String trimmed = keyword.trim();
        return trimmed.length() <= MAX_KEYWORD_LENGTH
                ? trimmed
                : trimmed.substring(0, MAX_KEYWORD_LENGTH);
    }

    private int totalPages(long total, int size) {
        return (int) ((total + size - 1) / size);
    }

    /** SSE 流式发送 AI 消息，高危内容直接返回危机提示而不调用模型。 */
    @Override
    public SseEmitter stream(long id, ChatMessageRequest request) {
        SseEmitter emitter = new SseEmitter(120000L);
        String input = request == null ? "" : request.getContent();
        ChatSession session = getOwnedSession(id);

        //向数据库插入消息
        ChatMessage userMessage = new ChatMessage();
        userMessage.setSessionId(session.getId());
        userMessage.setSession(session);
        userMessage.setRole(ChatMessage.Role.USER);
        userMessage.setContent(input);
        chatMessageMapper.insert(userMessage);

        //将用户发送的第一条消息作为会话名
        if (DEFAULT_SESSION_NAME.equals(session.getName()) && !input.isBlank()) {
            session.setName(toPreview(input));
            session.setPreview(toPreview(input));
            chatSessionMapper.updateById(session);
        }

        // 预校验接口只做提示，对话主接口必须复用同一套服务端判定
        SensitiveCheckVO sensitiveCheck = sensitiveWordService.inspectAndAudit(input, session.getId());
        if (sensitiveCheck.getLevel() == SensitiveCheckVO.Level.HIGH) {
            // 先投递预警，再返回危机提示：投递内部已 try-catch，不会挡住下面这句。
            publishHighRiskQuietly(userMessage, session);
            sendRiskAndComplete(emitter, session, sensitiveCheck);
            return emitter;
        }

        try {
            send(emitter, "ping", "heartbeat");
        } catch (Exception exception) {
            emitter.completeWithError(exception);
            return emitter;
        }

        StringBuilder reply = new StringBuilder();
        String context = buildKnowledgeContext(input, session, userMessage.getId());
        session.setContextCleared(false);
        chatSessionMapper.updateById(session);

        // 生成不绑定在这条 HTTP 连接上：浏览器关掉只意味着没人看，不代表要停止生成。
        // 原先 emitter.onCompletion → dispose 会在断开瞬间取消整个流，回复一个字都不会落库。
        streamReply(emitter, session, aiConversationService.stream(input, context));

        return emitter;
    }

    /** 把一段流写进会话：发送失败只标记“客户端走了”，内容继续累积并最终落库。 */
    void streamReply(SseEmitter emitter, ChatSession session, Flux<String> chunks) {
        StringBuilder reply = new StringBuilder();
        AtomicBoolean clientGone = new AtomicBoolean(false);
        chunks.subscribe(
                chunk -> appendChunk(emitter, reply, chunk, clientGone),
                exception -> sendErrorAndComplete(emitter, exception, clientGone),
                () -> completeAssistantReply(emitter, session, reply.toString(), clientGone));
    }

    private void appendChunk(
            SseEmitter emitter, StringBuilder reply, String chunk, AtomicBoolean clientGone) {
        reply.append(chunk);
        if (clientGone.get()) {
            // 连接已经断了，继续攒内容，但不再往断开的连接上写
            return;
        }
        try {
            send(emitter, "message", Map.of("content", chunk));
        } catch (Exception exception) {
            // 只标记一次：每个 chunk 都抛一次会把日志刷满
            clientGone.set(true);
            log.info("[chat] client disconnected, keep generating, reason={}",
                    exception.getClass().getSimpleName());
        }
    }

    /**
     * 投递对话高危事件。
     *
     * <p>整段包 try-catch：MQ 不可用时绝不能影响危机提示返回给用户——那是本系统里唯一不能失败的动作。
     * 事件本身可重建（消息已落库），但"没把热线递到用户眼前"是不可挽回的。
     */
    private void publishHighRiskQuietly(ChatMessage userMessage, ChatSession session) {
        try {
            riskAlertService.publishChatHighRisk(
                    session.getUserId(), userMessage.getId(), session.getId());
        } catch (RuntimeException exception) {
            log.warn("[risk-mq] publish chat high risk failed, messageId={}",
                    userMessage.getId(), exception);
        }
    }

    /** 触发危机对话直接回复并结束对话 */
    private void sendRiskAndComplete(
            SseEmitter emitter,
            ChatSession session,
            SensitiveCheckVO sensitiveCheck) {
        try {
            // 危机回复必须落库：原先只走 SSE，用户一刷新就只剩自己那句话，
            // 看起来像没人回应；管理员事后回看也看不到当时给过什么帮助。
            ChatMessage reply = new ChatMessage();
            reply.setSessionId(session.getId());
            reply.setSession(session);
            reply.setRole(ChatMessage.Role.ASSISTANT);
            reply.setContent(crisisReply(sensitiveCheck));
            chatMessageMapper.insert(reply);

            session.setHighRisk(true);
            // 会话列表里能直接看到首条用户消息（如「我想自杀」），共享屏幕时一眼就暴露了。
            // 高危会话统一改名，日期只到天——同一天多条会重名，但列表里还能靠时间区分。
            session.setName(riskSessionName());
            // 会话列表用中性描述，不把危机话术本身写进预览——那是旁人一眼能看到的地方
            session.setPreview("已触发危机干预提示");
            session.setLatestMessageAt(Instant.now());
            chatSessionMapper.updateById(session);
            send(emitter, "risk", Map.of(
                    "level", sensitiveCheck.getLevel().name(),
                    "message", sensitiveCheck.getPrompt(),
                    "hotline", sensitiveCheck.getHotline()));
            send(emitter, "done", Map.of("messageId", reply.getId()));
            emitter.complete();
        } catch (Exception exception) {
            emitter.completeWithError(exception);
        }
    }

    /**
     * 危机回复的最终文案。
     *
     * <p>拼法与前端本地渲染完全一致（正文 + 换行 + 热线），保证刷新前后看到的是同一段话；
     * 热线为空时不留一个空的「心理援助热线：」尾巴。
     */
    static String crisisReply(SensitiveCheckVO sensitiveCheck) {
        String hotline = sensitiveCheck.getHotline();
        if (hotline == null || hotline.isBlank()) {
            return sensitiveCheck.getPrompt();
        }
        return sensitiveCheck.getPrompt() + "\n心理援助热线：" + hotline;
    }

    /** 高危会话的标题：不带用户原话，只标日期，避免会话列表里一眼看到「我想自杀」。 */
    static String riskSessionName() {
        return "高危关怀会话 · " + LocalDate.now(APP_ZONE).format(SESSION_DATE);
    }

    /** 将ai的回复显示在对话框中并结束对话 */
    private void completeAssistantReply(
            SseEmitter emitter,
            ChatSession session,
            String reply,
            AtomicBoolean clientGone) {
        try {
            ChatMessage assistantMessage = new ChatMessage();
            assistantMessage.setSessionId(session.getId());
            assistantMessage.setSession(session);
            assistantMessage.setRole(ChatMessage.Role.ASSISTANT);
            assistantMessage.setContent(reply);
            chatMessageMapper.insert(assistantMessage);
            session.setPreview(toPreview(reply));
            session.setLatestMessageAt(Instant.now());
            chatSessionMapper.updateById(session);

            if (clientGone.get()) {
                // 用户关掉页面/断网：内容已经存好，重新打开会话就能看到完整回复
                emitter.complete();
                return;
            }
            send(emitter, "done", Map.of("messageId", assistantMessage.getId()));
            emitter.complete();
        } catch (Exception exception) {
            sendErrorAndComplete(emitter, exception, clientGone);
        }
    }

    private void sendErrorAndComplete(
            SseEmitter emitter, Throwable exception, AtomicBoolean clientGone) {
        log.error("AI stream failed", exception);
        if (clientGone.get()) {
            emitter.complete();
            return;
        }
        try {
            send(emitter, "error", Map.of(
                    "code", "AI_SERVICE_ERROR",
                    "message", "暂时无法生成回复"));
        } catch (Exception ignored) {
            // 客户端可能已经断开连接，忽略二次发送失败。
        } finally {
            emitter.completeWithError(exception);
        }
    }

    private ChatSession getOwnedSession(long sessionId) {
        ChatSession session = chatSessionMapper.findById(sessionId)
                .orElseThrow(() -> new ResourceNotFoundException("会话不存在"));
        if (!currentUser().getId().equals(session.getUserId())) {
            throw new SecurityException("无权访问该会话");
        }
        return session;
    }

    /** 组装知识库、对话模式和历史对话上下文。 */
    /**
     * 拼装模型的参考资料：RAG 检索结果 + 对话模式 + 历史对话。
     *
     * <p>包级可见是给同包测试用的（见 {@code ChatContextInjectionTest}）——
     * 断言「本轮这句不会被算进历史」需要一个能直接调用的入口。
     *
     * @param currentMessageId 本轮用户消息的 id，拼历史时排除它；允许为 null（退化为不排除）
     */
    String buildKnowledgeContext(String query, ChatSession session, Long currentMessageId) {
        //向量库检索 → 最多3篇，取每篇 getText() → 空行拼接
        List<Document> documents;
        try {
            documents = vectorStore.similaritySearch(query);
        } catch (RuntimeException exception) {
            log.warn("Knowledge retrieval unavailable; continuing without RAG context", exception);
            documents = List.of();
        }

        String knowledge = documents == null
                ? ""
                : documents.stream()
                        .map(Document::getText)
                        .filter(Objects::nonNull)
                        .limit(KNOWLEDGE_CONTEXT_LIMIT)
                        .collect(Collectors.joining("\n\n"));

        //查会话消息,最多6条 → 格式化成 "角色: 内容" → 换行拼接
        //清空上下文则无历史消息
        List<ChatMessage> historyMessages = session.isContextCleared()
                ? List.of()
                : chatMessageMapper.findBySessionIdOrderByCreatedAtAsc(session.getId()).stream()
                        // 本轮这条刚刚被 stream() 插进库（高危预警要用它的 id），查历史必然会捞到它。
                        // 它已经作为「用户问题」单独传了一遍，再进「历史对话」就是一句话说两遍。
                        // 必须在 skip 之前排除：先截窗口再过滤会只剩 5 条。
                        .filter(message -> !Objects.equals(message.getId(), currentMessageId))
                        .toList();
        String history = selectRecentHistory(historyMessages);

        //选择一种模式
        String modePrompt = session.getMode() == ChatSession.Mode.ANALYTICAL
                ? "理性分析：结构化梳理问题，给出清晰可执行的建议"
                : "温柔陪伴：使用温和、共情的表达，优先倾听和支持";

        return "知识库参考：\n"
                + (knowledge.isBlank() ? "暂无可用知识库内容" : knowledge)
                + "\n\n对话模式：\n"
                + modePrompt
                + "\n\n历史对话：\n"
                + (history.isBlank() ? "无" : history);
    }

    /**
     * 从新到旧按 token 预算挑选历史消息，最后反转成时间正序。
     *
     * <p>至少保留一条（最新那条）：历史全空等于让模型完全失忆，哪怕这一条
     * 本身超出预算，也好过什么都不给。
     */
    private String selectRecentHistory(List<ChatMessage> messages) {
        if (messages.isEmpty()) {
            return "";
        }
        List<ChatMessage> picked = new ArrayList<>();
        int used = 0;
        for (int i = messages.size() - 1; i >= 0; i--) {
            ChatMessage message = messages.get(i);
            int cost = estimateTokens(message.getContent());
            // 已经挑到一条之后才开始卡上限，保证「至少留最新一条」。
            if (!picked.isEmpty()
                    && (used + cost > historyMaxTokens || picked.size() >= historyMaxMessages)) {
                break;
            }
            picked.add(message);
            used += cost;
        }
        Collections.reverse(picked);
        return picked.stream()
                .map(message -> message.getRole() + ": " + message.getContent())
                .collect(Collectors.joining("\n"));
    }

    /**
     * 估算一段文本的 token 数。
     *
     * <p>Java 侧没有各家模型的 tokenizer（tiktoken 是 Python/Rust 实现），只能估。
     * 规则故意偏保守：中文 1 字按 1 token 算，实际多数分词器在 0.6~0.9 之间——
     * 宁可少放几条，也不要超了模型窗口。
     */
    static int estimateTokens(String content) {
        if (content == null || content.isEmpty()) {
            return 4;
        }
        int cjk = 0;
        int other = 0;
        for (int i = 0; i < content.length(); i++) {
            // 0x2E80 以上基本是 CJK 区（汉字、假名、全角标点）
            if (content.charAt(i) > 0x2E80) {
                cjk++;
            } else {
                other++;
            }
        }
        // 末尾的 4 是角色标签（"USER: " / "ASSISTANT: "）的固定开销。
        return cjk + other / 4 + 4;
    }

    /** 显示消息在对话框 */
    private void send(SseEmitter emitter, String event, Object data) throws Exception {        emitter.send(SseEmitter.event()
                .name(event)
                .data(objectMapper.writeValueAsString(data)));
    }

    private String toPreview(String content) {
        if (content == null || content.isBlank()) {
            return "暂无消息";
        }
        return content.length() <= PREVIEW_MAX_LENGTH
                ? content
                : content.substring(0, PREVIEW_MAX_LENGTH);
    }
}
