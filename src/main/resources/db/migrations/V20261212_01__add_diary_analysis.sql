-- 日记 AI 分析结果持久化。
--
-- 背景：analyze() 原来每次点击都直接调一次模型，结果只存在前端一个 ref 里，
-- 关掉弹窗就丢。同一条日记分析 N 次 = N 次完整调用，用户想回看得重新付费。
--
-- 这两个字段把「分析结论」变成日记的一部分：内容没改就只算一次，
-- 改过正文或情绪则清空，下次点击重新生成。
--
-- MySQL 8.0 的 ADD COLUMN 不支持 IF NOT EXISTS（那是 MariaDB 的扩展），
-- 这里先查 information_schema 再动态执行，保证重复部署不会报 Duplicate column。

SET @add_analysis := (
    SELECT IF(COUNT(*) = 0,
        'ALTER TABLE diaries ADD COLUMN analysis TEXT NULL COMMENT ''AI 分析结果，内容改动时清空''',
        'DO 0')
    FROM information_schema.COLUMNS
    WHERE TABLE_SCHEMA = DATABASE()
      AND TABLE_NAME = 'diaries'
      AND COLUMN_NAME = 'analysis');
PREPARE stmt_analysis FROM @add_analysis;
EXECUTE stmt_analysis;
DEALLOCATE PREPARE stmt_analysis;

SET @add_analyzed_at := (
    SELECT IF(COUNT(*) = 0,
        'ALTER TABLE diaries ADD COLUMN analyzed_at TIMESTAMP(6) NULL COMMENT ''最近一次分析时间''',
        'DO 0')
    FROM information_schema.COLUMNS
    WHERE TABLE_SCHEMA = DATABASE()
      AND TABLE_NAME = 'diaries'
      AND COLUMN_NAME = 'analyzed_at');
PREPARE stmt_analyzed_at FROM @add_analyzed_at;
EXECUTE stmt_analyzed_at;
DEALLOCATE PREPARE stmt_analyzed_at;
