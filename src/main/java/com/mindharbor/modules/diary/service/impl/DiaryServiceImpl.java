package com.mindharbor.modules.diary.service.impl;

import com.mindharbor.common.PageResult;
import com.mindharbor.common.ResourceNotFoundException;
import com.mindharbor.modules.chat.service.AiConversationService;
import com.mindharbor.modules.diary.dto.DiaryRequest;
import com.mindharbor.modules.diary.entity.Diary;
import com.mindharbor.modules.diary.mapper.DiaryMapper;
import com.mindharbor.modules.diary.service.DiaryService;
import com.mindharbor.modules.diary.vo.DiaryVO;
import com.mindharbor.modules.diary.vo.EmotionTrendPointVO;
import com.mindharbor.modules.user.entity.User;
import com.mindharbor.modules.user.mapper.UserMapper;
import com.mindharbor.security.CurrentUserProvider;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;
import org.springframework.stereotype.Service;

/** 情绪日记业务实现：归属校验与日期区间口径都在 service 决定，mapper 只做数据访问。 */
@Service
public class DiaryServiceImpl implements DiaryService {

    private static final ZoneId APP_ZONE = ZoneId.of("Asia/Shanghai");
    private static final int MAX_PAGE_SIZE = 50;

    private final DiaryMapper diaryMapper;
    private final UserMapper userMapper;
    private final CurrentUserProvider currentUserProvider;
    private final AiConversationService aiConversationService;

    public DiaryServiceImpl(
            DiaryMapper diaryMapper,
            UserMapper userMapper,
            CurrentUserProvider currentUserProvider,
            AiConversationService aiConversationService) {
        this.diaryMapper = diaryMapper;
        this.userMapper = userMapper;
        this.currentUserProvider = currentUserProvider;
        this.aiConversationService = aiConversationService;
    }

    @Override
    public List<DiaryVO> listRecent() {
        return diaryMapper.findRecentByUserId(currentUserProvider.getUserId(), 2)
                .stream()
                .map(this::toView)
                .toList();
    }

    @Override
    public PageResult<DiaryVO> listAll(int page, int size, LocalDate startDate, LocalDate endDate) {
        int safePage = Math.max(page, 0);
        int safeSize = Math.min(Math.max(size, 1), MAX_PAGE_SIZE);

        LocalDateTime start = startDate == null ? null : startDate.atStartOfDay();
        LocalDateTime end = endDate == null ? null : endDate.plusDays(1).atStartOfDay();
        Long userId = currentUserProvider.getUserId();

        long total = diaryMapper.countByUserId(userId, start, end);
        List<Diary> items = total == 0
                ? List.of()
                : diaryMapper.findPageByUserId(userId, (long) safePage * safeSize, safeSize, start, end);
        int totalPages = (int) ((total + safeSize - 1) / safeSize);

        return new PageResult<>(
                items.stream().map(this::toView).toList(),
                safePage,
                safeSize,
                total,
                totalPages);
    }

    @Override
    public DiaryVO create(DiaryRequest request) {
        User user = userMapper.findById(currentUserProvider.getUserId())
                .orElseThrow(() -> new IllegalStateException("当前没有可用用户"));
        Diary diary = new Diary();
        diary.setUserId(user.getId());
        diary.setContent(request.getContent());
        diary.setEmotion(request.getEmotion());
        diaryMapper.insert(diary);
        return toView(diary);
    }

    @Override
    public DiaryVO get(Long id) {
        return toView(owned(id));
    }

    @Override
    public DiaryVO update(Long id, DiaryRequest request) {
        Diary diary = owned(id);
        diary.setContent(request.getContent());
        diary.setEmotion(request.getEmotion());
        diaryMapper.updateById(diary);
        // 正文或情绪变了，旧结论就失效。必须走显式 UPDATE：updateById 走 NOT_NULL 策略，
        // setAnalysis(null) 不会生成 analysis = NULL，旧建议会一直挂在这篇改过的日记上。
        diaryMapper.clearAnalysis(diary.getId());
        diary.setAnalysis(null);
        diary.setAnalyzedAt(null);
        return toView(diary);
    }

    @Override
    public void delete(Long id) {
        diaryMapper.deleteById(owned(id).getId());
    }

    @Override
    public String analyze(Long id, boolean force) {
        Diary diary = owned(id);

        // 正文没改过就复用上次结论。每生成一次就是一次真实的模型调用，
        // 重复点「AI 分析」必须免单——这是本方法存在的全部理由。
        String cached = diary.getAnalysis();
        if (!force && cached != null && !cached.isBlank()) {
            return cached;
        }

        String analysis = aiConversationService.generate(
                "请基于以下情绪日记给出简短、温和的自我调节建议，不做医学诊断。\n"
                        + "用纯文本回答：不要使用 Markdown 标记（不要 ** 加粗、不要 # 标题、"
                        + "不要 - 或 * 列表符号）；需要分点时用 1. 2. 3. 编号，段落之间空一行。\n"
                        + diary.getContent(),
                "情绪标签：" + diary.getEmotion());

        // 空结果不落库：写进去会让这篇日记永远显示空白，而且再也不会重算。
        if (analysis != null && !analysis.isBlank()) {
            diaryMapper.saveAnalysis(diary.getId(), analysis, Instant.now());
        }
        return analysis;
    }

    @Override
    public List<EmotionTrendPointVO> trend(LocalDate startDate, LocalDate endDate) {
        LocalDate today = LocalDate.now(APP_ZONE);
        LocalDate start = startDate == null ? today.minusDays(30) : startDate;
        LocalDate end = endDate == null ? today : endDate;
        if (start.isAfter(end)) {
            throw new IllegalArgumentException("开始日期不能晚于结束日期");
        }
        return diaryMapper.findByUserIdOrderByCreatedAtDesc(currentUserProvider.getUserId()).stream()
                .filter(diary -> {
                    LocalDate date = diary.getCreatedAt().atZone(APP_ZONE).toLocalDate();
                    return !date.isBefore(start) && !date.isAfter(end);
                })
                .map(this::toTrendPoint)
                .toList();
    }

    /** 取单条并校验归属：查不到抛 404，非本人抛 403。 */
    private Diary owned(Long id) {
        Diary diary = diaryMapper.findById(id)
                .orElseThrow(() -> new ResourceNotFoundException("日记不存在"));
        if (!currentUserProvider.getUserId().equals(diary.getUserId())) {
            throw new SecurityException("无权访问该日记");
        }
        return diary;
    }

    /** 将diary对象封装为DiaryVO返回 */
    private DiaryVO toView(Diary diary) {
        DiaryVO view = new DiaryVO();
        view.setId(diary.getId());
        view.setUserId(diary.getUserId());
        view.setContent(diary.getContent());
        view.setEmotion(emotionName(diary));
        view.setCreatedAt(diary.getCreatedAt());
        view.setAnalyzedAt(diary.getAnalyzedAt());
        return view;
    }

    /** 将diary对象封装为EmotionTrendPointVO返回 */
    private EmotionTrendPointVO toTrendPoint(Diary diary) {
        EmotionTrendPointVO point = new EmotionTrendPointVO();
        point.setDate(diary.getCreatedAt());
        point.setEmotion(emotionName(diary));
        return point;
    }

    private String emotionName(Diary diary) {
        return diary.getEmotion() == null ? null : diary.getEmotion().name();
    }
}
