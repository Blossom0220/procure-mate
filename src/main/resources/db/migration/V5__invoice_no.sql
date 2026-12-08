-- 供应商发票号：docs/03 3.9 的登记体带 invoiceNo，docs/02 的 V1 建表漏了该列。
-- 内部单号 no（INVyyyyMMxxxx）与供应商发票号是两个东西，分列存储，便于与对方对账。
alter table st_invoice
    add column invoice_no varchar(64) null comment '供应商发票号' after no;
