package com.mindharbor.modules.chat.service;

import com.mindharbor.modules.user.service.UserSettingsService;
import com.mindharbor.modules.user.vo.UserSettingsVO;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Locale;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import reactor.core.publisher.Flux;

/**
 * Spring AI 统一入口，集中维护心理健康安全提示词。
 *
 * <p>每次请求都会把服务端当前时间写进用户消息 —— 模型自身没有时钟，不注入就无法回答日期类
 * 问题，也换算不了「最近两周」这类相对时间。
 */
@Service
public class AiConversationService {

    /** 未设置助手昵称时的默认名字，与前端 `assistantName || '心岛'` 的回退保持一致。 */
    static final String DEFAULT_ASSISTANT_NAME = "心岛";

    /** 与前端 maxlength / UserSettingsServiceImpl.MAX_ASSISTANT_NAME 对齐（按码点计）。 */
    private static final int MAX_ASSISTANT_NAME_LENGTH = 12;

    /**
     * 系统提示词模板：名字来自用户设置（仅本人对话生效），其余安全与时间约束保持原样。
     * 包级可见，单测直接断言渲染结果。
     */
    static final String SYSTEM_PROMPT_TEMPLATE =
            "你的名字叫做%s，你是心理健康陪伴助手，只提供心理陪伴和科普，不进行医学诊断。"
                    + "当用户问你是谁或叫什么名字时，用这个名字回答，不要自称其他名字。"
                    + "遇到轻生或自伤风险时，建议联系家人、心理援助热线或医院。"
                    + "涉及日期或时间的问题，以对话中给出的「当前时间」为准，不要凭记忆推测。";

    /** 统一按东八区呈现时间，与 DiaryServiceImpl 的 APP_ZONE 保持一致。 */
    private static final ZoneId APP_ZONE = ZoneId.of("Asia/Shanghai");

    private static final DateTimeFormatter TIME_FORMATTER =
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm EEEE", Locale.CHINA);

    /** 包级可见：测试要断言三个占位符齐全，不对外暴露。 */
    static final String USER_TEMPLATE =
            "当前时间：{time}\n参考资料：{context}\n用户问题：{question}";

    private static final Logger log = LoggerFactory.getLogger(AiConversationService.class);

    private final ChatClient chatClient;

    /** 读取当前登录用户的助手昵称；只用于拼系统提示词，不改变任何业务数据。 */
    private final UserSettingsService userSettingsService;

    public AiConversationService(
            ChatClient.Builder builder,
            @Value("${spring.ai.openai.base-url:}") String baseUrl,
            @Value("${spring.ai.openai.chat.options.model:}") String model,
            UserSettingsService userSettingsService) {
        // 不再用 defaultSystem 写死名字：名称按请求从用户设置里取
        this.chatClient = builder.build();
        this.userSettingsService = userSettingsService;
        // 启动打一行：以后确认「模型到底生效没」不用再进容器 printenv
        log.info("[ai] 模型配置已加载: model={}, baseUrl={}", model, baseUrl);
    }

    /** 单轮生成，参考资料由业务层检索后注入。 */
    public String generate(String question, String context) {
        return chatClient.prompt()
                .system(systemPrompt(currentAssistantName()))
                .user(user -> user.text(USER_TEMPLATE)
                        .param("time", currentAppTime())
                        .param("context", context == null ? "暂无" : context)
                        .param("question", question))
                .call()
                .content();
    }

    /** 流式生成，供 SSE 接口逐段返回。 */
    public Flux<String> stream(String question, String context) {
        return chatClient.prompt()
                .system(systemPrompt(currentAssistantName()))
                .user(user -> user.text(USER_TEMPLATE)
                        .param("time", currentAppTime())
                        .param("context", context == null ? "暂无" : context)
                        .param("question", question))
                .stream()
                .content();
    }

    /** 取当前用户的助手昵称；读不到（未登录、无设置行、DB 异常）一律回退默认名，不影响对话主链路。 */
    private String currentAssistantName() {
        if (userSettingsService == null) {
            return DEFAULT_ASSISTANT_NAME;
        }
        try {
            UserSettingsVO settings = userSettingsService.current();
            return normalizeAssistantName(settings == null ? null : settings.getAssistantName());
        } catch (RuntimeException exception) {
            log.debug("[ai] 读取助手昵称失败，回退默认名字: {}", exception.getMessage());
            return DEFAULT_ASSISTANT_NAME;
        }
    }

    /** 渲染系统提示词（包级可见：单测直接断言）。 */
    static String systemPrompt(String assistantName) {
        return String.format(SYSTEM_PROMPT_TEMPLATE, normalizeAssistantName(assistantName));
    }

    /**
     * 昵称防御性清洗：控制字符压成空格、去首尾空白；空值回退默认名；最多 12 个码点。
     * 写入侧（UserSettingsServiceImpl）已校验长度与非空，这里防的是旧数据/异常数据。
     */
    static String normalizeAssistantName(String raw) {
        if (raw == null) {
            return DEFAULT_ASSISTANT_NAME;
        }
        String cleaned = raw.replaceAll("[\\p{Cntrl}]+", " ").trim();
        if (cleaned.isEmpty()) {
            return DEFAULT_ASSISTANT_NAME;
        }
        int[] codePoints = cleaned.codePoints().limit(MAX_ASSISTANT_NAME_LENGTH).toArray();
        return new String(codePoints, 0, codePoints.length);
    }

    /** 包级可见：纯函数，单测据此断言格式，不对外暴露。 */
    static String formatAppTime(LocalDateTime time) {
        return time.format(TIME_FORMATTER);
    }

    /** 每次请求现取，绝不能提成静态常量 —— 否则服务跑过午夜就停在昨天。 */
    private static String currentAppTime() {
        return formatAppTime(LocalDateTime.now(APP_ZONE));
    }
}
