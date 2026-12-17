package com.mindharbor.modules.user.vo;

import lombok.AllArgsConstructor;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
public class UserVO {

    private Long id;

    private String username;

    private String nickname;

    private String avatarUrl;

    private String gender;

    private Integer age;

    private String role;

    private String status;

    /** 仅登录响应使用：本次登录取消了一条冷静期内的注销申请，前端据此提示。 */
    private boolean deletionCancelled;
}
