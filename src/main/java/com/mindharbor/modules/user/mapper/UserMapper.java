package com.mindharbor.modules.user.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.mindharbor.modules.user.entity.User;
import java.time.Instant;
import java.util.Collection;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;
import java.util.List;
import java.util.Optional;

@Mapper
public interface UserMapper extends BaseMapper<User> {

    /** 按主键查用户，状态校验与各模块的关联展示共用；每个请求都会命中，未加缓存。 */
    @Select("SELECT * FROM users WHERE id = #{id} LIMIT 1")
    Optional<User> findById(Long id);

    /** 按账号（用户名）查；username 有唯一约束，命中即确定唯一的人。 */
    @Select("SELECT * FROM users WHERE username = #{username} LIMIT 1")
    Optional<User> findByUsername(String username);

    /**
     * 批量取账号名，供管理端列表展示。
     *
     * <p>只选 id 与 username：这类展示场景不需要密码哈希等敏感列，不必把整行读进内存。
     */
    @Select("<script>"
            + "SELECT id, username FROM users WHERE id IN "
            + "<foreach item='id' collection='ids' open='(' separator=',' close=')'>#{id}</foreach>"
            + "</script>")
    List<User> findAccountsByIds(@Param("ids") Collection<Long> ids);

    /**
     * 写入登录失败次数与锁定截止时间，成功登录时以 (0, null) 复位。
     *
     * <p>必须显式写 SQL，不能改用 {@code updateById}：MyBatis-Plus 默认跳过 null 字段，
     * 那样成功登录时 {@code locked_until} 根本清不掉，锁定标记会一直留在库里。
     */
    @Update("UPDATE users SET failed_login_attempts = #{attempts}, "
            + "locked_until = #{lockedUntil} "
            + "WHERE id = #{id}")
    int updateLoginFailures(
            @Param("id") Long id,
            @Param("attempts") int attempts,
            @Param("lockedUntil") Instant lockedUntil);

    /**
     * 申请注销：ACTIVE → PENDING_DELETION，记录冷静期起点，暂不改写任何资料。
     * 带原状态条件，避免并发重复申请/覆盖已禁用或已注销状态。
     */
    @Update("UPDATE users SET status = 'PENDING_DELETION', deactivated_at = #{requestedAt} "
            + "WHERE id = #{id} AND status = 'ACTIVE'")
    int requestDeletion(@Param("id") Long id, @Param("requestedAt") Instant requestedAt);

    /**
     * 冷静期内重新登录：取消注销恢复 ACTIVE 并清空申请时间；同时复位登录失败计数，
     * 防止取消注销后仍被此前的失败次数/锁定拖累。
     */
    @Update("UPDATE users SET status = 'ACTIVE', deactivated_at = NULL, "
            + "failed_login_attempts = 0, locked_until = NULL "
            + "WHERE id = #{id} AND status = 'PENDING_DELETION'")
    int cancelDeletion(@Param("id") Long id);

    /**
     * 到期最终注销：只对 PENDING_DELETION 生效，改写身份字段并置为 CLOSED，
     * 清除密码哈希（置不可匹配值 '!'）与全部资料列；业务数据保留但不再与身份关联。
     * 必须显式写 SQL，MyBatis-Plus 的 updateById 会忽略 null 字段，无法清空资料列。
     */
    @Update("UPDATE users SET status = 'CLOSED', username = #{username}, "
            + "nickname = NULL, avatar_url = NULL, gender = NULL, age = NULL, password_hash = '!', "
            + "failed_login_attempts = 0, locked_until = NULL "
            + "WHERE id = #{id} AND status = 'PENDING_DELETION'")
    int finalizeDeletion(@Param("id") Long id, @Param("username") String username);

    /** 找出冷静期已到期的注销申请，供定时任务逐个执行最终匿名化。 */
    @Select("SELECT id FROM users WHERE status = 'PENDING_DELETION' "
            + "AND deactivated_at IS NOT NULL AND deactivated_at <= #{cutoff} "
            + "ORDER BY id LIMIT #{limit}")
    List<Long> findExpiredPendingDeletionIds(
            @Param("cutoff") Instant cutoff,
            @Param("limit") int limit);

    /**
     * 换头像的条件更新：仅当库内头像仍是本次读到的旧值时写入新值。
     * 影响行数为 0 说明另一请求已先改走，调用方据此判定并发冲突。
     *
     * <p>必须用 {@code <=>}（NULL 安全等于）而非 {@code =}：首次上传时 avatar_url 为 NULL，
     * 而 {@code avatar_url = NULL} 恒为 false，会导致第一次上传永远失败。
     *
     * @return 影响行数，0 表示旧值已被其它请求改写
     */
    @Update("UPDATE users SET avatar_url = #{newUrl} "
            + "WHERE id = #{id} AND avatar_url <=> #{expectedOldUrl}")
    int updateAvatarIfUnchanged(
            @Param("id") Long id,
            @Param("newUrl") String newUrl,
            @Param("expectedOldUrl") String expectedOldUrl);

    /**
     * 管理端用户列表的总数。{@code keyword} 为 {@code null} 时统计全表。
     *
     * <p>与 {@link #pageByNickname} 共用同一段 where 条件，两处必须同步修改，
     * 否则总数与实际页内容会对不上（总数说 100 条，翻到最后一页却是空的）。
     */
    @Select("<script>SELECT COUNT(*) FROM users"
            + "<where><if test='keyword != null'>"
            + "nickname LIKE CONCAT('%', #{keyword}, '%')"
            + "</if></where></script>")
    long countByNickname(@Param("keyword") String keyword);

    /**
     * 按创建时间倒序取一页用户，分页在数据库完成。
     *
     * <p>排序追加 {@code id DESC} 作为次序键：{@code created_at} 相同时（批量导入常见）
     * 仅按时间排序的结果在不同页之间不稳定，会出现同一条记录重复出现或被跳过。
     *
     * <p>{@code offset} 声明为 {@code long}：{@code safePage * safeSize} 若以 int 相乘，
     * 页长 100 时 {@code page ≥ 21,474,837} 会先溢出成负数再落到 OFFSET 上。
     */
    @Select("<script>SELECT * FROM users"
            + "<where><if test='keyword != null'>"
            + "nickname LIKE CONCAT('%', #{keyword}, '%')"
            + "</if></where>"
            + " ORDER BY created_at DESC, id DESC"
            + " LIMIT #{limit} OFFSET #{offset}</script>")
    List<User> pageByNickname(
            @Param("keyword") String keyword,
            @Param("limit") int limit,
            @Param("offset") long offset);
}
