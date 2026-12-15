package com.mindharbor.modules.assessment.service.impl;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.mindharbor.common.ResourceNotFoundException;
import com.mindharbor.modules.admin.entity.AdminOperationLog;
import com.mindharbor.modules.admin.service.AdminOperationLogService;
import com.mindharbor.modules.assessment.dto.ScaleRequest;
import com.mindharbor.modules.assessment.entity.AssessmentScale;
import com.mindharbor.modules.assessment.mapper.AssessmentScaleMapper;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 量表基本信息新增/编辑也要写审计。
 *
 * <p>原先 {@code AssessmentServiceImpl} 只有发布、删除、替换题目三处调用
 * {@code adminOperationLogService.record}，新增量表与编辑名称/场景/简介完全不留痕，
 * 出事后查不到是谁改了基本信息。这里把这两个出口钉住。
 */
@DisplayName("测评量表基本信息审计")
class AssessmentServiceImplScaleAuditTest {

    private static final long NEW_ID = 77L;

    private final List<Object[]> logCalls = new ArrayList<>();

    private AssessmentScale inserted;

    private AssessmentScale updated;

    /** 模拟库中已有的量表；置 null 表示查不到。 */
    private AssessmentScale existing;

    @Test
    @DisplayName("新增量表：落库成功后写 SCALE 审计")
    void createWritesAuditLog() {
        AssessmentScale scale = service().create(request("PHQ-9 抑郁自评量表", "情绪低落", "共 9 题"));

        assertEquals(Long.valueOf(NEW_ID), scale.getId());
        assertEquals("PHQ-9 抑郁自评量表", inserted.getName());
        assertEquals(Boolean.FALSE, inserted.getPublished(), "新增量表默认未发布");
        assertEquals(1, logCalls.size());
        assertEquals(AdminOperationLog.Type.SCALE, logCalls.get(0)[0]);
        assertEquals("assessment_scale", logCalls.get(0)[1]);
        assertEquals(Long.valueOf(NEW_ID), logCalls.get(0)[2]);
        assertEquals("新增量表", logCalls.get(0)[3]);
    }

    @Test
    @DisplayName("编辑量表基本信息：写 SCALE 审计，目标为被改的量表编号")
    void updateWritesAuditLog() {
        existing = scale(5L, "旧名称", "旧场景", "旧简介");

        service().update(5L, request("新名称", "新场景", "新简介"));

        assertEquals("新名称", updated.getName());
        assertEquals("新场景", updated.getApplicableScene());
        assertEquals("新简介", updated.getDescription());
        assertEquals(1, logCalls.size());
        assertEquals(AdminOperationLog.Type.SCALE, logCalls.get(0)[0]);
        assertEquals("assessment_scale", logCalls.get(0)[1]);
        assertEquals(Long.valueOf(5L), logCalls.get(0)[2]);
        assertEquals("编辑量表基本信息", logCalls.get(0)[3]);
    }

    @Test
    @DisplayName("编辑不存在的量表：抛 404 且不写审计")
    void updateMissingWritesNoLog() {
        existing = null;

        assertThrows(ResourceNotFoundException.class,
                () -> service().update(99L, request("x", "y", "z")));
        assertTrue(logCalls.isEmpty(), "没有真正更新成功时不能留下编辑日志");
    }

    private static ScaleRequest request(String name, String scene, String description) {
        ScaleRequest request = new ScaleRequest();
        request.setName(name);
        request.setApplicableScene(scene);
        request.setDescription(description);
        return request;
    }

    private static AssessmentScale scale(Long id, String name, String scene, String description) {
        AssessmentScale scale = new AssessmentScale();
        scale.setId(id);
        scale.setName(name);
        scale.setApplicableScene(scene);
        scale.setDescription(description);
        return scale;
    }

    private AssessmentServiceImpl service() {
        AssessmentScaleMapper scaleMapper = (AssessmentScaleMapper) Proxy.newProxyInstance(
                AssessmentScaleMapper.class.getClassLoader(),
                new Class<?>[] {AssessmentScaleMapper.class},
                (proxy, method, args) -> {
                    if (method.getDeclaringClass() == Object.class) {
                        return null;
                    }
                    return switch (method.getName()) {
                        case "insert" -> {
                            inserted = (AssessmentScale) args[0];
                            inserted.setId(NEW_ID);
                            yield 1;
                        }
                        case "findById" -> Optional.ofNullable(
                                existing != null && existing.getId().equals(args[0]) ? existing : null);
                        case "updateById" -> {
                            updated = (AssessmentScale) args[0];
                            yield 1;
                        }
                        default -> throw new UnsupportedOperationException(method.getName());
                    };
                });
        AdminOperationLogService logs = (AdminOperationLogService) Proxy.newProxyInstance(
                AdminOperationLogService.class.getClassLoader(),
                new Class<?>[] {AdminOperationLogService.class},
                (proxy, method, args) -> {
                    if (method.getDeclaringClass() == Object.class) {
                        return null;
                    }
                    if ("record".equals(method.getName())) {
                        logCalls.add(new Object[] {args[0], args[1], args[2], args[3]});
                        return null;
                    }
                    throw new UnsupportedOperationException(method.getName());
                });
        // 新增/编辑路径只用 scaleMapper 与日志服务，其余依赖传 null 即可
        return new AssessmentServiceImpl(
                scaleMapper, null, null, null, null, null, logs, null, null, null, null, 70D);
    }
}
