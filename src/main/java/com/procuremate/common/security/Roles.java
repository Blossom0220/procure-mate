package com.procuremate.common.security;

/**
 * 角色常量。与 V1 {@code mdm_user.role} 取值、docs/03 第 3.2 节权限矩阵一致。
 *
 * <p>用常量而不是枚举：数据库里存的是字符串，枚举反而要在边界反复转换。
 */
public final class Roles {

    public static final String ADMIN = "ADMIN";
    public static final String BUYER_MANAGER = "BUYER_MANAGER";
    public static final String BUYER = "BUYER";
    public static final String WAREHOUSE = "WAREHOUSE";

    /** 主数据写权限 */
    public static final String[] MDM_WRITE = {ADMIN, BUYER_MANAGER};

    /** PR 创建/编辑 */
    public static final String[] PR_EDIT = {ADMIN, BUYER_MANAGER, BUYER};

    /** PR / PO 审批 */
    public static final String[] APPROVER = {ADMIN, BUYER_MANAGER};

    /** 询价与订单 */
    public static final String[] SOURCING = {ADMIN, BUYER_MANAGER, BUYER};

    /** 收货 */
    public static final String[] INBOUND = {ADMIN, WAREHOUSE};

    /** 库存重建等运维操作 */
    public static final String[] ADMIN_ONLY = {ADMIN};

    private Roles() {
    }
}
