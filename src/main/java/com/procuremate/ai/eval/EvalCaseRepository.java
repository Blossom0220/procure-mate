package com.procuremate.ai.eval;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

/** 评测用例仓储：golden set 是全量重放的，按 case_no 正序取保证报告稳定可比。 */
public interface EvalCaseRepository extends JpaRepository<EvalCase, Long> {

    List<EvalCase> findAllByOrderByCaseNoAsc();
}
