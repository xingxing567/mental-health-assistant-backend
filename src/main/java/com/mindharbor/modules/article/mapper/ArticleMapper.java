package com.mindharbor.modules.article.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.mindharbor.modules.article.entity.Article;
import java.util.List;
import java.util.Optional;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Select;

/** 科普文章数据访问层，只声明查询语句，不承载业务判断。 */
@Mapper
public interface ArticleMapper extends BaseMapper<Article> {

    @Select("SELECT * FROM articles WHERE id = #{id} LIMIT 1")
    Optional<Article> findById(Long id);

    /** 用户端详情：草稿不允许通过 id 直接访问。 */
    @Select("SELECT * FROM articles WHERE id = #{id} AND status = 'PUBLISHED' LIMIT 1")
    Optional<Article> findPublishedById(Long id);

    /** 管理端：草稿和已发布都要列出来。 */
    @Select("SELECT * FROM articles ORDER BY updated_at DESC")
    List<Article> findAllByOrderByUpdatedAtDesc();

    /** 用户端列表：只出已发布。 */
    @Select("SELECT * FROM articles WHERE status = 'PUBLISHED' ORDER BY updated_at DESC")
    List<Article> findPublishedOrderByUpdatedAtDesc();

    @Select("SELECT * FROM articles WHERE LOWER(title) LIKE LOWER(CONCAT('%', #{keyword}, '%')) "
            + "ORDER BY updated_at DESC")
    List<Article> findByTitleContainingIgnoreCaseOrderByUpdatedAtDesc(String keyword);

    /** 用户端搜索：草稿不参与。 */
    @Select("SELECT * FROM articles WHERE status = 'PUBLISHED' "
            + "AND LOWER(title) LIKE LOWER(CONCAT('%', #{keyword}, '%')) ORDER BY updated_at DESC")
    List<Article> findPublishedByTitleContaining(String keyword);
}
