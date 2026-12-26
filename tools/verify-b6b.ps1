# B6b 发票列表端点端到端验证（前端「发票与三单匹配」页面配套）
# 运行方式（必须）：powershell -NoProfile -ExecutionPolicy Bypass -File .\tools\verify-b6b.ps1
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
    $spec = '{"deptCode":"D04","expectDate":"2026-12-31","remark":"B6b 冒烟：发票列表","source":"MANUAL","lines":[{"itemCode":"' + $item + '","qty":"' + $qty + '","estPrice":"' + $price + '"}]}'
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

# 准备两张发票：一张 MATCHED（全收全票 + 发票号 LISTTOKEN-A），一张 MISMATCH（部分收货 QTY_DIFF + 发票号 LISTTOKEN-B）
$runLeaf = Get-Date -Format 'HHmmss'
$tokenA = 'LT-A-' + $runLeaf
$tokenB = 'LT-B-' + $runLeaf
$po1 = New-ApprovedPo 200 '16.2000'
[void](Receive $po1.poId $po1.lineId 200)
$r = Call $mgr 'Post' '/settlement/invoices' ('{"poId":' + $po1.poId + ',"amount":"3564.0000","taxAmount":"324.0000","invoiceDate":"2026-12-25","invoiceNo":"' + $tokenA + '"}')
$inv1 = $r.data.id
[void](Call $mgr 'Post' "/settlement/invoices/$inv1/match" '')

$po2 = New-ApprovedPo 200 '16.2000'
[void](Receive $po2.poId $po2.lineId 100)
$r = Call $mgr 'Post' '/settlement/invoices' ('{"poId":' + $po2.poId + ',"amount":"3240.0000","taxAmount":"0.0000","invoiceDate":"2026-12-26","invoiceNo":"' + $tokenB + '"}')
$inv2 = $r.data.id
[void](Call $mgr 'Post' "/settlement/invoices/$inv2/match" '')

# ---------------------------------------------------------------- 1. 基础分页与字段
$r = Call $buyer 'Get' '/settlement/invoices?page=1&size=10' ''
Check '列表：200 / code=0' ($r.status -eq 200 -and $r.code -eq '0') "status=$($r.status) code=$($r.code)"
Check '列表：total 至少 2、items 非空' ($r.data.total -ge 2 -and @($r.data.items).Count -ge 1) "total=$($r.data.total) count=$(@($r.data.items).Count)"
Check '列表：回显 page=1 size=10' ($r.data.page -eq 1 -and $r.data.size -eq 10) "page=$($r.data.page) size=$($r.data.size)"

$head = @($r.data.items)[0]
Check '列表项：字段齐全（单号/订单号/供应商/金额/税额/净额/状态/创建时间）' ($head.no -and $head.poNo -and $head.supplierCode -and $head.supplierName -and $head.invoiceDate -and $head.status -and $head.createdAt -and $null -ne $head.amount) "no=$($head.no) poNo=$($head.poNo) supplier=$($head.supplierName)"
Check '列表项：净额 = 含税额 - 税额' (([decimal]$head.netAmount) -eq (([decimal]$head.amount) - ([decimal]$head.taxAmount))) "net=$($head.netAmount) amount=$($head.amount) tax=$($head.taxAmount)"

# ---------------------------------------------------------------- 2. 筛选：status / keyword / poId / supplierCode
$r = Call $buyer 'Get' '/settlement/invoices?status=mismatch&page=1&size=100' ''
$allMismatch = (@($r.data.items) | Where-Object { $_.status -ne 'MISMATCH' }).Count -eq 0
Check '筛选 status=mismatch（小写归一化）：只返回 MISMATCH' ($r.code -eq '0' -and $allMismatch) "count=$(@($r.data.items).Count)"
$hitInv2 = @(@($r.data.items) | Where-Object { $_.id -eq $inv2 }).Count
Check '筛选 status=mismatch：包含本次的第二张发票' ($hitInv2 -eq 1) "hit=$hitInv2"

$r = Call $buyer 'Get' ("/settlement/invoices?keyword=$tokenA&page=1&size=100") ''
Check '筛选 keyword：按供应商发票号命中第一张' ($r.code -eq '0' -and @($r.data.items).Count -eq 1 -and $r.data.items[0].id -eq $inv1) "count=$(@($r.data.items).Count) id=$($r.data.items[0].id)"
Check '筛选 keyword：命中项 matchResult=MATCHED 且带 matchedAt' ($r.data.items[0].matchResult -eq 'MATCHED' -and $null -ne $r.data.items[0].matchedAt) "matchResult=$($r.data.items[0].matchResult) matchedAt=$($r.data.items[0].matchedAt)"

$r = Call $buyer 'Get' ('/settlement/invoices?poId=' + $po1.poId + '&page=1&size=100') ''
$allPo1 = (@($r.data.items) | Where-Object { $_.poId -ne $po1.poId }).Count -eq 0
Check '筛选 poId：只返回该订单的发票' ($r.code -eq '0' -and $allPo1 -and @($r.data.items).Count -ge 1 -and $r.data.items[0].poNo.StartsWith('PO')) "count=$(@($r.data.items).Count) poNo=$($r.data.items[0].poNo)"

$r = Call $buyer 'Get' '/settlement/invoices?supplierCode=SUP0001&page=1&size=100' ''
$allSup1 = (@($r.data.items) | Where-Object { $_.supplierCode -ne 'SUP0001' }).Count -eq 0
Check '筛选 supplierCode：只返回该供应商' ($r.code -eq '0' -and $allSup1 -and @($r.data.items).Count -ge 1) "count=$(@($r.data.items).Count)"

$r = Call $buyer 'Get' '/settlement/invoices?keyword=ZZZ-NO-HIT-999&page=1&size=10' ''
Check '筛选不命中：返回空列表 total=0' ($r.code -eq '0' -and @($r.data.items).Count -eq 0 -and $r.data.total -eq 0) "total=$($r.data.total)"

# ---------------------------------------------------------------- 3. 参数与权限
$r = Call $buyer 'Get' '/settlement/invoices?status=UNKNOWN&page=1&size=10' ''
Check '非法状态 → 400 / 10001' ($r.status -eq 400 -and $r.code -eq '10001') "status=$($r.status) code=$($r.code)"

$r = Call $buyer 'Get' '/settlement/invoices?size=999&page=1' ''
Check 'size 超上限 → 夹到 100' ($r.code -eq '0' -and $r.data.size -eq 100) "size=$($r.data.size)"

$r = Call $buyer 'Get' '/settlement/invoices?page=0&size=0' ''
Check 'page/size 非法 → 回退 1 / 20' ($r.code -eq '0' -and $r.data.page -eq 1 -and $r.data.size -eq 20) "page=$($r.data.page) size=$($r.data.size)"

$r = Call $wh 'Get' '/settlement/invoices?page=1&size=5' ''
Check '权限：仓管可读列表（只读口径）' ($r.status -eq 200 -and $r.code -eq '0') "status=$($r.status) code=$($r.code)"

$r = Call $null 'Get' '/settlement/invoices?page=1&size=5' ''
Check '权限：未认证 → 401 / 10002' ($r.status -eq 401 -and $r.code -eq '10002') "status=$($r.status) code=$($r.code)"

# ---------------------------------------------------------------- 汇总
$total = $results.Count
$passed = @($results | Where-Object { $_.pass }).Count
Write-Host ''
Write-Host ("===== B6b 发票列表：{0}/{1} 通过 =====" -f $passed, $total)
if ($passed -ne $total) {
    $results | Where-Object { -not $_.pass } | ForEach-Object { Write-Host ("FAIL: {0}  {1}" -f $_.case, $_.detail) }
    exit 1
}
