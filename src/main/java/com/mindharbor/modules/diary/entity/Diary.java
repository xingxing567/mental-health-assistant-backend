package com.mindharbor.modules.diary.entity;

import com.mindharbor.modules.user.entity.User;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.time.Instant;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

/** 情绪日记实体，emotion 以枚举名落库。 */
@Getter
@Setter
@NoArgsConstructor
@TableName("diaries")
public class Diary {
    @TableId(type = IdType.AUTO)
    private Long id;

    private Long userId;

    @TableField(exist = false)
    private User user;

    private String content;

    private Emotion emotion;

    private Instant createdAt = Instant.now();

    /**
     * AI 分析结果。为空表示「还没分析过」或「正文改过、旧结论已失效」。
     * 列表与趋势查询不读这一列（见 DiaryMapper.xml），只有分析接口按需取。
     */
    private String analysis;

    /** 最近一次分析时间，前端用它显示「已分析」标记。 */
    private Instant analyzedAt;

    /** 情绪标签，前端提交与展示都用枚举名。 */
    public enum Emotion {
        HAPPY, CALM, STRESSED, ANXIOUS, LOW
    }
}
