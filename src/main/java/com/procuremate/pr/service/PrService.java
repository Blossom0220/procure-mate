package com.procuremate.pr.service;

import com.procuremate.common.api.Money;
import com.procuremate.common.api.PageQuery;
import com.procuremate.common.api.PageResult;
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
import jakarta.persistence.criteria.Predicate;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * 需求申请服务：创建、查询、编辑、提交、审批、取消（docs/05 5.1）。
 *
 * <p>状态机（唯一合法路径）：
 * <pre>
 *   DRAFT ──submit──▶ SUBMITTED ──approve──▶ APPROVED
 *                          └──reject──▶ REJECTED
 *   DRAFT/SUBMITTED/APPROVED ──cancel──▶ CANCELLED
 * </pre>
 * 其它任何迁移都抛 {@code 30001}，并在 {@code data.currentStatus} 里回带当前状态，
 * 让前端可以直接提示而不必再发一次查询。
 *
 * <p>金额口径：{@code amount = round4(qty × estPrice)}，{@code totalAmount = Σ amount}。
 * 明细的 {@code itemCode/itemName/unit} 是建单时的主数据快照，物料后续改名不影响历史单据。
 */
@Service
public class PrService {

    private final PrRequisitionRepository requisitionRepository;
    private final PrLineRepository lineRepository;
    private final MdmItemRepository itemRepository;
    private final MdmUserRepository userRepository;
    private final BizSeqGenerator seqGenerator;

    public PrService(PrRequisitionRepository requisitionRepository,
                     PrLineRepository lineRepository,
                     MdmItemRepository itemRepository,
                     MdmUserRepository userRepository,
                     BizSeqGenerator seqGenerator) {
        this.requisitionRepository = requisitionRepository;
        this.lineRepository = lineRepository;
        this.itemRepository = itemRepository;
        this.userRepository = userRepository;
        this.seqGenerator = seqGenerator;
    }

    // ------------------------------------------------------------------ 查询

    public PageResult<PrView> list(String status, String keyword, String deptCode,
                                   LocalDate from, LocalDate to, PageQuery pageQuery) {
        Page<PrRequisition> page = requisitionRepository.findAll(
                filter(status, keyword, deptCode, from, to),
                PageRequest.of(pageQuery.page() - 1, pageQuery.size(),
                        Sort.by("createdAt").descending().and(Sort.by("id").descending())));

        List<PrRequisition> content = page.getContent();
        if (content.isEmpty()) {
            return PageResult.of(List.of(), page.getTotalElements(), pageQuery.page(), pageQuery.size());
        }
        // 列表页一次性把用户与明细都取出来，避免每行两次查询
        Map<Long, String> names = requesterNames(content.stream()
                .map(PrRequisition::getRequesterId).filter(Objects::nonNull).distinct().toList());
        Map<Long, List<PrLine>> linesByPr = linesOf(content.stream()
                .map(PrRequisition::getId).toList());

        List<PrView> views = content.stream()
                .map(pr -> toView(pr, linesByPr.getOrDefault(pr.getId(), List.of()),
                        names.get(pr.getRequesterId())))
                .toList();
        return PageResult.of(views, page.getTotalElements(), pageQuery.page(), pageQuery.size());
    }

    public PrView detail(Long id) {
        return toView(requireRequisition(id));
    }

    // ------------------------------------------------------------------ 写入

    @Transactional
    public PrView create(PrRequest request, Long requesterId, String defaultDeptCode, String fallbackSource) {
        // 先做无副作用的校验（明细非空、物料可用），再落库，避免写了一半才失败
        requireNonEmptyLines(request.lines());
        List<MdmItem> items = resolveItems(request.lines());
        List<PrLine> lines = buildLines(request.lines(), items);

        PrRequisition pr = new PrRequisition();
        pr.setNo(seqGenerator.next("PR"));
        pr.setRequesterId(requesterId);
        pr.setDeptCode(resolveDeptCode(request.deptCode(), defaultDeptCode));
        pr.setStatus(PrStatus.DRAFT);
        pr.setSource(request.source() == null || request.source().isBlank()
                ? (fallbackSource == null ? "MANUAL" : fallbackSource)
                : request.source().strip().toUpperCase());
        applyHeader(pr, request);
        // total_amount 是 not null 列，必须在第一次 insert 前算好；
        // 行金额不依赖主键，所以可以先建行、汇总、再落单头
        pr.setTotalAmount(sumLines(lines));

        PrRequisition saved = requisitionRepository.save(pr);
        List<PrLine> persisted = persistLines(saved.getId(), lines);
        // 直接用刚写入的 lines 组视图，避免再查一次库（也让"写完即可见"不依赖读事务）
        return toView(saved, persisted, requesterName(requesterId));
    }

    @Transactional
    public PrView update(Long id, PrRequest request) {
        PrRequisition pr = requireRequisition(id);
        requireStatus(pr, PrStatus.DRAFT, "只有草稿可以编辑");
        requireNonEmptyLines(request.lines());
        List<MdmItem> items = resolveItems(request.lines());
        List<PrLine> lines = buildLines(request.lines(), items);

        applyHeader(pr, request);
        pr.setTotalAmount(sumLines(lines));
        PrRequisition saved = requisitionRepository.save(pr);
        lineRepository.deleteByPrId(id);
        List<PrLine> persisted = persistLines(saved.getId(), lines);
        return toView(saved, persisted, requesterName(saved.getRequesterId()));
    }

    @Transactional
    public PrView submit(Long id) {
        PrRequisition pr = requireRequisition(id);
        requireStatus(pr, PrStatus.DRAFT, "只有草稿可以提交");
        // V1 没有数据库级约束阻止空明细，提交前再确认一次
        if (lineRepository.findByPrIdOrderByLineNoAsc(id).isEmpty()) {
            throw new BizException(ErrorCode.PR_LINES_EMPTY, "明细不能为空");
        }
        pr.setStatus(PrStatus.SUBMITTED);
        return toView(requisitionRepository.save(pr));
    }

    @Transactional
    public PrView approve(Long id, PrApproveRequest request) {
        PrRequisition pr = requireRequisition(id);
        requireStatus(pr, PrStatus.SUBMITTED, "只有已提交的单据可以审批");

        String decision = request.decision() == null ? "" : request.decision().strip().toUpperCase();
        if (PrStatus.DECISION_REJECT.equals(decision)
                && (request.comment() == null || request.comment().isBlank())) {
            throw new BizException(ErrorCode.REJECT_COMMENT_REQUIRED, "驳回必须填写意见");
        }
        if (PrStatus.DECISION_APPROVE.equals(decision)) {
            pr.setStatus(PrStatus.APPROVED);
        } else if (PrStatus.DECISION_REJECT.equals(decision)) {
            pr.setStatus(PrStatus.REJECTED);
        } else {
            throw new BizException(ErrorCode.PARAM_INVALID, "decision 只能是 APPROVE 或 REJECT");
        }

        // 审批意见追加到备注尾部保留历史（V1 没有独立审批记录表，审计日志里另有一条）
        if (request.comment() != null && !request.comment().isBlank()) {
            String merged = "[" + decision + "] " + request.comment().strip();
            pr.setRemark(pr.getRemark() == null || pr.getRemark().isBlank()
                    ? truncate(merged, 500)
                    : truncate(pr.getRemark() + " | " + merged, 500));
        }
        return toView(requisitionRepository.save(pr));
    }

    @Transactional
    public PrView cancel(Long id) {
        PrRequisition pr = requireRequisition(id);
        String status = pr.getStatus();
        if (!PrStatus.DRAFT.equals(status) && !PrStatus.SUBMITTED.equals(status)
                && !PrStatus.APPROVED.equals(status)) {
            throw statusConflict(pr);
        }
        pr.setStatus(PrStatus.CANCELLED);
        return toView(requisitionRepository.save(pr));
    }

    // ------------------------------------------------------------------ 供下游模块

    /** 把 PR 推进到指定状态，供 sourcing/po 模块在各自事务内调用。 */
    @Transactional
    public void transit(Long id, String expectedFrom, String to) {
        PrRequisition pr = requireRequisition(id);
        if (expectedFrom != null && !expectedFrom.equals(pr.getStatus())) {
            throw statusConflict(pr);
        }
        pr.setStatus(to);
        requisitionRepository.save(pr);
    }

    /** 下游生成询价行/订单行时需要的单据快照。 */
    public record Snapshot(PrRequisition requisition, List<PrLine> lines) {
    }

    public Snapshot snapshot(Long id) {
        PrRequisition pr = requireRequisition(id);
        return new Snapshot(pr, lineRepository.findByPrIdOrderByLineNoAsc(id));
    }

    // ------------------------------------------------------------------ 内部

    private Specification<PrRequisition> filter(String status, String keyword, String deptCode,
                                                LocalDate from, LocalDate to) {
        return (root, query, cb) -> {
            List<Predicate> predicates = new ArrayList<>();
            if (status != null && !status.isBlank()) {
                predicates.add(cb.equal(root.get("status"), status.strip().toUpperCase()));
            }
            if (deptCode != null && !deptCode.isBlank()) {
                predicates.add(cb.equal(root.get("deptCode"), deptCode));
            }
            if (keyword != null && !keyword.isBlank()) {
                String like = "%" + keyword.strip().toLowerCase() + "%";
                predicates.add(cb.or(
                        cb.like(cb.lower(root.get("no")), like),
                        cb.like(cb.lower(root.get("remark")), like)));
            }
            if (from != null) {
                predicates.add(cb.greaterThanOrEqualTo(root.get("createdAt"), from.atStartOfDay()));
            }
            if (to != null) {
                // 含当天：用 < to+1 天，避免 23:59:59 的漏单
                predicates.add(cb.lessThan(root.get("createdAt"), to.plusDays(1).atStartOfDay()));
            }
            return cb.and(predicates.toArray(new Predicate[0]));
        };
    }

    private PrRequisition requireRequisition(Long id) {
        return requisitionRepository.findById(id)
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "需求申请不存在：" + id));
    }

    /** 状态不符时统一抛 30001，并把当前状态放进 data 供前端提示。 */
    private void requireStatus(PrRequisition pr, String expected, String message) {
        if (!expected.equals(pr.getStatus())) {
            throw new BizException(ErrorCode.PR_STATUS_INVALID, message,
                    Map.of("currentStatus", pr.getStatus()));
        }
    }

    private BizException statusConflict(PrRequisition pr) {
        return new BizException(ErrorCode.PR_STATUS_INVALID, "当前状态不允许该操作",
                Map.of("currentStatus", pr.getStatus()));
    }

    private void applyHeader(PrRequisition pr, PrRequest request) {
        pr.setExpectDate(request.expectDate());
        pr.setRemark(request.remark());
    }

    private String resolveDeptCode(String requested, String fallback) {
        String dept = requested != null && !requested.isBlank() ? requested.strip() : fallback;
        if (dept == null || dept.isBlank()) {
            throw new BizException(ErrorCode.PARAM_INVALID, "部门编码不能为空");
        }
        return dept;
    }

    private void requireNonEmptyLines(List<PrRequest.PrLineRequest> requests) {
        if (requests == null || requests.isEmpty()) {
            throw new BizException(ErrorCode.PR_LINES_EMPTY, "明细不能为空");
        }
    }

    /** 逐行解析物料；任何一行不可用都在写库前抛出 30003。 */
    private List<MdmItem> resolveItems(List<PrRequest.PrLineRequest> requests) {
        return requests.stream().map(req -> requireAvailableItem(req.itemCode())).toList();
    }

    /**
     * 按请求顺序构建明细实体（不落库，也不需要主键）。
     *
     * <p>单价缺省按 0 处理；{@code itemName}/{@code unit} 取主数据快照，
     * 物料后续改名不影响已建单据。
     */
    private List<PrLine> buildLines(List<PrRequest.PrLineRequest> requests, List<MdmItem> items) {
        List<PrLine> lines = new ArrayList<>(requests.size());
        int lineNo = 1;
        for (int i = 0; i < requests.size(); i++) {
            PrRequest.PrLineRequest req = requests.get(i);
            MdmItem item = items.get(i);
            BigDecimal qty = parsePositive(req.qty(), "数量必须大于 0");
            BigDecimal estPrice = req.estPrice() == null || req.estPrice().isBlank()
                    ? BigDecimal.ZERO : parseNonNegative(req.estPrice());

            PrLine line = new PrLine();
            line.setLineNo(lineNo++);
            line.setItemId(item.getId());
            line.setItemCode(item.getCode());
            line.setItemName(item.getName());
            line.setQty(Money.of(qty));
            line.setUnit(item.getUnit());
            line.setEstPrice(Money.of(estPrice));
            line.setAmount(Money.multiply(estPrice, qty));
            line.setRemark(req.remark());
            lines.add(line);
        }
        return lines;
    }

    /**
     * 绑定单头主键后批量插入。
     *
     * <p>编辑走"先删后插"整单替换，而不是逐行 diff：明细没有稳定业务键
     * （{@code line_no} 会重排），diff 反而容易撞 {@code uk_pr_line}。
     */
    private List<PrLine> persistLines(Long prId, List<PrLine> lines) {
        lines.forEach(line -> line.setPrId(prId));
        return lineRepository.saveAll(lines);
    }

    private MdmItem requireAvailableItem(String itemCode) {
        MdmItem item = itemRepository.findByCode(itemCode)
                .orElseThrow(() -> new BizException(ErrorCode.ITEM_NOT_AVAILABLE,
                        "物料不存在或已停用：" + itemCode));
        if (!Boolean.TRUE.equals(item.getIsEnabled())) {
            throw new BizException(ErrorCode.ITEM_NOT_AVAILABLE, "物料不存在或已停用：" + itemCode);
        }
        return item;
    }

    private BigDecimal sumLines(List<PrLine> lines) {
        return lines.stream()
                .map(PrLine::getAmount)
                .filter(Objects::nonNull)
                .reduce(BigDecimal.ZERO, BigDecimal::add)
                .setScale(Money.SCALE, RoundingMode.HALF_UP);
    }

    private PrView toView(PrRequisition pr) {
        return toView(pr, lineRepository.findByPrIdOrderByLineNoAsc(pr.getId()),
                requesterName(pr.getRequesterId()));
    }

    private String requesterName(Long requesterId) {
        return requesterId == null ? null
                : userRepository.findById(requesterId).map(MdmUser::getRealName).orElse(null);
    }

    private PrView toView(PrRequisition pr, List<PrLine> lines, String requesterName) {
        List<PrView.PrLineView> lineViews = lines.stream()
                .sorted(Comparator.comparing(PrLine::getLineNo))
                .map(l -> new PrView.PrLineView(l.getLineNo(), l.getItemId(), l.getItemCode(),
                        l.getItemName(), Money.of(l.getQty()), l.getUnit(),
                        Money.of(l.getEstPrice()), Money.of(l.getAmount()), l.getRemark()))
                .toList();
        return new PrView(pr.getId(), pr.getNo(), pr.getDeptCode(), pr.getRequesterId(),
                requesterName, pr.getStatus(), pr.getExpectDate(), Money.of(pr.getTotalAmount()),
                pr.getSource(), pr.getRemark(), pr.getCreatedAt(), pr.getVersion(), lineViews);
    }

    /** 批量按 prId 取明细，列表页用一次查询替代 N 次。 */
    private Map<Long, List<PrLine>> linesOf(List<Long> prIds) {
        Map<Long, List<PrLine>> grouped = new HashMap<>();
        if (prIds.isEmpty()) {
            return grouped;
        }
        for (PrLine line : lineRepository.findByPrIdInOrderByPrIdAscLineNoAsc(prIds)) {
            grouped.computeIfAbsent(line.getPrId(), k -> new ArrayList<>()).add(line);
        }
        return grouped;
    }

    private Map<Long, String> requesterNames(List<Long> userIds) {
        Map<Long, String> names = new HashMap<>();
        if (userIds.isEmpty()) {
            return names;
        }
        for (MdmUser user : userRepository.findAllById(userIds)) {
            names.put(user.getId(), user.getRealName());
        }
        return names;
    }

    private static BigDecimal parsePositive(String raw, String message) {
        BigDecimal value = parse(raw, message);
        if (value.signum() <= 0) {
            throw new BizException(ErrorCode.PARAM_INVALID, message);
        }
        return value;
    }

    private static BigDecimal parseNonNegative(String raw) {
        BigDecimal value = parse(raw, "单价不能为负");
        if (value.signum() < 0) {
            throw new BizException(ErrorCode.PARAM_INVALID, "单价不能为负");
        }
        return value;
    }

    private static BigDecimal parse(String raw, String message) {
        try {
            return new BigDecimal(raw == null ? "" : raw.strip());
        } catch (NumberFormatException e) {
            throw new BizException(ErrorCode.PARAM_INVALID, message);
        }
    }

    private static String truncate(String value, int max) {
        return value.length() <= max ? value : value.substring(0, max);
    }
}
