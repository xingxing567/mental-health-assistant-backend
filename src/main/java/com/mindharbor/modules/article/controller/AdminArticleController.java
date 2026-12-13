package com.mindharbor.modules.article.controller;

import com.mindharbor.common.ApiResponse;
import com.mindharbor.modules.article.dto.ArticleRequest;
import com.mindharbor.modules.article.entity.Article;
import com.mindharbor.modules.article.service.ArticleService;
import jakarta.validation.Valid;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** 管理员科普文章维护接口。 */
@RestController
@RequestMapping("/admin/articles")
public class AdminArticleController {

    private static final Logger log = LoggerFactory.getLogger(AdminArticleController.class);

    private final ArticleService articleService;

    public AdminArticleController(ArticleService articleService) {
        this.articleService = articleService;
    }

    @GetMapping
    public ApiResponse<List<Article>> list() {
        log.info("List articles for administrator");
        return ApiResponse.ok(articleService.adminList());
    }

    @PostMapping
    public ApiResponse<Article> create(@Valid @RequestBody ArticleRequest request) {
        log.info("Create psychology article");
        return ApiResponse.ok(articleService.create(request));
    }

    @PutMapping("/{articleId}")
    public ApiResponse<Article> update(
            @PathVariable Long articleId,
            @Valid @RequestBody ArticleRequest request) {
        log.info("Update psychology article, articleId={}", articleId);
        return ApiResponse.ok(articleService.update(articleId, request));
    }

    /** 草稿转发布。列表里的「发布」按钮走这里，和编辑保存分开，避免误发。 */
    @PostMapping("/{articleId}/publish")
    public ApiResponse<Article> publish(@PathVariable Long articleId) {
        log.info("Publish psychology article, articleId={}", articleId);
        return ApiResponse.ok(articleService.publish(articleId));
    }

    @DeleteMapping("/{articleId}")
    public ApiResponse<Void> delete(@PathVariable Long articleId) {
        log.info("Delete psychology article, articleId={}", articleId);
        articleService.delete(articleId);
        return ApiResponse.ok(null);
    }
}
