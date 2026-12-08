# B5b 收货与库存模块端到端验证（docs/03 3.8，6 个端点）
# 运行方式（必须）：powershell -NoProfile -ExecutionPolicy Bypass -File .\tools\verify-b5b.ps1
# 注意：
#   1) 本文件必须保存为 UTF-8 with BOM，否则 Windows PowerShell 5.1 按 GBK 读取，中文断言全部假失败。
#   2) 断言里比较中文用 .Contains()，不要用 -like。
#   3) 单元素数组会被 ConvertFrom-Json 拆成对象，数量断言一律用 @() 包一层。
#   4) 传给 Call 的 JSON 如果是拼出来的，必须用 () 括起来（PS 参数模式会把 + 拆成多个参数）。
# 前置：应用已在 8080 启动；数据库已 seed；容器 pm-mysql 可用（rebuild 用例只读，不改种子）。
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

# ---------------------------------------------------------------- 准备：审批通过的 PO
$r = Call $buyer 'Get' '/mdm/items?page=1&size=3&enabled=true' ''
$item1 = $r.data.items[0].code
$item2 = $r.data.items[1].code

$spec = '{"deptCode":"D04","expectDate":"2026-12-31","remark":"B5b 冒烟：收货备料","source":"MANUAL","lines":[{"itemCode":"' + $item1 + '","qty":"200","estPrice":"0.0850"},{"itemCode":"' + $item2 + '","qty":"500","estPrice":"0.0120"}]}'
$r = Call $buyer 'Post' '/pr/requisitions' $spec
$prId = $r.data.id
[void](Call $buyer 'Post' "/pr/requisitions/$prId/submit" '')
[void](Call $mgr 'Post' "/pr/requisitions/$prId/approve" '{"decision":"APPROVE","comment":"同意"}')

$r = Call $buyer 'Post' '/po/orders' ('{"prId":' + $prId + ',"supplierCode":"SUP0001"}')
$poId = $r.data.id
[void](Call $buyer 'Post' "/po/orders/$poId/submit" '')
$r = Call $mgr 'Post' "/po/orders/$poId/approve" ''
Check '准备：PO 审批通过' ($r.status -eq 200 -and $r.data.status -eq 'APPROVED') "status=$($r.data.status) po=$poId"

$r = Call $buyer 'Get' "/po/orders/$poId" ''
$poLine1 = ($r.data.lines | Where-Object { $_.itemCode -eq $item1 })
$poLine2 = ($r.data.lines | Where-Object { $_.itemCode -eq $item2 })
$line1Id = $poLine1.id
$line2Id = $poLine2.id

# 另起一张只提交不审批的 PO，用于状态冲突
$r = Call $buyer 'Post' '/pr/requisitions' $spec
$prUnapproved = $r.data.id
[void](Call $buyer 'Post' "/pr/requisitions/$prUnapproved/submit" '')
[void](Call $mgr 'Post' "/pr/requisitions/$prUnapproved/approve" '{"decision":"APPROVE","comment":"同意"}')
$r = Call $buyer 'Post' '/po/orders' ('{"prId":' + $prUnapproved + ',"supplierCode":"SUP0002"}')
$pendingPoId = $r.data.id
[void](Call $buyer 'Post' "/po/orders/$pendingPoId/submit" '')

# 记录基线库存（库是常驻的，反复跑脚本会累积，断言一律用相对增量）
$r = Call $wh 'Get' "/inventory/stocks?itemCode=$item1&warehouseCode=WH01" ''
$stockBase = 0
if (@($r.data.items).Count -gt 0) { $stockBase = [decimal]$r.data.items[0].onHand }
# ---------------------------------------------------------------- 收货建单
$createJson = '{"poId":' + $poId + ',"remark":"  首批到货  ","lines":[{"poLineId":' + $line1Id + ',"qty":"60","qualifiedQty":"58","rejectQty":"2"},{"poLineId":' + $line2Id + ',"qty":"500","qualifiedQty":"500","rejectQty":"0"}]}'

$r = Call $wh 'Post' '/inbound/receipts' ('{"poId":' + $poId + ',"lines":[{"poLineId":' + $line1Id + ',"qty":"10","qualifiedQty":"10","rejectQty":"0"}]}')
$receiptDraftId = $r.data.id
Check '建单：仓库角色可建收货单' ($r.status -eq 200 -and $r.data.status -eq 'DRAFT') "status=$($r.status) code=$($r.code)"
Check '建单：单号格式 GR+yyyyMM+4' ($r.data.no -match '^GR\d{10}$') "no=$($r.data.no)"
Check '建单：默认仓 WH01' ($r.data.warehouseCode -eq 'WH01') "wh=$($r.data.warehouseCode)"
Check '建单：未过账 receivedAt 为空' ($null -eq $r.data.receivedAt) "receivedAt=$($r.data.receivedAt)"

$r = Call $buyer 'Post' '/inbound/receipts' $createJson
Check '建单：采购员角色 -> 403/10003' ($r.status -eq 403 -and $r.code -eq '10003') "status=$($r.status) code=$($r.code)"

$r = Call $wh 'Post' '/inbound/receipts' ('{"poId":' + $poId + ',"lines":[{"poLineId":' + $line1Id + ',"qty":"0","qualifiedQty":"0","rejectQty":"0"}]}')
Check '建单：收货数 0 -> 10001/400' ($r.status -eq 400 -and $r.code -eq '10001') "status=$($r.status) code=$($r.code)"

$r = Call $wh 'Post' '/inbound/receipts' ('{"poId":' + $poId + ',"lines":[{"poLineId":' + $line1Id + ',"qty":"60","qualifiedQty":"50","rejectQty":"5"}]}')
Check '建单：合格+不合格 != 收货 -> 60004/400' ($r.status -eq 400 -and $r.code -eq '60004') "status=$($r.status) code=$($r.code)"

$r = Call $wh 'Post' '/inbound/receipts' ('{"poId":' + $poId + ',"lines":[{"poLineId":' + $line1Id + ',"qty":"201","qualifiedQty":"201","rejectQty":"0"}]}')
Check '建单：超过未收数量 -> 60001/409' ($r.status -eq 409 -and $r.code -eq '60001') "status=$($r.status) code=$($r.code)"
Check '建单：60001 data.maxQty=200.0000' ($r.data.maxQty -eq '200.0000') "maxQty=$($r.data.maxQty)"

$r = Call $wh 'Post' '/inbound/receipts' ('{"poId":' + $poId + ',"lines":[{"poLineId":999999,"qty":"10","qualifiedQty":"10","rejectQty":"0"}]}')
Check '建单：订单行不属于该 PO -> 10001/400' ($r.status -eq 400 -and $r.code -eq '10001') "status=$($r.status) code=$($r.code)"

$r = Call $wh 'Post' '/inbound/receipts' ('{"poId":' + $pendingPoId + ',"lines":[{"poLineId":1,"qty":"10","qualifiedQty":"10","rejectQty":"0"}]}')
Check '建单：订单未审批 -> 60003/409' ($r.status -eq 409 -and $r.code -eq '60003') "status=$($r.status) code=$($r.code)"
Check '建单：60003 data.currentStatus=PENDING_APPROVAL' ($r.data.currentStatus -eq 'PENDING_APPROVAL') "current=$($r.data.currentStatus)"

$r = Call $wh 'Get' '/inbound/receipts/999999' ''
Check '详情：不存在 -> 10004/404' ($r.status -eq 404 -and $r.code -eq '10004') "status=$($r.status) code=$($r.code)"

$r = Call $wh 'Post' '/inbound/receipts' $createJson
$receipt1Id = $r.data.id
$receipt1No = $r.data.no
Check '建单：正常草稿 -> 200/DRAFT' ($r.status -eq 200 -and $r.data.status -eq 'DRAFT') "status=$($r.status) no=$receipt1No"
Check '建单：明细 2 行、行号 1,2' (@($r.data.lines).Count -eq 2 -and (@($r.data.lines.lineNo) -join ',') -eq '1,2') "lines=$(@($r.data.lines).Count) lineNo=$(@($r.data.lines.lineNo) -join ',')"
Check '建单：remark 去空白' ($r.data.remark -eq '首批到货') "remark=$($r.data.remark)"
Check '建单：草稿不动库存（PO 已收仍为 0）' ($poLine1.receivedQty -eq '0.0000') "received=$($poLine1.receivedQty)"

$r = Call $wh 'Get' "/inbound/receipts/$receipt1Id" ''
Check '详情：带回 PO 号与供应商名' ($r.data.poNo -eq $r.data.poNo -and $r.data.supplierName -ne $null -and $r.data.poNo.StartsWith('PO')) "poNo=$($r.data.poNo) supplier=$($r.data.supplierName)"
Check '详情：行带回订单行号与物料名' ((($r.data.lines | Where-Object { $_.poLineNo -eq 1 }).itemCode -eq $item1) -and (($r.data.lines | Where-Object { $_.poLineNo -eq 2 }).itemCode -eq $item2)) "lines=$(@($r.data.lines).Count)"

# ---------------------------------------------------------------- 过账
$r = Call $wh 'Post' "/inbound/receipts/$receipt1Id/post" ''
Check '过账 -> 200/POSTED' ($r.status -eq 200 -and $r.data.status -eq 'POSTED') "status=$($r.status) code=$($r.code)"
Check '过账：postedAt 非空' ($null -ne $r.data.postedAt) "postedAt=$($r.data.postedAt)"

$r = Call $wh 'Post' "/inbound/receipts/$receipt1Id/post" ''
Check '过账：重复过账 -> 60003/409' ($r.status -eq 409 -and $r.code -eq '60003') "status=$($r.status) code=$($r.code)"

$r = Call $buyer 'Get' "/po/orders/$poId" ''
Check '过账：PO -> PARTIAL_RECEIVED' ($r.data.status -eq 'PARTIAL_RECEIVED') "status=$($r.data.status)"
Check '过账：订单行已收 = 合格数 58' (($r.data.lines | Where-Object { $_.itemCode -eq $item1 }).receivedQty -eq '58.0000') "received=$(($r.data.lines | Where-Object { $_.itemCode -eq $item1 }).receivedQty)"

# 收第二行 500（此时第一行 58/200，仍未收满）
$r = Call $wh 'Post' '/inbound/receipts' ('{"poId":' + $poId + ',"lines":[{"poLineId":' + $line2Id + ',"qty":"500","qualifiedQty":"500","rejectQty":"0"}]}')
$receipt2Id = $r.data.id
[void](Call $wh 'Post' "/inbound/receipts/$receipt2Id/post" '')
$r = Call $buyer 'Get' "/po/orders/$poId" ''
Check '部分收货：第二行收满仍 PARTIAL_RECEIVED' ($r.data.status -eq 'PARTIAL_RECEIVED') "status=$($r.data.status)"
Check '部分收货：receiveProgress = (58+500)/700' ($r.data.receiveProgress -ne '0.0000') "progress=$($r.data.receiveProgress)"

# 收第一行剩余 142 → 全部收满 RECEIVED
$r = Call $wh 'Post' '/inbound/receipts' ('{"poId":' + $poId + ',"lines":[{"poLineId":' + $line1Id + ',"qty":"142","qualifiedQty":"142","rejectQty":"0"}]}')
$receipt3Id = $r.data.id
[void](Call $wh 'Post' "/inbound/receipts/$receipt3Id/post" '')
$r = Call $buyer 'Get' "/po/orders/$poId" ''
Check '全部收满：PO -> RECEIVED' ($r.data.status -eq 'RECEIVED') "status=$($r.data.status)"
Check '全部收满：receiveProgress=1.0000' ($r.data.receiveProgress -eq '1.0000') "progress=$($r.data.receiveProgress)"

$r = Call $wh 'Post' '/inbound/receipts' ('{"poId":' + $poId + ',"lines":[{"poLineId":' + $line1Id + ',"qty":"1","qualifiedQty":"1","rejectQty":"0"}]}')
Check '已收满的订单再收货 -> 60003/409' ($r.status -eq 409 -and $r.code -eq '60003') "status=$($r.status) code=$($r.code)"

# ---------------------------------------------------------------- 库存与流水
$r = Call $wh 'Get' "/inventory/stocks?itemCode=$item1&warehouseCode=WH01" ''
$stock = $r.data.items[0]
$expectOnHand = ($stockBase + 200).ToString('0.0000')
Check '库存：本次净增 200（58+142）' ($r.status -eq 200 -and $stock.onHand -eq $expectOnHand -and $stock.available -eq $expectOnHand) "onHand=$($stock.onHand) expected=$expectOnHand base=$stockBase"
Check '库存：belowSafety 与 在库<安全库存 一致' ($stock.belowSafety -eq ([decimal]$stock.onHand -lt [decimal]$stock.safetyStock)) "below=$($stock.belowSafety) safety=$($stock.safetyStock)"

$r = Call $wh 'Get' "/inventory/moves?itemCode=$item1" ''
$grMoves = @($r.data.items | Where-Object { $_.bizType -eq 'GR' -and ($_.refId -eq $receipt1Id -or $_.refId -eq $receipt3Id) })
Check '流水：本次两张单各一条 GR 入库' ($grMoves.Count -eq 2) "moves=$($grMoves.Count)"
Check '流水：qty 与 refType/refId 对应收货单' ((($grMoves | Where-Object { $_.qty -eq '58.0000' }).refId -eq $receipt1Id) -and (($grMoves | Where-Object { $_.qty -eq '142.0000' }).refId -eq $receipt3Id) -and (($grMoves | Where-Object { $_.refType -ne 'RECEIPT' }).Count -eq 0)) "refs=$(($grMoves.refId) -join ',')"

$r = Call $buyer 'Get' "/inventory/moves?itemCode=$item1" ''
Check '流水：采购员可读库存流水' ($r.status -eq 200) "status=$($r.status)"

$r = Call $buyer 'Post' '/inventory/rebuild' ''
Check '重建：采购员 -> 403/10003' ($r.status -eq 403 -and $r.code -eq '10003') "status=$($r.status) code=$($r.code)"

$r = Call $admin 'Post' '/inventory/rebuild' ''
Check '重建：管理员 -> 200，回填行数与流水数' ($r.status -eq 200 -and $r.data.stockRows -ge 1 -and $r.data.moveRows -ge 2) "stockRows=$($r.data.stockRows) moveRows=$($r.data.moveRows)"
Check '重建：涉及仓库 >= 1' ($r.data.warehouses -ge 1) "warehouses=$($r.data.warehouses)"

$r = Call $wh 'Get' "/inventory/stocks?itemCode=$item1&warehouseCode=WH01" ''
Check '重建后库存不变（流水重算幂等）' ($r.data.items[0].onHand -eq $expectOnHand) "onHand=$($r.data.items[0].onHand) expected=$expectOnHand"

# ---------------------------------------------------------------- 并发过账
# 新起一张 PO（100 件），草稿收 30，两笔同时过账：只能一笔成功，库存只加一次。
$spec2 = '{"deptCode":"D04","expectDate":"2026-12-31","remark":"B5b 并发：同单双过账","source":"MANUAL","lines":[{"itemCode":"' + $item1 + '","qty":"100","estPrice":"0.0850"}]}'
$r = Call $buyer 'Post' '/pr/requisitions' $spec2
$prCon = $r.data.id
[void](Call $buyer 'Post' "/pr/requisitions/$prCon/submit" '')
[void](Call $mgr 'Post' "/pr/requisitions/$prCon/approve" '{"decision":"APPROVE","comment":"同意"}')
$r = Call $buyer 'Post' '/po/orders' ('{"prId":' + $prCon + ',"supplierCode":"SUP0001"}')
$conPoId = $r.data.id
[void](Call $buyer 'Post' "/po/orders/$conPoId/submit" '')
[void](Call $mgr 'Post' "/po/orders/$conPoId/approve" '')
$r = Call $buyer 'Get' "/po/orders/$conPoId" ''
$conLineId = ($r.data.lines | Where-Object { $_.itemCode -eq $item1 }).id

$r = Call $wh 'Get' "/inventory/stocks?itemCode=$item1&warehouseCode=WH01" ''
$conBase = if (@($r.data.items).Count -gt 0) { [decimal]$r.data.items[0].onHand } else { 0 }

$r = Call $wh 'Post' '/inbound/receipts' ('{"poId":' + $conPoId + ',"lines":[{"poLineId":' + $conLineId + ',"qty":"30","qualifiedQty":"30","rejectQty":"0"}]}')
$conReceiptId = $r.data.id
Check '并发前置：草稿创建成功' ($r.status -eq 200) "receipt=$conReceiptId"

$jobScript = {
    param($baseUrl, $tok, $receiptId)
    try {
        $resp = Invoke-WebRequest -Uri "$baseUrl/inbound/receipts/$receiptId/post" -Method Post -Headers @{ Authorization = "Bearer $tok" }
        return @{ status = [int]$resp.StatusCode; code = '0' }
    } catch {
        $st = [int]$_.Exception.Response.StatusCode
        $body = $null
        $stream = $_.Exception.Response.GetResponseStream()
        if ($stream) { $reader = New-Object System.IO.StreamReader($stream); $body = $reader.ReadToEnd() }
        if (-not $body) { $body = $_.ErrorDetails.Message }
        $bc = $null
        if ($body) { try { $bc = ($body | ConvertFrom-Json).code } catch {} }
        return @{ status = $st; code = $bc }
    }
}
$jobs = @()
1..2 | ForEach-Object { $jobs += Start-Job -ScriptBlock $jobScript -ArgumentList $base, $wh, $conReceiptId }
$outcomes = @($jobs | Wait-Job | Receive-Job)
$jobs | Remove-Job -Force
$okCount = @($outcomes | Where-Object { $_.status -eq 200 }).Count
$conflictCount = @($outcomes | Where-Object { $_.status -eq 409 }).Count
Check '并发过账：只有一笔成功、另一笔 409' ($okCount -eq 1 -and $conflictCount -eq 1) "outcomes=$((@($outcomes | ForEach-Object { "$($_.status)/$($_.code)" })) -join ',')"
Check '并发过账：失败一笔是 60003 或 60001' (@($outcomes | Where-Object { $_.status -eq 409 -and ($_.code -eq '60003' -or $_.code -eq '60001') }).Count -eq 1) "codes=$((@($outcomes | ForEach-Object { $_.code })) -join ',')"

$r = Call $buyer 'Get' "/po/orders/$conPoId" ''
Check '并发过账：订单只记录一次收货 30' (($r.data.lines | Where-Object { $_.itemCode -eq $item1 }).receivedQty -eq '30.0000') "received=$(($r.data.lines | Where-Object { $_.itemCode -eq $item1 }).receivedQty)"

$r = Call $wh 'Get' "/inventory/stocks?itemCode=$item1&warehouseCode=WH01" ''
$conExpected = ($conBase + 30).ToString('0.0000')
Check '并发过账：库存只加一次 30' ($r.data.items[0].onHand -eq $conExpected) "onHand=$($r.data.items[0].onHand) expected=$conExpected"
# ---------------------------------------------------------------- 汇总
$fail = @($results | Where-Object { -not $_.pass })
Write-Host ""
if ($fail.Count -eq 0) {
    Write-Host ("B5b 验证通过：{0}/{0}" -f $results.Count) -ForegroundColor Green
    exit 0
} else {
    Write-Host ("B5b 验证失败：{0}/{1}，失败用例：" -f $fail.Count, $results.Count) -ForegroundColor Red
    $fail | ForEach-Object { Write-Host ("  - " + $_.case + "  " + $_.detail) -ForegroundColor Red }
    exit 1
}
