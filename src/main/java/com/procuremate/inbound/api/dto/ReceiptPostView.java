package com.procuremate.inbound.api.dto;

import java.time.LocalDateTime;

/** 过账结果（docs/03 3.8：{@code {id,no,status,postedAt}}）。 */
public record ReceiptPostView(Long id, String no, String status, LocalDateTime postedAt) {
}
