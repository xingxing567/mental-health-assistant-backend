package com.mindharbor.modules.diary.service;

import com.mindharbor.common.PageResult;
import com.mindharbor.modules.diary.dto.DiaryRequest;
import com.mindharbor.modules.diary.vo.DiaryVO;
import com.mindharbor.modules.diary.vo.EmotionTrendPointVO;
import java.time.LocalDate;
import java.util.List;

/** 情绪日记业务接口：查询一律按当前登录用户隔离，单条操作先校验归属。 */
public interface DiaryService {

    /** 最近 2 条，供首页情绪卡片。 */
    List<DiaryVO> listRecent();

    /** 起止日期含首尾两天，size 超过 50 按 50 处理。 */
    PageResult<DiaryVO> listAll(int page, int size, LocalDate startDate, LocalDate endDate);

    DiaryVO create(DiaryRequest request);

    DiaryVO get(Long id);

    DiaryVO update(Long id, DiaryRequest request);

    void delete(Long id);

    /**
     * 取该日记的 AI 调节建议，不做医学诊断。
     *
     * <p>正文没改过时复用上次结果，不重复调模型（每次调用都是真金白银）。
     * {@code force=true} 才强制重算并覆盖，供「重新分析」按钮使用。
     *
     * @param force 是否忽略已有结果强制重新生成
     */
    String analyze(Long id, boolean force);

    /** 缺省返回最近 30 天，起止日期含首尾两天。 */
    List<EmotionTrendPointVO> trend(LocalDate startDate, LocalDate endDate);
}
