# B6 三单匹配端到端验证（docs/03 3.9，3 个端点 + docs/07 边界 23–25）
# 运行方式（必须）：powershell -NoProfile -ExecutionPolicy Bypass -File .\tools\verify-b6.ps1
# 注意：
#   1) 本文件必须保存为 UTF-8 with BOM，否则 Windows PowerShell 5.1 按 GBK 读取，中文断言全部假失败。
#   2) 断言里比较中文用 .Contains()，不要用 -like。
#   3) 单元素数组会被 ConvertFrom-Json 拆成对象，数量断言一律用 @() 包一层。
#   4) 传给 Call 的 JSON 如果是拼出来的，必须用 () 括起来（PS 参数模式会把 + 拆成多个参数）。
# 前置：应用已在 8080 启动；数据库已 seed（含 admin/mgr01/buyer01/wh01）。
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

$r = Call $buyer 'Get' '/mdm/items?page=1&size=1&enabled=true' ''
$item = $r.data.items[0].code

# 一张审批通过的 PO + 行（可选全额收货），返回 poId / lineId / 行金额
function New-ApprovedPo([int]$qty, [string]$price) {
    $spec = '{"deptCode":"D04","expectDate":"2026-12-31","remark":"B6 冒烟：三单匹配","source":"MANUAL","lines":[{"itemCode":"' + $item + '","qty":"' + $qty + '","estPrice":"' + $price + '"}]}'
    $pr = Call $buyer 'Post' '/pr/requisitions' $spec
    [void](Call $buyer 'Post' "/pr/requisitions/$($pr.data.id)/submit" '')
    [void](Call $mgr 'Post' "/pr/requisitions/$($pr.data.id)/approve" '{"decision":"APPROVE","comment":"同意"}')
    $po = Call $buyer 'Post' '/po/orders' ('{"prId":' + $pr.data.id + ',"supplierCode":"SUP0001"}')
    [void](Call $buyer 'Post' "/po/orders/$($po.data.id)/submit" '')
    [void](Call $mgr 'Post' "/po/orders/$($po.data.id)/approve" '')
    $detail = Call $buyer 'Get' "/po/orders/$($po.data.id)" ''
    return @{ poId = $po.data.id; lineId = $detail.data.lines[0].id; amount = [decimal]$detail.data.totalAmount }
}

function Receive([int]$poId, [int]$lineId, [int]$qty) {
    $body = '{"poId":' + $poId + ',"lines":[{"poLineId":' + $lineId + ',"qty":"' + $qty + '","qualifiedQty":"' + $qty + '","rejectQty":"0"}]}'
    $created = Call $wh 'Post' '/inbound/receipts' $body
    [void](Call $wh 'Post' "/inbound/receipts/$($created.data.id)/post" '')
    return $created.data.id
}

# ---------------------------------------------------------------- 1. 全收 + 全额开票 → MATCHED
$po1 = New-ApprovedPo 200 '16.2000'
[void](Receive $po1.poId $po1.lineId 200)

$r = Call $mgr 'Post' '/settlement/invoices' ('{"poId":' + $po1.poId + ',"amount":"3240.0000","taxAmount":"0.0000","invoiceDate":"2026-12-25","invoiceNo":" 04412001 "}')
$inv1 = $r.data.id
Check '登记发票：成功且状态 REGISTERED' ($r.status -eq 200 -and $r.code -eq '0' -and $r.data.status -eq 'REGISTERED') "code=$($r.code) status=$($r.data.status)"
Check '登记发票：内部单号 INV 前缀' ($r.data.no.StartsWith('INV')) "no=$($r.data.no)"
Check '登记发票：供应商取自订单' ($r.data.supplierCode -eq 'SUP0001') "supplier=$($r.data.supplierCode)"
Check '登记发票：供应商发票号去空格' ($r.data.invoiceNo -eq '04412001') "invoiceNo=[$($r.data.invoiceNo)]"
Check '登记发票：净额 = 含税 - 税额' ([decimal]$r.data.netAmount -eq 3240) "net=$($r.data.netAmount)"
Check '登记发票：未超 110% 时无告警' ($null -eq $r.data.warning) "warning=$($r.data.warning)"

$r = Call $mgr 'Post' "/settlement/invoices/$inv1/match" ''
Check '匹配：全收全额 → 200 / code=0' ($r.status -eq 200 -and $r.code -eq '0') "status=$($r.status) code=$($r.code)"
Check '匹配：result=MATCHED' ($r.data.result -eq 'MATCHED') "result=$($r.data.result)"
Check '匹配：发票状态推进 MATCHED' ($r.data.status -eq 'MATCHED') "status=$($r.data.status)"
Check '匹配：容差回显 0.02 / 0.01' ([decimal]$r.data.tolerance.qtyPct -eq 0.02 -and [decimal]$r.data.tolerance.amountPct -eq 0.01) "tolerance=$($r.data.tolerance.qtyPct)/$($r.data.tolerance.amountPct)"
Check '匹配：应收金额 3240' ([decimal]$r.data.receivedAmount -eq 3240) "received=$($r.data.receivedAmount)"
Check '匹配：累计开票 3240' ([decimal]$r.data.invoicedAmount -eq 3240) "invoiced=$($r.data.invoicedAmount)"
Check '匹配：行级明细四项口径' (@($r.data.diffDetail).Count -eq 1 -and [decimal]$r.data.diffDetail[0].poQty -eq 200 -and [decimal]$r.data.diffDetail[0].grQty -eq 200 -and [decimal]$r.data.diffDetail[0].invoicedQty -eq 200 -and [decimal]$r.data.diffDetail[0].diffQty -eq 0) "poQty=$($r.data.diffDetail[0].poQty) grQty=$($r.data.diffDetail[0].grQty) invoicedQty=$($r.data.diffDetail[0].invoicedQty)"

$r = Call $buyer 'Get' "/settlement/invoices/$inv1" ''
Check '详情：状态 MATCHED 且带最近匹配' ($r.status -eq 200 -and $r.code -eq '0' -and $r.data.status -eq 'MATCHED' -and $r.data.match.result -eq 'MATCHED') "status=$($r.data.status) result=$($r.data.match.result)"
Check '详情：带出 PO 号' ($r.data.poNo -eq "PO$(Get-Date -Format 'yyyyMM')" -or $r.data.poNo.Length -gt 10) "poNo=$($r.data.poNo)"

$r = Call $mgr 'Post' "/settlement/invoices/$inv1/match" ''
Check '重算：MATCHED 发票可重复匹配（幂等重算）' ($r.status -eq 200 -and $r.code -eq '0' -and $r.data.result -eq 'MATCHED') "code=$($r.code) result=$($r.data.result)"

$r = Call $buyer 'Get' '/settlement/invoices/999999' ''
Check '详情：不存在 → 404 / 10004' ($r.status -eq 404 -and $r.code -eq '10004') "status=$($r.status) code=$($r.code)"

# ---------------------------------------------------------------- 2. 部分收货开全款 → QTY_DIFF（边界 24）
$po2 = New-ApprovedPo 200 '16.2000'
[void](Receive $po2.poId $po2.lineId 100)
$r = Call $mgr 'Post' '/settlement/invoices' ('{"poId":' + $po2.poId + ',"amount":"3240.0000","taxAmount":"0.0000","invoiceDate":"2026-12-25"}')
$inv2 = $r.data.id
$r = Call $mgr 'Post' "/settlement/invoices/$inv2/match" ''
Check '部分收货：差异不阻断，HTTP 200 / code=70001' ($r.status -eq 200 -and $r.code -eq '70001') "status=$($r.status) code=$($r.code)"
Check '部分收货：result=QTY_DIFF' ($r.data.result -eq 'QTY_DIFF') "result=$($r.data.result)"
Check '部分收货：差异明细 grQty=100 / diffQty=100' ([decimal]$r.data.diffDetail[0].grQty -eq 100 -and [decimal]$r.data.diffDetail[0].diffQty -eq 100) "grQty=$($r.data.diffDetail[0].grQty) diffQty=$($r.data.diffDetail[0].diffQty)"
$d = Call $buyer 'Get' "/settlement/invoices/$inv2" ''
Check '部分收货：发票状态标记 MISMATCH' ($d.data.status -eq 'MISMATCH' -and $d.data.match.result -eq 'QTY_DIFF') "status=$($d.data.status) result=$($d.data.match.result)"

# ---------------------------------------------------------------- 3. 金额差 > 1% → AMOUNT_DIFF + 110% 告警（边界 25）
$po3 = New-ApprovedPo 200 '16.2000'
[void](Receive $po3.poId $po3.lineId 200)
$r = Call $mgr 'Post' '/settlement/invoices' ('{"poId":' + $po3.poId + ',"amount":"3600.0000","taxAmount":"0.0000","invoiceDate":"2026-12-25"}')
$inv3 = $r.data.id
$r = Call $mgr 'Post' "/settlement/invoices/$inv3/match" ''
Check '金额超差：200 / code=70001 且 result=AMOUNT_DIFF' ($r.status -eq 200 -and $r.code -eq '70001' -and $r.data.result -eq 'AMOUNT_DIFF') "code=$($r.code) result=$($r.data.result)"
$r = Call $mgr 'Post' '/settlement/invoices' ('{"poId":' + $po3.poId + ',"amount":"100.0000","taxAmount":"0.0000","invoiceDate":"2026-12-26"}')
Check '超额开票：登记成功但带 110% 告警' ($r.status -eq 200 -and $r.code -eq '0' -and $r.data.warning.Contains('110%')) "warning=$($r.data.warning)"

# ---------------------------------------------------------------- 4. 1 分钱容差 → MATCHED（边界 23）
$po4 = New-ApprovedPo 200 '16.2000'
[void](Receive $po4.poId $po4.lineId 200)
$r = Call $mgr 'Post' '/settlement/invoices' ('{"poId":' + $po4.poId + ',"amount":"3240.0100","taxAmount":"0.0000","invoiceDate":"2026-12-25"}')
$inv4 = $r.data.id
$r = Call $mgr 'Post' "/settlement/invoices/$inv4/match" ''
Check '1 分钱：在 1% 容差内 → MATCHED' ($r.status -eq 200 -and $r.code -eq '0' -and $r.data.result -eq 'MATCHED') "code=$($r.code) result=$($r.data.result)"

# ---------------------------------------------------------------- 5. 含税票 → 按净额比对
$po5 = New-ApprovedPo 200 '16.2000'
[void](Receive $po5.poId $po5.lineId 200)
$r = Call $mgr 'Post' '/settlement/invoices' ('{"poId":' + $po5.poId + ',"amount":"3564.0000","taxAmount":"324.0000","invoiceDate":"2026-12-25"}')
$inv5 = $r.data.id
Check '含税票：净额 = 3564 - 324 = 3240' ([decimal]$r.data.netAmount -eq 3240) "net=$($r.data.netAmount)"
$r = Call $mgr 'Post' "/settlement/invoices/$inv5/match" ''
Check '含税票：按净额比对 → MATCHED' ($r.status -eq 200 -and $r.code -eq '0' -and $r.data.result -eq 'MATCHED') "code=$($r.code) result=$($r.data.result)"

# ---------------------------------------------------------------- 6. 分次开票：累计口径
$po6 = New-ApprovedPo 200 '16.2000'
[void](Receive $po6.poId $po6.lineId 200)
$r = Call $mgr 'Post' '/settlement/invoices' ('{"poId":' + $po6.poId + ',"amount":"1620.0000","taxAmount":"0.0000","invoiceDate":"2026-12-20"}')
$inv6a = $r.data.id
$r = Call $mgr 'Post' "/settlement/invoices/$inv6a/match" ''
Check '分次开票：首张不足额 → AMOUNT_DIFF' ($r.code -eq '70001' -and $r.data.result -eq 'AMOUNT_DIFF') "code=$($r.code) result=$($r.data.result)"
$r = Call $mgr 'Post' '/settlement/invoices' ('{"poId":' + $po6.poId + ',"amount":"1620.0000","taxAmount":"0.0000","invoiceDate":"2026-12-26"}')
$inv6b = $r.data.id
$r = Call $mgr 'Post' "/settlement/invoices/$inv6b/match" ''
Check '分次开票：第二张补足 → MATCHED（累计 3240）' ($r.code -eq '0' -and $r.data.result -eq 'MATCHED' -and [decimal]$r.data.invoicedAmount -eq 3240) "result=$($r.data.result) invoiced=$($r.data.invoicedAmount)"

# ---------------------------------------------------------------- 7. 无收货记录 → 70002
$po7 = New-ApprovedPo 100 '16.2000'
$r = Call $mgr 'Post' '/settlement/invoices' ('{"poId":' + $po7.poId + ',"amount":"1620.0000","taxAmount":"0.0000","invoiceDate":"2026-12-25"}')
$inv7 = $r.data.id
$r = Call $mgr 'Post' "/settlement/invoices/$inv7/match" ''
Check '无收货：匹配 → 400 / 70002' ($r.status -eq 400 -and $r.code -eq '70002') "status=$($r.status) code=$($r.code)"

# ---------------------------------------------------------------- 8. 关联无效 → 70002
$r = Call $mgr 'Post' '/settlement/invoices' '{"poId":999999,"amount":"100.0000","taxAmount":"0.0000","invoiceDate":"2026-12-25"}'
Check '登记：PO 不存在 → 400 / 70002' ($r.status -eq 400 -and $r.code -eq '70002') "status=$($r.status) code=$($r.code)"

$po8 = New-ApprovedPo 100 '16.2000'
[void](Call $buyer 'Post' "/po/orders/$($po8.poId)/cancel" '')
$r = Call $mgr 'Post' '/settlement/invoices' ('{"poId":' + $po8.poId + ',"amount":"1620.0000","taxAmount":"0.0000","invoiceDate":"2026-12-25"}')
Check '登记：PO 已取消 → 400 / 70002' ($r.status -eq 400 -and $r.code -eq '70002') "status=$($r.status) code=$($r.code)"

# ---------------------------------------------------------------- 9. 参数与权限
$r = Call $mgr 'Post' '/settlement/invoices' ('{"poId":' + $po7.poId + ',"amount":"0","taxAmount":"0.0000","invoiceDate":"2026-12-25"}')
Check '参数：金额为 0 → 400 / 10001' ($r.status -eq 400 -and $r.code -eq '10001') "status=$($r.status) code=$($r.code)"
$r = Call $mgr 'Post' '/settlement/invoices' ('{"poId":' + $po7.poId + ',"amount":"10.0000","taxAmount":"-1.0000","invoiceDate":"2026-12-25"}')
Check '参数：税额为负 → 400 / 10001' ($r.status -eq 400 -and $r.code -eq '10001') "status=$($r.status) code=$($r.code)"
$r = Call $wh 'Post' '/settlement/invoices' ('{"poId":' + $po7.poId + ',"amount":"10.0000","taxAmount":"0.0000","invoiceDate":"2026-12-25"}')
Check '权限：仓管登记发票 → 403 / 10003' ($r.status -eq 403 -and $r.code -eq '10003') "status=$($r.status) code=$($r.code)"
$r = Call $null 'Get' '/settlement/invoices/1' ''
Check '权限：未认证 → 401 / 10002' ($r.status -eq 401 -and $r.code -eq '10002') "status=$($r.status) code=$($r.code)"

# ---------------------------------------------------------------- 汇总
$total = $results.Count
$passed = @($results | Where-Object { $_.pass }).Count
Write-Host ''
Write-Host ("===== B6 三单匹配：{0}/{1} 通过 =====" -f $passed, $total)
if ($passed -ne $total) {
    $results | Where-Object { -not $_.pass } | ForEach-Object { Write-Host ("FAIL: {0}  {1}" -f $_.case, $_.detail) }
    exit 1
}
