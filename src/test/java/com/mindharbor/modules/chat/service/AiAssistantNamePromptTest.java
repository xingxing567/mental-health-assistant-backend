package com.mindharbor.modules.chat.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 助手昵称注入系统提示词。
 *
 * <p>只测纯函数：真正的模型回复依赖外部服务，不在这里替它打桩；
 * 关键保证是「提示词里的名字就是用户设置的名字、且原有安全/时间约束没丢」。
 */
@DisplayName("助手昵称提示词")
class AiAssistantNamePromptTest {

    @Test
    @DisplayName("自定义名字写进提示词，不再出现硬编码的小暖")
    void usesCustomName() {
        String prompt = AiConversationService.systemPrompt("心岛");

        assertTrue(prompt.startsWith("你的名字叫做心岛，"), prompt);
        assertFalse(prompt.contains("小暖"), "旧硬编码名字不应再出现在提示词里");
    }

    @Test
    @DisplayName("未设置或全空白回退默认名「心岛」")
    void fallsBackToDefaultName() {
        assertEquals("心岛", AiConversationService.normalizeAssistantName(null));
        assertEquals("心岛", AiConversationService.normalizeAssistantName("   "));
        assertTrue(AiConversationService.systemPrompt(null).contains("你的名字叫做心岛，"));
        assertTrue(AiConversationService.systemPrompt("  ").contains("你的名字叫做心岛，"));
    }

    @Test
    @DisplayName("换行/制表符被压平，避免把提示词结构打断")
    void flattensControlCharacters() {
        assertEquals("小 心", AiConversationService.normalizeAssistantName("小\n\t心"));
        assertFalse(AiConversationService.systemPrompt("小\n心").contains("\n"));
    }

    @Test
    @DisplayName("最多保留 12 个码点（与前端 maxlength 对齐），不截断半个 emoji")
    void truncatesToTwelveCodePoints() {
        assertEquals("一二三四五六七八九十甲乙", AiConversationService.normalizeAssistantName("一二三四五六七八九十甲乙丙"));
        // 13 个 emoji（26 个 UTF-16 单元）应截到 12 个，且末尾仍是完整码点
        String emojis = "🌿".repeat(13);
        assertEquals("🌿".repeat(12), AiConversationService.normalizeAssistantName(emojis));
    }

    @Test
    @DisplayName("原有安全提示与时间约束仍然保留")
    void keepsSafetyAndTimeRules() {
        String prompt = AiConversationService.systemPrompt("阿暖");

        assertTrue(prompt.contains("只提供心理陪伴和科普，不进行医学诊断"));
        assertTrue(prompt.contains("心理援助热线"));
        assertTrue(prompt.contains("当前时间"));
        assertTrue(prompt.contains("不要自称其他名字"));
    }
}
