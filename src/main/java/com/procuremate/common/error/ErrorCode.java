package com.procuremate.common.error;

import org.springframework.http.HttpStatus;

/**
 * 错误码字典。完整定义见 docs/07-错误处理与边界情况.md 第 7.2 节。
 *
 * <p>段位：1xxxx 通用 / 2xxxx 主数据 / 3xxxx 需求申请 / 4xxxx 询价比价 /
 * 5xxxx 采购订单 / 6xxxx 收货库存 / 7xxxx 对账 / 8xxxx 知识库 / 9xxxx AI。
 *
 * <p>注意：{@code 9xxxx} 与 {@code 70001} 一律返回 HTTP 200，因为它们是业务结果而非请求错误。
 */
public enum ErrorCode {

    OK("0", HttpStatus.OK, "ok"),

    // ---------- 通用 ----------
    PARAM_INVALID("10001", HttpStatus.BAD_REQUEST, "参数校验失败"),
    UNAUTHORIZED("10002", HttpStatus.UNAUTHORIZED, "未认证或凭证无效"),
    FORBIDDEN("10003", HttpStatus.FORBIDDEN, "无权限"),
    NOT_FOUND("10004", HttpStatus.NOT_FOUND, "资源不存在"),
    METHOD_NOT_ALLOWED("10005", HttpStatus.METHOD_NOT_ALLOWED, "请求不被支持"),
    OPTIMISTIC_LOCK("10006", HttpStatus.CONFLICT, "数据已被修改，请刷新"),
    DUPLICATE_REQUEST("10007", HttpStatus.CONFLICT, "重复请求"),
    TOO_MANY_REQUESTS("10008", HttpStatus.TOO_MANY_REQUESTS, "请求过于频繁"),

    // ---------- 主数据 ----------
    ITEM_CODE_EXISTS("20001", HttpStatus.CONFLICT, "物料编码已存在"),
    ITEM_IN_USE("20002", HttpStatus.CONFLICT, "物料已被单据引用，不可停用"),
    CATEGORY_NOT_FOUND("20003", HttpStatus.BAD_REQUEST, "品类不存在"),
    SUPPLIER_CODE_EXISTS("20004", HttpStatus.CONFLICT, "供应商编码已存在"),

    // ---------- 需求申请 ----------
    PR_STATUS_INVALID("30001", HttpStatus.CONFLICT, "当前状态不允许该操作"),
    PR_LINES_EMPTY("30002", HttpStatus.BAD_REQUEST, "明细不能为空"),
    ITEM_NOT_AVAILABLE("30003", HttpStatus.BAD_REQUEST, "物料不存在或已停用"),
    REJECT_COMMENT_REQUIRED("30004", HttpStatus.BAD_REQUEST, "驳回必须填写意见"),

    // ---------- 询价比价 ----------
    QUOTE_EXPIRED("40001", HttpStatus.CONFLICT, "报价已过期"),
    SUPPLIER_NOT_INVITED("40002", HttpStatus.BAD_REQUEST, "供应商未受邀"),
    NO_VALID_QUOTE("40003", HttpStatus.CONFLICT, "无有效报价"),
    ITEM_NOT_IN_RFQ("40004", HttpStatus.BAD_REQUEST, "物料不在询价范围内"),
    QUOTE_DUPLICATED("40005", HttpStatus.CONFLICT, "该供应商报价已存在"),

    // ---------- 采购订单 ----------
    PO_AMOUNT_INVALID("50001", HttpStatus.BAD_REQUEST, "数量或金额不合法"),
    SUPPLIER_DISABLED("50002", HttpStatus.CONFLICT, "供应商已停用"),
    AWARD_MISSING("50003", HttpStatus.CONFLICT, "定标结果缺失"),
    PO_HAS_RECEIPT("50004", HttpStatus.CONFLICT, "订单已收货，不可取消"),

    // ---------- 收货与库存 ----------
    RECEIPT_QTY_EXCEED("60001", HttpStatus.CONFLICT, "收货数量超过订单未收数量"),
    STOCK_INSUFFICIENT("60002", HttpStatus.CONFLICT, "库存不足"),
    RECEIPT_STATUS_INVALID("60003", HttpStatus.CONFLICT, "单据状态不允许该操作"),
    RECEIPT_QTY_MISMATCH("60004", HttpStatus.BAD_REQUEST, "合格数与不合格数之和必须等于收货数"),
    RECEIPT_LINES_EMPTY("60005", HttpStatus.BAD_REQUEST, "收货单明细不能为空"),

    // ---------- 对账 ----------
    MATCH_HAS_DIFF("70001", HttpStatus.OK, "三单匹配存在差异"),
    INVOICE_PO_MISMATCH("70002", HttpStatus.BAD_REQUEST, "无对应采购订单或收货记录"),

    // ---------- 知识库 ----------
    DOC_PARSE_FAILED("80001", HttpStatus.UNPROCESSABLE_ENTITY, "文档解析失败"),
    INDEX_FAILED("80002", HttpStatus.UNPROCESSABLE_ENTITY, "索引失败"),
    FILE_TYPE_UNSUPPORTED("80003", HttpStatus.BAD_REQUEST, "文件格式不支持"),
    FILE_TOO_LARGE("80004", HttpStatus.PAYLOAD_TOO_LARGE, "文件超过大小限制"),
    QUOTE_OCR_FAILED("80005", HttpStatus.UNPROCESSABLE_ENTITY, "报价单识别失败"),

    // ---------- AI ----------
    AI_UNAVAILABLE("90001", HttpStatus.OK, "模型服务不可用"),
    AI_TIMEOUT("90002", HttpStatus.OK, "模型响应超时"),
    AI_PARSE_FAILED("90003", HttpStatus.OK, "结构化输出解析失败"),
    AI_TOOL_LIMIT("90004", HttpStatus.OK, "工具调用次数超限"),
    AI_BLOCKED("90005", HttpStatus.OK, "内容未通过安全校验"),
    AI_DISABLED("90006", HttpStatus.OK, "AI 功能已关闭"),
    AI_NO_DATA("90007", HttpStatus.OK, "无可推荐数据"),
    AI_INPUT_TOO_LONG("90008", HttpStatus.OK, "输入内容过长"),
    AI_SCENE_UNSUPPORTED("90009", HttpStatus.OK, "不支持的场景"),
    AI_CONCURRENT_LIMIT("90010", HttpStatus.OK, "并发会话超限"),
    AI_DAILY_LIMIT("90011", HttpStatus.OK, "日调用次数已达上限");

    private final String code;
    private final HttpStatus httpStatus;
    private final String message;

    ErrorCode(String code, HttpStatus httpStatus, String message) {
        this.code = code;
        this.httpStatus = httpStatus;
        this.message = message;
    }

    public String code() {
        return code;
    }

    public HttpStatus httpStatus() {
        return httpStatus;
    }

    public String message() {
        return message;
    }
}
