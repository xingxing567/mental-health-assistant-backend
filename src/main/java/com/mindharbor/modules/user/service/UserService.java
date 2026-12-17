package com.mindharbor.modules.user.service;

import com.mindharbor.common.PageResult;
import com.mindharbor.common.storage.AvatarContent;
import com.mindharbor.modules.user.dto.LoginRequest;
import com.mindharbor.modules.user.dto.RegisterRequest;
import com.mindharbor.modules.user.dto.PasswordUpdateRequest;
import com.mindharbor.modules.user.dto.ProfileUpdateRequest;
import com.mindharbor.modules.user.dto.UserStatusRequest;
import com.mindharbor.modules.user.vo.UserVO;
import org.springframework.web.multipart.MultipartFile;

public interface UserService {

    UserVO register(RegisterRequest request);

    UserVO login(LoginRequest request);

    UserVO current();

    UserVO updateProfile(ProfileUpdateRequest request);

    UserVO updateAvatar(MultipartFile file);

    /** 读取头像文件；文件名非法或文件不存在都按不存在处理，供代理转发使用。 */
    AvatarContent loadAvatar(String filename);

    void updatePassword(PasswordUpdateRequest request);

    /** 申请注销当前账号：进入 7 天冷静期，期间重新登录即可取消，暂不清除资料。 */
    void deactivate();

    /**
     * 到期执行注销：把 PENDING_DELETION 账号匿名化为 CLOSED，并清理密码、助手形象与头像文件。
     * 只处理仍处于 PENDING_DELETION 的账号；其它状态返回 false 且不做任何修改。
     */
    boolean finalizeDeletion(Long userId);

    PageResult<UserVO> listUsers(int page, int size, String nickname);

    UserVO updateStatus(Long userId, UserStatusRequest request);
}
