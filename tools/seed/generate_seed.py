#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
ProcureMate 造数脚本生成器（T1.2，规格见 docs/08 第 8.4 节）。

输出：src/main/resources/db/migration/V2__seed_data.sql

固定随机种子，保证每次生成结果一致（便于 diff 与验收）。
数据范围：
  - 部门 5、品类 20（三级）、物料 200、供应商 30、供应商品类 60
  - 用户 5（密码统一 Passw0rd!）
  - 历史 PO 60 张（过去 12 个月，RECEIVED / CLOSED），480 行，其中 80 个物料各 ≥3 条价格历史
说明：知识库 20 份 PDF 属于 S4（需要 MinIO 上传与解析），不在本脚本内；见 docs/DECISIONS.md。
"""
import random
from datetime import date, timedelta
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
OUT = ROOT / "src/main/resources/db/migration/V2__seed_data.sql"

PASSWORD_HASH = "$2a$10$ApqZsuw.OnENwj5Og21ONOpqh8fYuqlyPtHWnpFG77HxvgCaZrvzy"  # Passw0rd!
rnd = random.Random(20261207)


def q(s: str) -> str:
    return "'" + s.replace("\\", "\\\\").replace("'", "''") + "'"


def money(x) -> str:
    return f"{x:.4f}"


# ---------------------------------------------------------------------------
# 部门
# ---------------------------------------------------------------------------
DEPTS = [
    (1, "D01", "生产部", None),
    (2, "D02", "研发部", None),
    (3, "D03", "质量部", None),
    (4, "D04", "采购部", None),
    (5, "D05", "仓储部", None),
]

# ---------------------------------------------------------------------------
# 品类：6 个一级、6 个二级、8 个三级，共 20
# ---------------------------------------------------------------------------
L1 = {
    "ELEC": "电子元件",
    "MECH": "结构件",
    "PACK": "包装材料",
    "CHEM": "化工辅料",
    "CABLE": "线缆连接器",
    "TOOL": "工具耗材",
}
L2 = {
    "ELEC-PAS": ("无源器件", "ELEC"),
    "MECH-FAST": ("紧固件", "MECH"),
    "PACK-CARTON": ("纸箱包装", "PACK"),
    "CHEM-SOLDER": ("焊接材料", "CHEM"),
    "CABLE-WIRE": ("导线线材", "CABLE"),
    "TOOL-BIT": ("工具配件", "TOOL"),
}
L3 = {
    "ELEC-PAS-CAP": ("贴片电容", "ELEC-PAS"),
    "ELEC-PAS-RES": ("贴片电阻", "ELEC-PAS"),
    "ELEC-PAS-IND": ("贴片电感", "ELEC-PAS"),
    "MECH-FAST-SCREW": ("螺钉", "MECH-FAST"),
    "PACK-CARTON-BOX": ("外箱", "PACK-CARTON"),
    "CHEM-SOLDER-PASTE": ("锡膏", "CHEM-SOLDER"),
    "CABLE-WIRE-WIRE": ("电子线", "CABLE-WIRE"),
    "TOOL-BIT-SCREWDRIVER": ("批头", "TOOL-BIT"),
}

CATEGORIES = []  # (id, code, name, parent, level)
cid = 1
for code, name in L1.items():
    CATEGORIES.append((cid, code, name, None, 1))
    cid += 1
for code, (name, parent) in L2.items():
    CATEGORIES.append((cid, code, name, parent, 2))
    cid += 1
for code, (name, parent) in L3.items():
    CATEGORIES.append((cid, code, name, parent, 3))
    cid += 1


# ---------------------------------------------------------------------------
# 物料：8 组 × 25 = 200
# ---------------------------------------------------------------------------
def combos(pools, limit=25):
    """按 pools 的笛卡尔积依次产出组合，去重后取 limit 个。"""
    out = []
    def walk(i, acc):
        if len(out) >= limit:
            return
        if i == len(pools):
            out.append(tuple(acc))
            return
        for v in pools[i]:
            walk(i + 1, acc + [v])
            if len(out) >= limit:
                return
    walk(0, [])
    return out


ITEMS = []  # (id, code, name, spec, cat, unit, safety_stock, base_price)
iid = 1

CAP_RAW = [("0402", "10UF", "25V")] + combos([
    ["0402", "0603", "0805", "1206"],
    ["100PF", "1NF", "10NF", "100NF", "1UF", "2.2UF", "4.7UF", "10UF", "22UF", "47UF", "100UF"],
    ["16V", "25V", "50V"],
], 25)
CAP_COMBOS = list(dict.fromkeys(CAP_RAW))[:25]
seen = set()
for pkg, val, volt in CAP_COMBOS:
    if (pkg, val, volt) in seen:
        continue
    seen.add((pkg, val, volt))
    code = f"CAP-{pkg}-{val}-{volt}"
    die = "X5R" if pkg in ("0402", "0603") else "X7R"
    ITEMS.append((iid, code, f"贴片电容 {pkg} {val} {volt} {die}",
                  f"容值{val} 耐压{volt} 介质{die} 精度±10% 封装{pkg}",
                  "ELEC-PAS-CAP", "PCS", rnd.choice([500, 1000, 2000, 5000]),
                  round(rnd.uniform(0.01, 0.6), 4)))
    iid += 1

RES_COMBOS = combos([
    ["0402", "0603", "0805", "1206"],
    ["10R", "100R", "1K", "2K2", "4K7", "10K", "22K", "100K", "1M"],
    ["62.5MW", "100MW", "125MW", "250MW"],
], 25)
for pkg, val, pw in RES_COMBOS:
    code = f"RES-{pkg}-{val}-{pw}"
    tol = "1%" if val in ("10R", "100R", "1K", "10K") else "5%"
    ITEMS.append((iid, code, f"贴片电阻 {pkg} {val} {tol}",
                  f"阻值{val} 精度{tol} 功率{pw} 封装{pkg}",
                  "ELEC-PAS-RES", "PCS", rnd.choice([500, 1000, 2000, 5000]),
                  round(rnd.uniform(0.003, 0.08), 4)))
    iid += 1

IND_COMBOS = combos([
    ["0402", "0603", "0805"],
    ["1UH", "2.2UH", "4.7UH", "10UH", "22UH"],
    ["1A", "2A", "3A"],
], 25)
for pkg, val, cur in IND_COMBOS:
    code = f"IND-{pkg}-{val}-{cur}"
    ITEMS.append((iid, code, f"贴片电感 {pkg} {val} {cur}",
                  f"感值{val} 额定电流{cur} 精度±20% 封装{pkg}",
                  "ELEC-PAS-IND", "PCS", rnd.choice([300, 500, 1000]),
                  round(rnd.uniform(0.05, 1.2), 4)))
    iid += 1

SCR_COMBOS = combos([
    ["M3", "M4", "M5"],
    ["8", "10", "12", "16", "20"],
    ["SUS304", "碳钢镀锌"],
], 25)
for size, length, mat in SCR_COMBOS:
    code = f"SCR-{size}-{length}-{'304' if mat == 'SUS304' else 'ZN'}"
    ITEMS.append((iid, code, f"十字盘头螺钉 {size}x{length}",
                  f"规格{size}x{length} 材质{mat} 强度等级{'A2-70' if mat == 'SUS304' else '4.8'}",
                  "MECH-FAST-SCREW", "PCS", rnd.choice([2000, 5000, 10000]),
                  round(rnd.uniform(0.02, 0.5), 4)))
    iid += 1

BOX_COMBOS = combos([
    ["3LAYER", "5LAYER", "7LAYER"],
    ["300X200X150", "400X300X250", "500X400X300", "600X400X350",
     "700X500X400", "800X600X500", "900X600X500", "1000X700X600", "1200X800X700"],
], 25)
for layer, dim in BOX_COMBOS:
    code = f"BOX-{layer}-{dim}"
    ITEMS.append((iid, code, f"{'三层' if layer == '3LAYER' else '五层'}瓦楞纸箱 {dim}",
                  f"内径{dim}mm 材质{layer}瓦楞 承重15KG",
                  "PACK-CARTON-BOX", "PCS", rnd.choice([100, 200, 500]),
                  round(rnd.uniform(1.2, 8.0), 4)))
    iid += 1

SOLDER_COMBOS = combos([
    ["SAC305", "SN63PB37"],
    ["0.5MM", "0.8MM", "1.0MM", "1.2MM", "1.6MM"],
    ["250G", "500G", "1000G"],
], 25)
for alloy, dia, weight in SOLDER_COMBOS:
    code = f"SOLDER-{alloy}-{dia}-{weight}"
    ITEMS.append((iid, code, f"{'无铅' if alloy == 'SAC305' else '有铅'}锡膏 {dia} {weight}",
                  f"合金{alloy} 粒径{dia} 净重{weight} 熔点{'217' if alloy == 'SAC305' else '183'}℃",
                  "CHEM-SOLDER-PASTE", "KG", rnd.choice([10, 20, 50]),
                  round(rnd.uniform(70, 260), 4)))
    iid += 1

WIRE_COMBOS = combos([
    ["18", "20", "22", "24", "26"],
    ["RED", "BLACK", "BLUE", "YELLOW", "GREEN"],
    ["PVC", "SILICONE"],
], 25)
for awg, color, ins in WIRE_COMBOS:
    code = f"WIRE-AWG{awg}-{color}-{ins}"
    ITEMS.append((iid, code, f"电子线 {awg}AWG {color} {ins}",
                  f"线规{awg}AWG 颜色{color} 绝缘{ins} 额定300V",
                  "CABLE-WIRE-WIRE", "M", rnd.choice([500, 1000, 2000]),
                  round(rnd.uniform(0.2, 3.5), 4)))
    iid += 1

BIT_COMBOS = combos([
    ["PH0", "PH1", "PH2", "PH3"],
    ["50MM", "75MM", "100MM", "150MM"],
    ["S2", "CRV"],
], 25)
for typ, length, steel in BIT_COMBOS:
    code = f"BIT-{typ}-{length}-{steel}"
    ITEMS.append((iid, code, f"十字批头 {typ} {length}",
                  f"规格{typ} 长度{length} 柄径1/4英寸 {steel}钢",
                  "TOOL-BIT-SCREWDRIVER", "PCS", rnd.choice([50, 100, 200]),
                  round(rnd.uniform(3, 20), 4)))
    iid += 1

assert len(ITEMS) == 200, len(ITEMS)
assert ITEMS[0][1] == "CAP-0402-10UF-25V", ITEMS[0][1]
assert len({(i[0]) for i in ITEMS}) == 200
assert len({(i[1]) for i in ITEMS}) == 200

# ---------------------------------------------------------------------------
# 供应商：30 家，覆盖 6 个一级品类
# ---------------------------------------------------------------------------
SUPPLIER_NAMES = [
    "深圳市华芯电子有限公司", "东莞市联创电子科技有限公司", "苏州市晶源微电子有限公司",
    "上海海立电子元件有限公司", "深圳市精微电子有限公司", "东莞市恒力五金制品有限公司",
    "宁波市紧固件制造有限公司", "苏州市精密机械有限公司", "东莞市包材包装有限公司",
    "佛山市纸品包装有限公司", "广州市化工材料有限公司", "上海市焊接材料有限公司",
    "深圳市线缆科技有限公司", "东莞市电线电缆有限公司", "苏州市连接器有限公司",
    "深圳市工具制造有限公司", "东莞市五金工具有限公司", "宁波市电子科技有限公司",
    "厦门市电子元件有限公司", "珠海市微电子有限公司", "惠州市电子材料有限公司",
    "中山市照明电子有限公司", "常州市电子器件有限公司", "无锡市半导体有限公司",
    "杭州市电子科技有限公司", "嘉兴市包装材料有限公司", "泉州市五金制品有限公司",
    "汕头市线材有限公司", "佛山市化工辅料有限公司", "深圳市精密工具有限公司",
]
CONTACTS = [
    ("张伟", "13800000001"), ("李娜", "13800000002"), ("王强", "13800000003"),
    ("刘洋", "13800000004"), ("陈静", "13800000005"), ("杨磊", "13800000006"),
    ("赵敏", "13800000007"), ("黄勇", "13800000008"), ("周芳", "13800000009"),
    ("吴刚", "13800000010"), ("徐涛", "13800000011"), ("孙丽", "13800000012"),
    ("马超", "13800000013"), ("朱琳", "13800000014"), ("胡军", "13800000015"),
    ("郭鹏", "13800000016"), ("林峰", "13800000017"), ("何敏", "13800000018"),
    ("高翔", "13800000019"), ("罗娟", "13800000020"), ("郑凯", "13800000021"),
    ("梁静", "13800000022"), ("谢伟", "13800000023"), ("宋佳", "13800000024"),
    ("唐磊", "13800000025"), ("许晴", "13800000026"), ("邓超", "13800000027"),
    ("冯雪", "13800000028"), ("曹阳", "13800000029"), ("彭勇", "13800000030"),
]
PAYMENT_POOL = [15] * 8 + [30] * 10 + [60] * 7 + [90] * 5
rnd.shuffle(PAYMENT_POOL)

SUPPLIERS = []  # (id, code, name, contact, phone, terms, lead, rating)
for i in range(30):
    contact, phone = CONTACTS[i]
    SUPPLIERS.append((
        i + 1, f"SUP{i + 1:04d}", SUPPLIER_NAMES[i], contact, phone,
        PAYMENT_POOL[i], rnd.randint(3, 21), round(rnd.uniform(3.5, 4.9), 1),
    ))

L1_CODES = list(L1.keys())
# 每家 2 个一级品类，共 60 条；前 3 家强制含 ELEC（验收用 SUP0001/SUP0002）
SUPPLIER_CATEGORIES = []
for i, sup in enumerate(SUPPLIERS):
    primary = "ELEC" if i < 3 else L1_CODES[i % 6]
    secondary = L1_CODES[(i + 2) % 6]
    if secondary == primary:
        secondary = L1_CODES[(i + 3) % 6]
    SUPPLIER_CATEGORIES.append((sup[1], primary))
    SUPPLIER_CATEGORIES.append((sup[1], secondary))
assert len(SUPPLIER_CATEGORIES) == 60

# ---------------------------------------------------------------------------
# 用户
# ---------------------------------------------------------------------------
USERS = [
    (1, "admin", PASSWORD_HASH, "系统管理员", "ADMIN", None),
    (2, "mgr01", PASSWORD_HASH, "王经理", "BUYER_MANAGER", "D04"),
    (3, "buyer01", PASSWORD_HASH, "李明", "BUYER", "D04"),
    (4, "buyer02", PASSWORD_HASH, "张晓", "BUYER", "D02"),
    (5, "wh01", PASSWORD_HASH, "赵磊", "WAREHOUSE", "D05"),
]

# ---------------------------------------------------------------------------
# 历史采购订单：60 张 / 480 行 / 80 个物料各 ≥3 条价格历史
# ---------------------------------------------------------------------------
PAST_MONTHS = [(2025, 12), (2026, 1), (2026, 2), (2026, 3), (2026, 4), (2026, 5),
               (2026, 6), (2026, 7), (2026, 8), (2026, 9), (2026, 10), (2026, 11)]

POS = []       # (id, no, sup_code, status, order_date, total, terms)
PO_LINES = []  # (po_id, line_no, item, qty, price, amount, expect)

# 每个 PO 8 行：前 4 行按 4 个一组循环覆盖物料 1~80（60 张 × 4 = 240 = 80 × 3，
# 因此每个物料恰好 3 条价格历史）；后 4 行从 81~200 中随机取，单张 PO 内不重复。
line_slots = []
for pi in range(60):
    guaranteed = [((pi * 4 + j) % 80) + 1 for j in range(4)]
    filler = rnd.sample(range(81, 201), 4)
    line_slots.append(guaranteed + filler)

assert all(len(s) == 8 and len(set(s)) == 8 for s in line_slots)
for item_id in range(1, 81):
    assert sum(1 for s in line_slots if item_id in s) == 3, item_id

po_id = 1
line_id = 1
for month_idx, (year, month) in enumerate(PAST_MONTHS):
    for seq in range(1, 6):
        sup = SUPPLIERS[rnd.randrange(30)]
        day = rnd.randint(2, 26)
        order_date = date(year, month, day)
        status = "RECEIVED" if (po_id % 3 != 0) else "CLOSED"
        no = f"PO{year:04d}{month:02d}{seq:04d}"
        items = list(line_slots[po_id - 1])
        total = 0.0
        for ln, item_id in enumerate(items, start=1):
            item = ITEMS[item_id - 1]
            unit = item[5]
            qty = rnd.choice([100, 200, 500, 1000, 2000, 3000]) if unit == "PCS" else (
                rnd.choice([5, 10, 20, 50]) if unit == "KG" else rnd.choice([100, 200, 500, 1000]))
            price = round(item[7] * rnd.uniform(0.92, 1.08), 4)
            amount = round(qty * price, 4)
            expect = order_date + timedelta(days=sup[6] + rnd.randint(0, 3))
            PO_LINES.append((po_id, ln, item_id, item[1], qty, price, amount, expect))
            total += amount
        POS.append((po_id, no, sup[1], status, order_date, round(total, 4), sup[5]))
        po_id += 1

assert len(POS) == 60 and len(PO_LINES) == 480

# 单号序列：按 (年份, 月份) 记录当月最大流水
SEQ = {}
for (_, no, *_rest) in POS:
    period = no[2:8]
    cur = SEQ.get(period, 0)
    SEQ[period] = max(cur, int(no[8:]))

# ---------------------------------------------------------------------------
# 输出 SQL
# ---------------------------------------------------------------------------
parts = []
parts.append("""-- ============================================================================
-- ProcureMate · V2 造数脚本（MySQL 8.0.30+）
-- 规格：docs/08 第 8.4 节（T1.2）
-- 由 tools/seed/generate_seed.py 生成，固定随机种子，重复生成结果一致。
--
-- 内容：部门 5 / 品类 20（三级） / 物料 200 / 供应商 30 / 供应商品类 60 /
--       用户 5（密码统一 Passw0rd!） / 历史 PO 60 张 480 行（过去 12 个月）
--
-- 说明：
--   1. 知识库 20 份 PDF 需真实文件 + MinIO 上传 + 解析，放到 S4 实现，不在本脚本。
--   2. 物料向量由启动后的 ItemVectorBackfillJob 写入 PG vec_item（S3）。
--   3. 库存不造数：历史 PO 只用于价格统计，库存从 0 开始，避免污染 8.5 验收的 198。
-- ============================================================================

set names utf8mb4;
set foreign_key_checks = 0;
""")

# 部门
rows = ",\n".join(
    f"({d[0]}, {q(d[1])}, {q(d[2])}, {'NULL' if d[3] is None else q(d[3])})" for d in DEPTS)
parts.append("-- 部门\ninsert into mdm_dept (id, code, name, parent_code) values\n" + rows + ";\n")

# 品类（按 level 顺序）
rows = ",\n".join(
    f"({c[0]}, {q(c[1])}, {q(c[2])}, {'NULL' if c[3] is None else q(c[3])}, {c[4]})"
    for c in CATEGORIES)
parts.append("-- 品类：6 个一级 + 6 个二级 + 8 个三级\n"
             "insert into mdm_category (id, code, name, parent_code, level) values\n" + rows + ";\n")

# 物料
item_rows = [
    f"({it[0]}, {q(it[1])}, {q(it[2])}, {q(it[3])}, {q(it[4])}, {q(it[5])}, {it[6]})"
    for it in ITEMS
]
for start in range(0, 200, 50):
    chunk = item_rows[start:start + 50]
    parts.append(f"-- 物料 {start + 1} ~ {start + len(chunk)}\n"
                 "insert into mdm_item (id, code, name, spec, category_code, unit, safety_stock) values\n"
                 + ",\n".join(chunk) + ";\n")

# 供应商
rows = ",\n".join(
    f"({s[0]}, {q(s[1])}, {q(s[2])}, {q(s[3])}, {q(s[4])}, {s[5]}, {s[6]}, {s[7]})"
    for s in SUPPLIERS)
parts.append("-- 供应商：30 家，账期覆盖 15/30/60/90\n"
             "insert into mdm_supplier (id, code, name, contact_name, contact_phone, payment_terms, lead_time_days, rating) values\n"
             + rows + ";\n")

# 供应商品类
rows = ",\n".join(f"({q(a)}, {q(b)})" for a, b in SUPPLIER_CATEGORIES)
parts.append("-- 供应商-品类：60 条，每个供应商 2 个一级品类\n"
             "insert into mdm_supplier_category (supplier_code, category_code) values\n" + rows + ";\n")

# 用户
rows = ",\n".join(
    f"({u[0]}, {q(u[1])}, {q(u[2])}, {q(u[3])}, {q(u[4])}, "
    f"{'NULL' if u[5] is None else q(u[5])}, NULL, 1, 0)"
    for u in USERS)
parts.append("-- 用户：密码统一 Passw0rd!（BCrypt）\n"
             "insert into mdm_user (id, username, password_hash, real_name, role, dept_code, visible_categories, is_enabled, version) values\n"
             + rows + ";\n")

# 历史 PO
rows = []
for (pid, no, sup_code, status, od, total, terms) in POS:
    ts = f"{od.isoformat()} 09:30:00.000"
    rows.append(
        f"({pid}, {q(no)}, {q(sup_code)}, {q(status)}, {q(od.isoformat())}, {money(total)}, "
        f"{q('CNY')}, {terms}, {q(ts)}, {q('seed')}, {q(ts)}, {q('seed')})")
parts.append("-- 历史采购订单：60 张，过去 12 个月，状态 RECEIVED / CLOSED\n"
             "insert into po_order (id, no, supplier_code, status, order_date, total_amount, currency, payment_terms, created_at, created_by, updated_at, updated_by) values\n"
             + ",\n".join(rows) + ";\n")

# PO 明细
rows = []
for (pid, ln, item_id, item_code, qty, price, amount, expect) in PO_LINES:
    rows.append(
        f"({pid}, {ln}, {item_id}, {q(item_code)}, {qty}, {money(price)}, {money(amount)}, "
        f"{qty}, {q(expect.isoformat())})")
for start in range(0, len(rows), 120):
    chunk = rows[start:start + 120]
    parts.append(f"-- 采购订单明细 {start + 1} ~ {start + len(chunk)}\n"
                 "insert into po_line (po_id, line_no, item_id, item_code, qty, unit_price, amount, received_qty, expect_date) values\n"
                 + ",\n".join(chunk) + ";\n")

# 单号序列
rows = ",\n".join(f"({q('PO')}, {q(p)}, {v})" for p, v in sorted(SEQ.items()))
parts.append("-- 单号序列：接续已用的 PO 流水，避免新单与历史单重号\n"
             "insert into pf_biz_seq (biz_type, period, cur_val) values\n" + rows + ";\n")

parts.append("set foreign_key_checks = 1;\n")

OUT.write_text("\n".join(parts), encoding="utf-8")
print(f"written {OUT} ({OUT.stat().st_size/1024:.1f} KB)")
print(f"items={len(ITEMS)} suppliers={len(SUPPLIERS)} links={len(SUPPLIER_CATEGORIES)} "
      f"pos={len(POS)} po_lines={len(PO_LINES)}")
