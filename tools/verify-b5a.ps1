# B5a 采购订单模块端到端验证（docs/03 3.7，6 个端点）
# 运行方式（必须，二选一）：
#   1) powershell -NoProfile -ExecutionPolicy Bypass -File .\tools\verify-b5a.ps1
#   2) 若被"未数字签名"拦截，先复制成 .ps1.bak 再用 -File 运行
# 注意：
#   1) 本文件必须保存为 UTF-8 with BOM，否则 Windows PowerShell 5.1 按 GBK 读取，中文断言全部假失败。
#   2) 断言里比较中文用 .Contains()，不要用 -like：-like 会把 [xxx] 当字符类。
#   3) 单元素数组会被 ConvertFrom-Json 拆成对象，数量断言一律用 @() 包一层。
#   4) 传给 Call 的 JSON 如果是拼出来的，必须用 () 括起来（PS 参数模式会把 + 拆成多个参数）。
# 前置：应用已在 8080 启动；数据库已 seed；docker 容器 pm-mysql 可执行
#       （仅用于"停用供应商"与"已收货订单"两个边界用例，脚本结束自动还原）。
$ErrorActionPreference = 'Stop'
$base = 'http://localhost:8080/api/v1'

function Login([string]$u) {
    $b = '{"username":"' + $u + '","password":"Passw0rd!"}'
    $r = Invoke-RestMethod -Uri "$base/auth/login" -Method Post -Body ([Text.Encoding]::UTF8.GetBytes($b)) -ContentType 'application/json'
    return $r.data.token
}

function DecodeBody($resp) {
    $bytes = $resp.RawContentStream.ToArray()
    return [Text.Encoding]::UTF8.GetString($bytes)
}

function Call([string]$tok, [string]$method, [string]$path, [string]$json) {
    $h = @{}
    if ($tok) { $h['Authorization'] = "Bearer $tok" }
    try {
        if ($json) {
            $resp = Invoke-WebRequest -Uri "$base$path" -Method $method -Headers $h -Body ([Text.Encoding]::UTF8.GetBytes($json)) -ContentType 'application/json'
        } else {
            $resp = Invoke-WebRequest -Uri "$base$path" -Method $method -Headers $h
        }
        $obj = DecodeBody $resp | ConvertFrom-Json
        return @{ status = [int]$resp.StatusCode; code = $obj.code; message = $obj.message; data = $obj.data }
    } catch {
        $code = [int]$_.Exception.Response.StatusCode
        $body = $null
        $stream = $_.Exception.Response.GetResponseStream()
        if ($stream) {
            $reader = New-Object System.IO.StreamReader($stream)
            $body = $reader.ReadToEnd()
        }
        if (-not $body) { $body = $_.ErrorDetails.Message }
        $bc = $null
        $msg = $null
        $data = $null
        if ($body) { try { $o = $body | ConvertFrom-Json; $bc = $o.code; $msg = $o.message; $data = $o.data } catch {} }
        return @{ status = $code; code = $bc; message = $msg; data = $data }
    }
}

function Sql([string]$sql) {
    # docker exec 不转发宿主环境变量，口令必须 -e 传进去；用 MYSQL_PWD 顺带消掉命令行警告。
    $prev = $ErrorActionPreference
    $ErrorActionPreference = 'Continue'
    docker exec -e MYSQL_PWD=root123456 -i pm-mysql mysql -uroot procuremate -e "$sql" 2>&1 | Out-Null
    $ErrorActionPreference = $prev
}

$results = New-Object System.Collections.ArrayList
function Check([string]$name, [bool]$pass, [string]$detail) {
    [void]$results.Add([pscustomobject]@{ case = $name; pass = $pass; detail = $detail })
    $flag = if ($pass) { 'PASS' } else { 'FAIL' }
    Write-Host ("[{0}] {1}  {2}" -f $flag, $name, $detail)
}

$admin = Login 'admin'
$mgr = Login 'mgr01'
$buyer = Login 'buyer01'
$wh = Login 'wh01'

function NewApprovedPr([string]$spec) {
    $r = Call $buyer 'Post' '/pr/requisitions' $spec
    $id = $r.data.id
    [void](Call $buyer 'Post' "/pr/requisitions/$id/submit" '')
    [void](Call $mgr 'Post' "/pr/requisitions/$id/approve" '{"decision":"APPROVE","comment":"同意下单"}')
    return $id
}

# ---------------------------------------------------------------- 准备：物料与供应商
$sup = (Call $buyer 'Get' '/mdm/suppliers?keyword=SUP0001' '').data.items[0]
$r = Call $buyer 'Get' '/mdm/items?page=1&size=3&enabled=true' ''
$item1 = $r.data.items[0].code
$item2 = $r.data.items[1].code

$spec = '{"deptCode":"D04","expectDate":"2026-12-31","remark":"B5a 冒烟：下单备料","source":"MANUAL","lines":[{"itemCode":"' + $item1 + '","qty":"200","estPrice":"0.0850"},{"itemCode":"' + $item2 + '","qty":"500","estPrice":"0.0120"}]}'
$approvedPrId = NewApprovedPr $spec
$r = Call $buyer 'Get' "/pr/requisitions/$approvedPrId" ''
Check '准备：PR 审批通过' ($r.status -eq 200 -and $r.data.status -eq 'APPROVED') "status=$($r.data.status)"

# ---------------------------------------------------------------- 建单边界
$r = Call $wh 'Post' '/po/orders' ('{"prId":' + $approvedPrId + ',"supplierCode":"SUP0001"}')
Check '建单：仓库角色 -> 403/10003' ($r.status -eq 403 -and $r.code -eq '10003') "status=$($r.status) code=$($r.code)"

$r = Call $buyer 'Post' '/po/orders' '{"supplierCode":"SUP0001"}'
Check '建单：来源缺失 -> 10001/400' ($r.status -eq 400 -and $r.code -eq '10001') "status=$($r.status) code=$($r.code)"

$r = Call $buyer 'Post' '/po/orders' ('{"rfqId":1,"prId":' + $approvedPrId + ',"supplierCode":"SUP0001"}')
Check '建单：来源同时给两个 -> 10001/400' ($r.status -eq 400 -and $r.code -eq '10001') "status=$($r.status) code=$($r.code)"

$r = Call $buyer 'Post' '/po/orders' ('{"prId":' + $approvedPrId + ',"supplierCode":"SUP9999"}')
Check '建单：未知供应商 -> 10004/404' ($r.status -eq 404 -and $r.code -eq '10004') "status=$($r.status) code=$($r.code)"

Sql "update mdm_supplier set is_enabled=1 where code='SUP0003'"
Sql "update mdm_supplier set is_enabled=0 where code='SUP0003'"
try {
    $prDis = NewApprovedPr $spec
    $r = Call $buyer 'Post' '/po/orders' ('{"prId":' + $prDis + ',"supplierCode":"SUP0003"}')
    Check '建单：停用供应商 -> 50002/409' ($r.status -eq 409 -and $r.code -eq '50002') "status=$($r.status) code=$($r.code)"
    Check '建单：50002 message 带供应商编码' ($r.message.Contains('SUP0003')) "message=$($r.message)"
} finally {
    Sql "update mdm_supplier set is_enabled=1 where code='SUP0003'"
}

# ---------------------------------------------------------------- PR 直接下单
$r = Call $buyer 'Post' '/po/orders' ('{"prId":' + $approvedPrId + ',"supplierCode":"SUP0001","remark":"  首次采购  "}')
$poId = $r.data.id
$poNo = $r.data.no
Check 'PR 下单 -> 200/DRAFT' ($r.status -eq 200 -and $r.data.status -eq 'DRAFT') "status=$($r.status) code=$($r.code) no=$poNo"
Check 'PR 下单：no 格式 PO+yyyyMM+4' ($poNo -match '^PO\d{10}$') "no=$poNo"
Check 'PR 下单：source=PR、币种 CNY' ($r.data.source -eq 'PR' -and $r.data.currency -eq 'CNY') "source=$($r.data.source) cur=$($r.data.currency)"
Check 'PR 下单：账期取供应商主数据' ($r.data.paymentTerms -eq $sup.paymentTerms) "po=$($r.data.paymentTerms) mdm=$($sup.paymentTerms)"
Check 'PR 下单：明细 2 行' (@($r.data.lines).Count -eq 2) "lines=$(@($r.data.lines).Count)"
Check 'PR 下单：总额 = 200*0.0850+500*0.0120 = 23.0000' ($r.data.totalAmount -eq '23.0000') "total=$($r.data.totalAmount)"
Check 'PR 下单：行金额 = 单价*数量' (($r.data.lines | Where-Object { $_.itemCode -eq $item1 }).amount -eq '17.0000' -and ($r.data.lines | Where-Object { $_.itemCode -eq $item2 }).amount -eq '6.0000') "lines=$(@($r.data.lines).Count)"
Check 'PR 下单：行号连续 1..2 且沿用来源行序' (@($r.data.lines.lineNo) -join ',' -eq '1,2') "lineNo=$(@($r.data.lines.lineNo) -join ',')"
Check 'PR 下单：remark 去空白' ($r.data.remark -eq '首次采购') "remark=$($r.data.remark)"
Check 'PR 下单：receiveProgress=0' ($r.data.receiveProgress -eq '0.0000') "progress=$($r.data.receiveProgress)"
Check 'PR 下单：createdBy=buyer01' ($r.data.createdBy -eq 'buyer01') "by=$($r.data.createdBy)"

$r = Call $buyer 'Get' "/pr/requisitions/$approvedPrId" ''
Check 'PR 下单后 PR -> ORDERED' ($r.data.status -eq 'ORDERED') "prStatus=$($r.data.status)"

$r = Call $buyer 'Post' '/po/orders' ('{"prId":' + $approvedPrId + ',"supplierCode":"SUP0001"}')
Check '重复下单：同 PR+供应商 -> 30001/409' ($r.status -eq 409 -and $r.code -eq '30001') "status=$($r.status) code=$($r.code)"
Check '重复下单：提示已有单号' ($r.message.Contains($poNo)) "message=$($r.message)"

# 单价 0 合法（服务端只拦负数）
$specZero = '{"deptCode":"D04","expectDate":"2026-12-31","remark":"零价样品","source":"MANUAL","lines":[{"itemCode":"' + $item1 + '","qty":"10","estPrice":"0"}]}'
$prZero = NewApprovedPr $specZero
$r = Call $buyer 'Post' '/po/orders' ('{"prId":' + $prZero + ',"supplierCode":"SUP0002"}')
Check '单价 0 允许 -> 200、总额 0.0000' ($r.status -eq 200 -and $r.data.totalAmount -eq '0.0000') "status=$($r.status) total=$($r.data.totalAmount)"

# ---------------------------------------------------------------- RFQ 定标下单
# 上面这张 PR 已 ORDERED，另起新 PR 走完整询价链路

$spec2 = '{"deptCode":"D04","expectDate":"2026-12-31","remark":"B5a 冒烟：询价下单","source":"MANUAL","lines":[{"itemCode":"' + $item1 + '","qty":"200","estPrice":"0.0900"},{"itemCode":"' + $item2 + '","qty":"500","estPrice":"0.0130"}]}'
$pr2 = NewApprovedPr $spec2
$r = Call $buyer 'Post' '/sourcing/rfqs' ('{"prId":' + $pr2 + ',"supplierCodes":["SUP0001","SUP0002"],"deadline":"2026-12-12T18:00:00+08:00"}')
$rfqId = $r.data.id
Check '准备：建 RFQ' ($r.status -eq 200) "status=$($r.status) rfq=$rfqId"

$q1 = '{"supplierCode":"SUP0001","validUntil":"2026-12-31","leadTimeDays":5,"lines":[{"itemCode":"' + $item1 + '","unitPrice":"0.0800","qty":"200"},{"itemCode":"' + $item2 + '","unitPrice":"0.0120","qty":"500"}]}'
[void](Call $buyer 'Post' "/sourcing/rfqs/$rfqId/quotes" $q1)
$aw = '{"selections":[{"itemCode":"' + $item1 + '","supplierCode":"SUP0001","reason":"价格最低"},{"itemCode":"' + $item2 + '","supplierCode":"SUP0001","reason":"价格最低"}]}'
$r = Call $buyer 'Post' "/sourcing/rfqs/$rfqId/award" $aw
Check '准备：定标完成、RFQ -> CLOSED' ($r.status -eq 200 -and $r.data.status -eq 'CLOSED') "status=$($r.status) rfq=$($r.data.status)"

$r = Call $buyer 'Post' '/po/orders' ('{"rfqId":' + $rfqId + ',"supplierCode":"SUP0002"}')
Check 'RFQ 下单：该供应商无定标 -> 50003/409' ($r.status -eq 409 -and $r.code -eq '50003') "status=$($r.status) code=$($r.code)"

$r = Call $buyer 'Post' '/po/orders' ('{"rfqId":' + $rfqId + ',"supplierCode":"SUP0001"}')
$poRfqId = $r.data.id
Check 'RFQ 下单 -> 200、source=RFQ' ($r.status -eq 200 -and $r.data.source -eq 'RFQ') "status=$($r.status) source=$($r.data.source)"
Check 'RFQ 下单：单价取定标价 0.0800' (($r.data.lines | Where-Object { $_.itemCode -eq $item1 }).unitPrice -eq '0.0800') "lines=$(@($r.data.lines).Count)"
Check 'RFQ 下单：总额 = 200*0.0800+500*0.0120 = 22.0000' ($r.data.totalAmount -eq '22.0000') "total=$($r.data.totalAmount)"
Check 'RFQ 下单：带 rfqId 与 prId' ($r.data.rfqId -eq $rfqId -and $r.data.prId -eq $pr2) "rfq=$($r.data.rfqId) pr=$($r.data.prId)"

$r = Call $buyer 'Post' '/po/orders' ('{"rfqId":' + $rfqId + ',"supplierCode":"SUP0001"}')
Check 'RFQ 重复下单 -> 30001' ($r.status -eq 409 -and $r.code -eq '30001') "status=$($r.status) code=$($r.code)"

# 与 PR 预估差异超 20% -> 只留痕不阻断（PR 预估 24.50，订单 22.00，差异 10.2%，不触发；
# 用一张预估 10.00 的 PR 造差异：200*0.0800+500*0.0120=22.00 vs 10.00）
$spec3 = '{"deptCode":"D04","expectDate":"2026-12-31","remark":"差异留痕","source":"MANUAL","lines":[{"itemCode":"' + $item1 + '","qty":"200","estPrice":"0.0500"},{"itemCode":"' + $item2 + '","qty":"500","estPrice":"0.0000"}]}'
$pr3 = NewApprovedPr $spec3
$r = Call $buyer 'Post' '/sourcing/rfqs' ('{"prId":' + $pr3 + ',"supplierCodes":["SUP0001"],"deadline":"2026-12-12T18:00:00+08:00"}')
$rfq3 = $r.data.id
$q3 = '{"supplierCode":"SUP0001","validUntil":"2026-12-31","lines":[{"itemCode":"' + $item1 + '","unitPrice":"0.0800","qty":"200"},{"itemCode":"' + $item2 + '","unitPrice":"0.0120","qty":"500"}]}'
[void](Call $buyer 'Post' "/sourcing/rfqs/$rfq3/quotes" $q3)
$aw3 = '{"selections":[{"itemCode":"' + $item1 + '","supplierCode":"SUP0001"},{"itemCode":"' + $item2 + '","supplierCode":"SUP0001"}]}'
[void](Call $buyer 'Post' "/sourcing/rfqs/$rfq3/award" $aw3)
$r = Call $buyer 'Post' '/po/orders' ('{"rfqId":' + $rfq3 + ',"supplierCode":"SUP0001"}')
$poGapId = $r.data.id
Check '差异 >20% 不阻断 -> 200' ($r.status -eq 200) "status=$($r.status) total=$($r.data.totalAmount)"
$r = Call $buyer 'Get' "/po/orders/$poGapId" ''
# 留痕在库里，接口不暴露；用 SQL 计数确认
$cnt = (docker exec -e MYSQL_PWD=root123456 -i pm-mysql mysql -uroot -N -B procuremate -e "select count(*) from po_change_log where po_id=$poGapId" 2>$null)
Check '差异 >20% 写 po_change_log' ([int]$cnt -ge 1) "rows=$cnt"

# ---------------------------------------------------------------- 详情
$r = Call $buyer 'Get' "/po/orders/$poId" ''
Check 'GET /po/orders/{id} -> 200' ($r.status -eq 200) "status=$($r.status)"
Check '详情：带供应商名与 PR 号' ($r.data.supplierName -eq $sup.name -and $r.data.prNo -ne $null) "sup=$($r.data.supplierName) expect=$($sup.name)"
Check '详情：行带 itemName 快照' ($r.data.lines[0].itemName -ne $null) "itemName=$($r.data.lines[0].itemName)"

$r = Call $buyer 'Get' '/po/orders/999999' ''
Check '详情：不存在 -> 10004/404' ($r.status -eq 404 -and $r.code -eq '10004') "status=$($r.status) code=$($r.code)"

# ---------------------------------------------------------------- 状态机
$r = Call $buyer 'Post' "/po/orders/$poId/submit" ''
Check 'submit -> PENDING_APPROVAL' ($r.status -eq 200 -and $r.data.status -eq 'PENDING_APPROVAL') "status=$($r.data.status)"
$r = Call $buyer 'Post' "/po/orders/$poId/submit" ''
Check 'submit 重复 -> 30001/409' ($r.status -eq 409 -and $r.code -eq '30001') "status=$($r.status) code=$($r.code)"

$r = Call $buyer 'Post' "/po/orders/$poId/approve" ''
Check 'approve：BUYER 无权 -> 403/10003' ($r.status -eq 403 -and $r.code -eq '10003') "status=$($r.status) code=$($r.code)"

$r = Call $mgr 'Post' "/po/orders/$poId/approve" ''
Check 'approve -> APPROVED' ($r.status -eq 200 -and $r.data.status -eq 'APPROVED') "status=$($r.data.status)"

$r = Call $mgr 'Post' "/po/orders/$poId/approve" ''
Check 'approve 重复 -> 30001/409' ($r.status -eq 409 -and $r.code -eq '30001') "status=$($r.status) code=$($r.code)"

# ---------------------------------------------------------------- 列表
$r = Call $buyer 'Get' '/po/orders?status=APPROVED&supplierCode=SUP0001&page=1&size=50' ''
Check '列表：按状态+供应商过滤' ($r.status -eq 200 -and @($r.data.items).Count -ge 1) "count=$(@($r.data.items).Count)"
Check '列表：过滤结果状态一致' ((@($r.data.items) | Where-Object { $_.status -ne 'APPROVED' }).Count -eq 0) "items=$(@($r.data.items).Count)"
Check '列表：过滤结果供应商一致' ((@($r.data.items) | Where-Object { $_.supplierCode -ne 'SUP0001' }).Count -eq 0) "items=$(@($r.data.items).Count)"

$r = Call $buyer 'Get' '/po/orders?page=1&size=999' ''
Check '列表：size 上限 100' ($r.data.size -eq 100) "size=$($r.data.size)"

$r = Call $buyer 'Get' ('/po/orders?from=' + (Get-Date -Format 'yyyy-MM-dd') + '&to=' + (Get-Date -Format 'yyyy-MM-dd')) ''
Check '列表：orderDate 当天过滤有结果' (@($r.data.items).Count -ge 1) "count=$(@($r.data.items).Count)"

# ---------------------------------------------------------------- 取消

$r = Call $buyer 'Post' "/po/orders/$poGapId/cancel" ''
Check 'cancel -> CANCELLED' ($r.status -eq 200 -and $r.data.status -eq 'CANCELLED') "status=$($r.data.status)"
$r = Call $buyer 'Post' "/po/orders/$poGapId/cancel" ''
Check 'cancel 重复 -> 30001/409' ($r.status -eq 409 -and $r.code -eq '30001') "status=$($r.status) code=$($r.code)"

# 已收货不可取消：借 SQL 造一条已收数量（inbound 属 B5b，这里只验 50004 兜底）
Sql "update po_line set received_qty=1 where po_id=$poId and line_no=1"
try {
    $r = Call $buyer 'Post' "/po/orders/$poId/cancel" ''
    Check '已收货取消 -> 50004/409' ($r.status -eq 409 -and $r.code -eq '50004') "status=$($r.status) code=$($r.code)"
} finally {
    Sql "update po_line set received_qty=0 where po_id=$poId"
}

# ---------------------------------------------------------------- 汇总
Write-Host ''
$pass = (@($results) | Where-Object { $_.pass }).Count
$fail = @($results).Count - $pass
Write-Host ("B5a verify: {0} passed, {1} failed, {2} total" -f $pass, $fail, @($results).Count)
if ($fail -gt 0) {
    @($results) | Where-Object { -not $_.pass } | ForEach-Object { Write-Host ("  FAIL: {0} => {1}" -f $_.case, $_.detail) }
    exit 1
}
