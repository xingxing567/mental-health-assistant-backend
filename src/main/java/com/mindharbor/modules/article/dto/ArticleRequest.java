package com.mindharbor.modules.article.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

@Getter
@Setter
@NoArgsConstructor
public class ArticleRequest {
    @NotBlank
    @Size(max = 200)
    private String title;

    @Size(max = 500)
    private String summary;

    @NotBlank
    @Size(max = 200000)
    private String content;

    /** 发布状态：新建时不传按草稿处理，只有 PUBLISHED 才会对用户可见。 */
    @Pattern(regexp = "DRAFT|PUBLISHED", message = "状态只能是 DRAFT 或 PUBLISHED")
    private String status;
}
