package com.mindharbor.modules.article.service;

import com.mindharbor.modules.article.entity.Article;
import java.util.List;
import com.mindharbor.modules.article.dto.ArticleRequest;

public interface ArticleService {

    List<Article> list();

    List<Article> list(String keyword);

    Article get(Long id);

    List<Article> adminList();

    Article create(ArticleRequest request);

    Article update(Long id, ArticleRequest request);

    /** 把草稿改为已发布，对用户端可见。已发布的重复调用直接返回，不改状态。 */
    Article publish(Long id);

    void delete(Long id);

}
