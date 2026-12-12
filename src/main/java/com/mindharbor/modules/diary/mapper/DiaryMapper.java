package com.mindharbor.modules.diary.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.mindharbor.modules.diary.entity.Diary;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

/** 情绪日记数据访问层，语句写在 resources/mapper/diary/DiaryMapper.xml。 */
@Mapper
public interface DiaryMapper extends BaseMapper<Diary> {

    Optional<Diary> findById(@Param("id") Long id);

    List<Diary> findByUserIdOrderByCreatedAtDesc(@Param("userId") Long userId);

    List<Diary> findRecentByUserId(
            @Param("userId") Long userId,
            @Param("limit") int limit);

    /**
     * 最近有日记的用户编号（去重）。
     *
     * <p>连击扫描只关心"这段时间动过笔的人"，全表扫用户会做无用功。
     */
    @Select("SELECT DISTINCT user_id FROM diaries WHERE created_at >= #{since} ORDER BY user_id")
    List<Long> findUserIdsWithDiarySince(@Param("since") Instant since);

    /** 与 countByUserId 共用 dateFilter 片段，保证分页结果与总数口径一致。 */
    List<Diary> findPageByUserId(
            @Param("userId") Long userId,
            @Param("offset") long offset,
            @Param("size") int size,
            @Param("start") LocalDateTime start,
            @Param("end") LocalDateTime end);

    long countByUserId(
            @Param("userId") Long userId,
            @Param("start") LocalDateTime start,
            @Param("end") LocalDateTime end);

    /**
     * 落库分析结果。
     *
     * <p>不复用 {@code updateById}：它默认走 NOT_NULL 策略，只更新非 null 字段——
     * 但这里两个参数都不为 null，问题不大；真正的原因是要一次只动这两列，
     * 避免把整行其它字段（含并发修改的 content）一起写回去。
     */
    @Update("UPDATE diaries SET analysis = #{analysis}, analyzed_at = #{analyzedAt} WHERE id = #{id}")
    int saveAnalysis(
            @Param("id") Long id,
            @Param("analysis") String analysis,
            @Param("analyzedAt") Instant analyzedAt);

    /**
     * 清空分析结果（正文或情绪改动后调用）。
     *
     * <p>必须写显式 UPDATE：{@code updateById} 的 NOT_NULL 策略不会生成 {@code analysis = NULL}，
     * 调 {@code diary.setAnalysis(null)} 再 {@code updateById} 等于什么都没做，
     * 旧结论会一直挂在这篇已经改过的日记上。
     */
    @Update("UPDATE diaries SET analysis = NULL, analyzed_at = NULL WHERE id = #{id}")
    int clearAnalysis(@Param("id") Long id);
}