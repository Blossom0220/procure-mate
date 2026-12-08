package com.procuremate.pr.service;

import com.procuremate.common.api.Money;
import com.procuremate.common.api.PageQuery;
import com.procuremate.common.error.BizException;
import com.procuremate.common.error.ErrorCode;
import com.procuremate.mdm.domain.MdmItem;
import com.procuremate.mdm.domain.MdmUser;
import com.procuremate.mdm.infra.MdmItemRepository;
import com.procuremate.mdm.infra.MdmUserRepository;
import com.procuremate.platform.seq.BizSeqGenerator;
import com.procuremate.pr.api.dto.PrApproveRequest;
import com.procuremate.pr.api.dto.PrRequest;
import com.procuremate.pr.api.dto.PrView;
import com.procuremate.pr.domain.PrLine;
import com.procuremate.pr.domain.PrRequisition;
import com.procuremate.pr.domain.PrStatus;
import com.procuremate.pr.infra.PrLineRepository;
import com.procuremate.pr.infra.PrRequisitionRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.jpa.domain.Specification;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 需求申请服务单测：状态机、金额口径、错误码。
 *
 * <p>只覆盖服务层的分支逻辑，SQL 与事务边界靠端到端脚本验证。
 */
@Tag("unit")
@ExtendWith(MockitoExtension.class)
class PrServiceTest {

    @Mock
    private PrRequisitionRepository requisitionRepository;
    @Mock
    private PrLineRepository lineRepository;
    @Mock
    private MdmItemRepository itemRepository;
    @Mock
    private MdmUserRepository userRepository;
    @Mock
    private BizSeqGenerator seqGenerator;

    @InjectMocks
    private PrService prService;

    private MdmItem capacitor;

    @BeforeEach
    void setUp() {
        capacitor = new MdmItem();
        capacitor.setId(11L);
        capacitor.setCode("CAP-0402-10UF-25V");
        capacitor.setName("贴片电容 10uF 25V 0402");
        capacitor.setUnit("PCS");
        capacitor.setCategoryCode("ELEC.PASSIVE.CAP");
        capacitor.setSafetyStock(BigDecimal.ZERO);
        capacitor.setIsEnabled(true);
    }

    // ---------------------------------------------------------------- 创建

    @Test
    @DisplayName("创建草稿：单号由序列器生成，行金额 = 数量 × 单价，总额为行之和")
    void createComputesAmounts() {
        when(seqGenerator.next("PR")).thenReturn("PR2026120001");
        when(requisitionRepository.save(any(PrRequisition.class))).thenAnswer(inv -> {
            PrRequisition pr = inv.getArgument(0);
            if (pr.getId() == null) {
                pr.setId(101L);
            }
            pr.setVersion(0);
            return pr;
        });
        when(itemRepository.findByCode("CAP-0402-10UF-25V")).thenReturn(Optional.of(capacitor));
        when(lineRepository.saveAll(anyList())).thenAnswer(inv -> inv.getArgument(0));

        PrView view = prService.create(request("200", "0.0850"), 3L, "D04", "MANUAL");

        assertThat(view.no()).isEqualTo("PR2026120001");
        assertThat(view.status()).isEqualTo(PrStatus.DRAFT);
        assertThat(view.source()).isEqualTo("MANUAL");
        assertThat(view.totalAmount()).isEqualByComparingTo("17.0000");
        assertThat(view.version()).isZero();

        ArgumentCaptor<List<PrLine>> captor = ArgumentCaptor.captor();
        verify(lineRepository).saveAll(captor.capture());
        PrLine line = captor.getValue().get(0);
        assertThat(line.getLineNo()).isEqualTo(1);
        assertThat(line.getItemName()).isEqualTo("贴片电容 10uF 25V 0402");
        assertThat(line.getUnit()).isEqualTo("PCS");
        assertThat(line.getAmount()).isEqualByComparingTo("17.0000");
    }

    @Test
    @DisplayName("创建时不传部门，回退到登录用户部门")
    void createFallsBackToUserDept() {
        when(seqGenerator.next("PR")).thenReturn("PR2026120002");
        when(requisitionRepository.save(any(PrRequisition.class))).thenAnswer(inv -> {
            PrRequisition pr = inv.getArgument(0);
            pr.setId(102L);
            return pr;
        });
        when(itemRepository.findByCode(anyString())).thenReturn(Optional.of(capacitor));
        when(lineRepository.saveAll(anyList())).thenAnswer(inv -> inv.getArgument(0));

        PrView view = prService.create(requestWithDept(null, "3", "1"), 3L, "D04", null);

        assertThat(view.deptCode()).isEqualTo("D04");
    }

    @Test
    @DisplayName("物料不存在或已停用抛 30003")
    void createRejectsUnavailableItem() {
        capacitor.setIsEnabled(false);
        when(itemRepository.findByCode("CAP-0402-10UF-25V")).thenReturn(Optional.of(capacitor));

        assertThatThrownBy(() -> prService.create(request("1", "1"), 3L, "D04", "MANUAL"))
                .isInstanceOfSatisfying(BizException.class,
                        e -> assertThat(e.getErrorCode()).isEqualTo(ErrorCode.ITEM_NOT_AVAILABLE));
    }

    @Test
    @DisplayName("空明细抛 30002")
    void createRejectsEmptyLines() {
        PrRequest empty = new PrRequest("D04", LocalDate.now(), null, "MANUAL", List.of());
        assertThatThrownBy(() -> prService.create(empty, 3L, "D04", "MANUAL"))
                .isInstanceOfSatisfying(BizException.class,
                        e -> assertThat(e.getErrorCode()).isEqualTo(ErrorCode.PR_LINES_EMPTY));
    }

    @Test
    @DisplayName("数量为 0 或负数抛 10001")
    void createRejectsNonPositiveQty() {
        when(itemRepository.findByCode(anyString())).thenReturn(Optional.of(capacitor));

        assertThatThrownBy(() -> prService.create(request("0", "1"), 3L, "D04", "MANUAL"))
                .isInstanceOfSatisfying(BizException.class,
                        e -> assertThat(e.getErrorCode()).isEqualTo(ErrorCode.PARAM_INVALID));
        assertThatThrownBy(() -> prService.create(request("-5", "1"), 3L, "D04", "MANUAL"))
                .isInstanceOfSatisfying(BizException.class,
                        e -> assertThat(e.getErrorCode()).isEqualTo(ErrorCode.PARAM_INVALID));
    }

    // ---------------------------------------------------------------- 编辑

    @Test
    @DisplayName("只有 DRAFT 可以编辑，非草稿抛 30001 并回带 currentStatus")
    void updateRequiresDraft() {
        PrRequisition pr = requisition(101L, PrStatus.SUBMITTED);
        when(requisitionRepository.findById(101L)).thenReturn(Optional.of(pr));

        assertThatThrownBy(() -> prService.update(101L, request("1", "1")))
                .isInstanceOfSatisfying(BizException.class, e -> {
                    assertThat(e.getErrorCode()).isEqualTo(ErrorCode.PR_STATUS_INVALID);
                    assertThat(e.getData()).isEqualTo(Map.of("currentStatus", PrStatus.SUBMITTED));
                });
        verify(lineRepository, never()).deleteByPrId(anyLong());
    }

    // ---------------------------------------------------------------- 状态机

    @Test
    @DisplayName("提交：DRAFT → SUBMITTED")
    void submitFromDraft() {
        PrRequisition pr = requisition(101L, PrStatus.DRAFT);
        when(requisitionRepository.findById(101L)).thenReturn(Optional.of(pr));
        when(lineRepository.findByPrIdOrderByLineNoAsc(101L)).thenReturn(List.of(line(101L, 1)));
        when(requisitionRepository.save(pr)).thenReturn(pr);
        when(userRepository.findById(3L)).thenReturn(Optional.of(user(3L, "李明")));

        PrView view = prService.submit(101L);

        assertThat(view.status()).isEqualTo(PrStatus.SUBMITTED);
    }

    @Test
    @DisplayName("提交时明细为空抛 30002")
    void submitRejectsEmptyLines() {
        PrRequisition pr = requisition(101L, PrStatus.DRAFT);
        when(requisitionRepository.findById(101L)).thenReturn(Optional.of(pr));
        when(lineRepository.findByPrIdOrderByLineNoAsc(101L)).thenReturn(List.of());

        assertThatThrownBy(() -> prService.submit(101L))
                .isInstanceOfSatisfying(BizException.class,
                        e -> assertThat(e.getErrorCode()).isEqualTo(ErrorCode.PR_LINES_EMPTY));
    }

    @Test
    @DisplayName("重复提交抛 30001")
    void submitTwiceConflicts() {
        PrRequisition pr = requisition(101L, PrStatus.SUBMITTED);
        when(requisitionRepository.findById(101L)).thenReturn(Optional.of(pr));

        assertThatThrownBy(() -> prService.submit(101L))
                .isInstanceOfSatisfying(BizException.class,
                        e -> assertThat(e.getErrorCode()).isEqualTo(ErrorCode.PR_STATUS_INVALID));
    }

    @Test
    @DisplayName("审批通过：SUBMITTED → APPROVED，并把意见追加进备注")
    void approveMarksApproved() {
        PrRequisition pr = requisition(101L, PrStatus.SUBMITTED);
        pr.setRemark("产线换型备料");
        when(requisitionRepository.findById(101L)).thenReturn(Optional.of(pr));
        when(requisitionRepository.save(pr)).thenReturn(pr);
        when(lineRepository.findByPrIdOrderByLineNoAsc(101L)).thenReturn(List.of(line(101L, 1)));
        when(userRepository.findById(3L)).thenReturn(Optional.of(user(3L, "李明")));

        PrView view = prService.approve(101L, new PrApproveRequest("APPROVE", "同意"));

        assertThat(view.status()).isEqualTo(PrStatus.APPROVED);
        assertThat(view.remark()).isEqualTo("产线换型备料 | [APPROVE] 同意");
    }

    @Test
    @DisplayName("驳回必须填意见，否则 30004")
    void rejectRequiresComment() {
        PrRequisition pr = requisition(101L, PrStatus.SUBMITTED);
        when(requisitionRepository.findById(101L)).thenReturn(Optional.of(pr));

        assertThatThrownBy(() -> prService.approve(101L, new PrApproveRequest("REJECT", "  ")))
                .isInstanceOfSatisfying(BizException.class,
                        e -> assertThat(e.getErrorCode()).isEqualTo(ErrorCode.REJECT_COMMENT_REQUIRED));
    }

    @Test
    @DisplayName("驳回：SUBMITTED → REJECTED")
    void rejectMarksRejected() {
        PrRequisition pr = requisition(101L, PrStatus.SUBMITTED);
        when(requisitionRepository.findById(101L)).thenReturn(Optional.of(pr));
        when(requisitionRepository.save(pr)).thenReturn(pr);
        when(lineRepository.findByPrIdOrderByLineNoAsc(101L)).thenReturn(List.of(line(101L, 1)));
        when(userRepository.findById(3L)).thenReturn(Optional.of(user(3L, "李明")));

        PrView view = prService.approve(101L, new PrApproveRequest("REJECT", "预算不足"));

        assertThat(view.status()).isEqualTo(PrStatus.REJECTED);
        assertThat(view.remark()).isEqualTo("[REJECT] 预算不足");
    }

    @Test
    @DisplayName("非法 decision 抛 10001")
    void approveRejectsUnknownDecision() {
        PrRequisition pr = requisition(101L, PrStatus.SUBMITTED);
        when(requisitionRepository.findById(101L)).thenReturn(Optional.of(pr));

        assertThatThrownBy(() -> prService.approve(101L, new PrApproveRequest("MAYBE", null)))
                .isInstanceOfSatisfying(BizException.class,
                        e -> assertThat(e.getErrorCode()).isEqualTo(ErrorCode.PARAM_INVALID));
    }

    @Test
    @DisplayName("草稿审批抛 30001")
    void approveRequiresSubmitted() {
        PrRequisition pr = requisition(101L, PrStatus.DRAFT);
        when(requisitionRepository.findById(101L)).thenReturn(Optional.of(pr));

        assertThatThrownBy(() -> prService.approve(101L, new PrApproveRequest("APPROVE", null)))
                .isInstanceOfSatisfying(BizException.class, e -> {
                    assertThat(e.getErrorCode()).isEqualTo(ErrorCode.PR_STATUS_INVALID);
                    assertThat(e.getData()).isEqualTo(Map.of("currentStatus", PrStatus.DRAFT));
                });
    }

    @Test
    @DisplayName("取消：DRAFT/SUBMITTED/APPROVED 均可，其余状态抛 30001")
    void cancelAllowedStates() {
        for (String status : List.of(PrStatus.DRAFT, PrStatus.SUBMITTED, PrStatus.APPROVED)) {
            PrRequisition pr = requisition(101L, status);
            when(requisitionRepository.findById(101L)).thenReturn(Optional.of(pr));
            when(requisitionRepository.save(pr)).thenReturn(pr);
            when(lineRepository.findByPrIdOrderByLineNoAsc(101L)).thenReturn(List.of());
            when(userRepository.findById(3L)).thenReturn(Optional.of(user(3L, "李明")));

            assertThat(prService.cancel(101L).status()).isEqualTo(PrStatus.CANCELLED);
        }

        PrRequisition ordered = requisition(101L, PrStatus.ORDERED);
        when(requisitionRepository.findById(101L)).thenReturn(Optional.of(ordered));
        assertThatThrownBy(() -> prService.cancel(101L))
                .isInstanceOfSatisfying(BizException.class,
                        e -> assertThat(e.getErrorCode()).isEqualTo(ErrorCode.PR_STATUS_INVALID));
    }

    // ---------------------------------------------------------------- 查询

    @Test
    @DisplayName("详情带出需求人姓名与明细")
    void detailIncludesRequesterNameAndLines() {
        PrRequisition pr = requisition(101L, PrStatus.SUBMITTED);
        pr.setTotalAmount(new BigDecimal("17.0000"));
        when(requisitionRepository.findById(101L)).thenReturn(Optional.of(pr));
        when(userRepository.findById(3L)).thenReturn(Optional.of(user(3L, "李明")));
        when(lineRepository.findByPrIdOrderByLineNoAsc(101L)).thenReturn(List.of(line(101L, 1)));

        PrView view = prService.detail(101L);

        assertThat(view.requesterName()).isEqualTo("李明");
        assertThat(view.lines()).hasSize(1);
        assertThat(view.lines().get(0).itemCode()).isEqualTo("CAP-0402-10UF-25V");
        assertThat(view.lines().get(0).amount()).isEqualByComparingTo("17.0000");
    }

    @Test
    @DisplayName("单据不存在抛 10004")
    void detailMissingThrowsNotFound() {
        when(requisitionRepository.findById(999L)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> prService.detail(999L))
                .isInstanceOfSatisfying(BizException.class,
                        e -> assertThat(e.getErrorCode()).isEqualTo(ErrorCode.NOT_FOUND));
    }

    @Test
    @DisplayName("列表空页不触发明细查询")
    void listEmptySkipsLines() {
        Page<PrRequisition> empty = new PageImpl<>(List.of(), PageRequest.of(0, 20), 0);
        when(requisitionRepository.findAll(any(Specification.class), any(PageRequest.class)))
                .thenReturn(empty);

        var result = prService.list(null, null, null, null, null, PageQuery.of(1, 20));

        assertThat(result.total()).isZero();
        assertThat(result.items()).isEmpty();
        verify(lineRepository, never()).findByPrIdInOrderByPrIdAscLineNoAsc(anyList());
    }

    @Test
    @DisplayName("列表一次取明细与需求人，避免 N+1")
    void listBatchesRelatedQueries() {
        PrRequisition a = requisition(101L, PrStatus.DRAFT);
        PrRequisition b = requisition(102L, PrStatus.SUBMITTED);
        Page<PrRequisition> page = new PageImpl<>(List.of(a, b), PageRequest.of(0, 20), 2);
        when(requisitionRepository.findAll(any(Specification.class), any(PageRequest.class)))
                .thenReturn(page);
        when(lineRepository.findByPrIdInOrderByPrIdAscLineNoAsc(List.of(101L, 102L)))
                .thenReturn(List.of(line(101L, 1), line(102L, 1)));
        when(userRepository.findAllById(List.of(3L)))
                .thenReturn(List.of(user(3L, "李明")));

        var result = prService.list(null, null, null, null, null, PageQuery.of(1, 20));

        assertThat(result.total()).isEqualTo(2);
        assertThat(result.items()).allSatisfy(v -> assertThat(v.requesterName()).isEqualTo("李明"));
    }

    // ---------------------------------------------------------------- 下游接口

    @Test
    @DisplayName("transit 校验前置状态")
    void transitChecksExpectedState() {
        PrRequisition pr = requisition(101L, PrStatus.DRAFT);
        when(requisitionRepository.findById(101L)).thenReturn(Optional.of(pr));

        assertThatThrownBy(() -> prService.transit(101L, PrStatus.APPROVED, PrStatus.SOURCING))
                .isInstanceOfSatisfying(BizException.class,
                        e -> assertThat(e.getErrorCode()).isEqualTo(ErrorCode.PR_STATUS_INVALID));
    }

    // ---------------------------------------------------------------- 工具

    private PrRequest request(String qty, String estPrice) {
        return requestWithDept("D04", qty, estPrice);
    }

    private PrRequest requestWithDept(String deptCode, String qty, String estPrice) {
        return new PrRequest(deptCode, LocalDate.of(2026, 12, 31), "产线换型备料", "MANUAL",
                List.of(new PrRequest.PrLineRequest("CAP-0402-10UF-25V", qty, estPrice, null)));
    }

    private PrRequisition requisition(Long id, String status) {
        PrRequisition pr = new PrRequisition();
        pr.setId(id);
        pr.setNo("PR2026120001");
        pr.setDeptCode("D04");
        pr.setRequesterId(3L);
        pr.setStatus(status);
        pr.setExpectDate(LocalDate.of(2026, 12, 31));
        pr.setTotalAmount(Money.of(BigDecimal.ZERO));
        pr.setSource("MANUAL");
        pr.setVersion(0);
        return pr;
    }

    private PrLine line(Long prId, int lineNo) {
        PrLine line = new PrLine();
        line.setId((long) lineNo);
        line.setPrId(prId);
        line.setLineNo(lineNo);
        line.setItemId(11L);
        line.setItemCode("CAP-0402-10UF-25V");
        line.setItemName("贴片电容 10uF 25V 0402");
        line.setQty(new BigDecimal("200.0000"));
        line.setUnit("PCS");
        line.setEstPrice(new BigDecimal("0.0850"));
        line.setAmount(new BigDecimal("17.0000"));
        return line;
    }

    private MdmUser user(Long id, String realName) {
        MdmUser user = new MdmUser();
        user.setId(id);
        user.setRealName(realName);
        user.setUsername("buyer01");
        return user;
    }
}
