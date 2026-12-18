package com.mindharbor.modules.diary.service.impl;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.mindharbor.common.ResourceNotFoundException;
import com.mindharbor.modules.chat.service.AiConversationService;
import com.mindharbor.modules.diary.entity.Diary;
import com.mindharbor.modules.diary.mapper.DiaryMapper;
import com.mindharbor.modules.user.mapper.UserMapper;
import com.mindharbor.security.CurrentUserProvider;
import java.lang.reflect.Proxy;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.client.ChatClient;

/**
 * 日记 AI 分析的取用与落库。
 *
 * <p>核心约束只有一条：<b>正文没改过就不许重复调模型</b>。分析接口背后是一次真实的
 * 模型调用，用户每多点一次「AI 分析」就是一次付费；而界面上完全看不出是复用了旧结果
 * 还是又算了一遍。因此这里把「已分析时不调用模型」钉成断言，而不是靠人工点界面确认。
 *
 * <p>反过来也要防住另一种退化：如果为了省钱把 {@code force} 也短路掉，
 * 「重新分析」按钮就变成了纯装饰——用户点了没反应，还以为是自己网络慢。
 */
@DisplayName("日记 AI 分析")
class DiaryServiceImplTest {

    @Test
    @DisplayName("正文没改过：直接返回库里结果，一次模型都不调")
    void reusesExistingAnalysis() {
        FakeDiaryMapper diaries = new FakeDiaryMapper();
        diaries.diary = diary(1L, "昨晚没睡好", Diary.Emotion.ANXIOUS);
        diaries.diary.setAnalysis("上次生成的建议");
        diaries.diary.setAnalyzedAt(Instant.parse("2026-12-01T10:00:00Z"));
        FakeAi ai = new FakeAi("这次不该被调用");

        String result = serviceWith(diaries, ai).analyze(1L, false);

        assertEquals("上次生成的建议", result, "应原样返回库里那份结论");
        assertEquals(0, ai.calls, "已分析过的日记再点一次，绝不能再调模型");
        assertTrue(diaries.saved.isEmpty(), "结果没变，不应该产生任何写库动作");
    }

    @Test
    @DisplayName("没分析过：调一次模型并把结果落库")
    void firstAnalysisPersistsResult() {
        FakeDiaryMapper diaries = new FakeDiaryMapper();
        diaries.diary = diary(1L, "有点焦虑", Diary.Emotion.ANXIOUS);
        FakeAi ai = new FakeAi("试着做三次深呼吸");

        String result = serviceWith(diaries, ai).analyze(1L, false);

        assertEquals("试着做三次深呼吸", result);
        assertEquals(1, ai.calls);
        assertEquals(List.of("试着做三次深呼吸"), diaries.saved, "首次结果必须落库，否则下次还要再付费");
        assertTrue(diaries.cleared.isEmpty());
    }

    @Test
    @DisplayName("force=true：无视已有结果强制重算并覆盖")
    void forceRegeneratesEvenIfCached() {
        FakeDiaryMapper diaries = new FakeDiaryMapper();
        diaries.diary = diary(1L, "还是焦虑", Diary.Emotion.ANXIOUS);
        diaries.diary.setAnalysis("旧建议");
        diaries.diary.setAnalyzedAt(Instant.parse("2026-12-01T10:00:00Z"));
        FakeAi ai = new FakeAi("新建议");

        String result = serviceWith(diaries, ai).analyze(1L, true);

        assertEquals("新建议", result, "「重新分析」必须真的重算，否则按钮等于装饰");
        assertEquals(1, ai.calls);
        assertEquals(List.of("新建议"), diaries.saved);
    }

    @Test
    @DisplayName("模型返回空串：照常返回，但不写库，下次还能重试")
    void blankResultIsNotPersisted() {
        FakeDiaryMapper diaries = new FakeDiaryMapper();
        diaries.diary = diary(1L, "写点什么", Diary.Emotion.CALM);
        FakeAi ai = new FakeAi("   ");

        String result = serviceWith(diaries, ai).analyze(1L, false);

        assertEquals("   ", result);
        assertTrue(diaries.saved.isEmpty(),
                "空结果一旦落库，这篇日记会永远显示空白且再也不会重算");
        assertEquals(1, ai.calls);
    }

    @Test
    @DisplayName("模型抛异常：不写库，异常继续上抛由上层转 500")
    void aiFailureDoesNotPersist() {
        FakeDiaryMapper diaries = new FakeDiaryMapper();
        diaries.diary = diary(1L, "写点什么", Diary.Emotion.LOW);
        FakeAi ai = new FakeAi(null);
        ai.failure = new IllegalStateException("模型网关超时");

        IllegalStateException thrown = assertThrows(
                IllegalStateException.class,
                () -> serviceWith(diaries, ai).analyze(1L, false));

        assertEquals("模型网关超时", thrown.getMessage());
        assertTrue(diaries.saved.isEmpty(), "失败后不能留下半截结论，否则用户会以为分析成功了");
    }

    @Test
    @DisplayName("别人的日记：403，且在调模型之前就被拦下")
    void foreignDiaryRejectedBeforeModelCall() {
        FakeDiaryMapper diaries = new FakeDiaryMapper();
        diaries.diary = diary(1L, "别人的日记", Diary.Emotion.HAPPY);
        diaries.diary.setUserId(99L);
        FakeAi ai = new FakeAi("不该生成");

        assertThrows(SecurityException.class, () -> serviceWith(diaries, ai).analyze(1L, false));

        assertEquals(0, ai.calls, "越权请求不能先烧一次模型调用再报错");
    }

    @Test
    @DisplayName("日记不存在：404")
    void missingDiaryNotFound() {
        FakeDiaryMapper diaries = new FakeDiaryMapper();
        diaries.diary = null;
        FakeAi ai = new FakeAi("不该生成");

        assertThrows(ResourceNotFoundException.class, () -> serviceWith(diaries, ai).analyze(1L, false));
        assertEquals(0, ai.calls);
    }

    @Test
    @DisplayName("清空用显式 UPDATE：updateById 不会写 NULL")
    void clearingAnalysisUsesExplicitUpdate() {
        FakeDiaryMapper diaries = new FakeDiaryMapper();
        diaries.diary = diary(1L, "改过的正文", Diary.Emotion.STRESSED);
        diaries.diary.setAnalysis("基于旧正文的建议");
        diaries.diary.setAnalyzedAt(Instant.parse("2026-12-01T10:00:00Z"));

        serviceWith(diaries, new FakeAi(null)).update(1L, request("改过的正文", Diary.Emotion.STRESSED));

        assertEquals(List.of(1L), diaries.cleared,
                "正文改了旧结论就失效；必须走 clearAnalysis，否则 MyBatis-Plus 的 "
                        + "updateById 会跳过 null 字段，旧建议永远挂在这篇日记上");
    }

    // ---------------------------------------------------------------- 组装

    private static DiaryServiceImpl serviceWith(FakeDiaryMapper diaries, FakeAi ai) {
        return new DiaryServiceImpl(
                diaries.asMapper(),
                emptyUserMapper(),
                currentUser(1L),
                ai.asService());
    }

    private static Diary diary(Long id, String content, Diary.Emotion emotion) {
        Diary diary = new Diary();
        diary.setId(id);
        diary.setUserId(1L);
        diary.setContent(content);
        diary.setEmotion(emotion);
        diary.setCreatedAt(Instant.parse("2026-12-01T09:00:00Z"));
        return diary;
    }

    private static com.mindharbor.modules.diary.dto.DiaryRequest request(
            String content, Diary.Emotion emotion) {
        com.mindharbor.modules.diary.dto.DiaryRequest request =
                new com.mindharbor.modules.diary.dto.DiaryRequest();
        request.setContent(content);
        request.setEmotion(emotion);
        return request;
    }

    /** 与项目其它 ServiceImpl 测试一致：CurrentUserProvider 是类，用匿名子类而不是动态代理。 */
    private static CurrentUserProvider currentUser(Long userId) {
        return new CurrentUserProvider() {
            @Override
            public Long getUserId() {
                return userId;
            }
        };
    }

    private static UserMapper emptyUserMapper() {
        return (UserMapper) Proxy.newProxyInstance(
                DiaryServiceImplTest.class.getClassLoader(),
                new Class<?>[] {UserMapper.class},
                (proxy, method, args) -> {
                    throw new UnsupportedOperationException(
                            "analyze/update 路径不该碰用户表，却调用了 " + method.getName());
                });
    }

    private static final class FakeDiaryMapper {

        private Diary diary;

        /** 落库过的分析结果，按调用顺序记录。 */
        private final List<String> saved = new ArrayList<>();

        /** clearAnalysis 被调用的日记编号。 */
        private final List<Long> cleared = new ArrayList<>();

        private DiaryMapper asMapper() {
            return (DiaryMapper) Proxy.newProxyInstance(
                    DiaryServiceImplTest.class.getClassLoader(),
                    new Class<?>[] {DiaryMapper.class},
                    (proxy, method, args) -> switch (method.getName()) {
                        case "findById" -> Optional.ofNullable(diary);
                        case "saveAnalysis" -> {
                            saved.add((String) args[1]);
                            if (diary != null) {
                                diary.setAnalysis((String) args[1]);
                                diary.setAnalyzedAt((Instant) args[2]);
                            }
                            yield 1;
                        }
                        case "clearAnalysis" -> {
                            cleared.add((Long) args[0]);
                            if (diary != null) {
                                diary.setAnalysis(null);
                                diary.setAnalyzedAt(null);
                            }
                            yield 1;
                        }
                        case "updateById" -> 1;
                        default -> throw new UnsupportedOperationException(method.getName());
                    });
        }
    }

    /**
     * 假 AI 服务。
     *
     * <p>{@code AiConversationService} 是具体类，且构造器里立刻 {@code builder.build()}，
     * 直接传 null 会 NPE。所以先用动态代理造一个永不发请求的 {@code ChatClient.Builder}
     * 让构造器跑通，再用匿名子类覆盖 {@code generate} 来记账。
     * 这样既能断言「调了几次模型」，又不用为了测试去改生产类的构造器。
     */
    private static final class FakeAi {

        private final String reply;
        private RuntimeException failure;
        private int calls;

        private FakeAi(String reply) {
            this.reply = reply;
        }

        private AiConversationService asService() {
            ChatClient deadClient = (ChatClient) Proxy.newProxyInstance(
                    DiaryServiceImplTest.class.getClassLoader(),
                    new Class<?>[] {ChatClient.class},
                    (proxy, method, args) -> {
                        throw new UnsupportedOperationException(
                                "测试不应真正发起模型调用：" + method.getName());
                    });

            ChatClient.Builder[] self = new ChatClient.Builder[1];
            self[0] = (ChatClient.Builder) Proxy.newProxyInstance(
                    DiaryServiceImplTest.class.getClassLoader(),
                    new Class<?>[] {ChatClient.Builder.class},
                    (proxy, method, args) -> switch (method.getName()) {
                        case "defaultSystem" -> self[0];
                        case "build" -> deadClient;
                        default -> throw new UnsupportedOperationException(method.getName());
                    });

            return new AiConversationService(self[0], "", "", null) {
                @Override
                public String generate(String question, String context) {
                    calls++;
                    if (failure != null) {
                        throw failure;
                    }
                    return reply;
                }
            };
        }
    }
}
