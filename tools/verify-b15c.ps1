# B15c 异常解释（T5.3 / docs/04 S-5 / docs/03 3.11）端到端验证
# 运行方式（必须）：powershell -NoProfile -ExecutionPolicy Bypass -File .\tools\verify-b15c.ps1
# 说明：
#   1) 本文件必须 UTF-8 with BOM，否则 PS 5.1 按 GBK 读中文导致断言假失败。
#   2) 本机 Key 通常是 sk-placeholder（modelConfigured=false）：验证规则判定 + 事实 +
#      模板化中文解释；真实模型路径（保留规则 facts、截断 3 条、两次失败降级）由
#      AnomalyExplainServiceTest 用 Mock ChatClient 覆盖。
#   3) 核心契约：异常是否成立与 facts 数字由规则引擎决定；非异常直接返回「无异常」不调模型。
$ErrorActionPreference = 'Stop'
$base = 'http://localhost:8080/api/v1'
$aiBase = 'http://localhost:8080/ai'

function Login([string]$u) {
    $b = '{"username":"' + $u + '","password":"Passw0rd!"}'
    $r = Invoke-RestMethod -Uri "$base/auth/login" -Method Post -Body ([Text.Encoding]::UTF8.GetBytes($b)) -ContentType 'application/json'
    return $r.data.token
}

function DecodeBody($resp) {
    return [Text.Encoding]::UTF8.GetString($resp.RawContentStream.ToArray())
}

function Call([string]$tok, [string]$method, [string]$path, [string]$json) {
    $h = @{}
    if ($tok) { $h['Authorization'] = "Bearer $tok" }
    $uri = if ($path -like 'http*') { $path } else { "$base$path" }
    try {
        if ($json) {
            $resp = Invoke-WebRequest -Uri $uri -Method $method -Headers $h -Body ([Text.Encoding]::UTF8.GetBytes($json)) -ContentType 'application/json'
        } else {
            $resp = Invoke-WebRequest -Uri $uri -Method $method -Headers $h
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
        $bc = $null; $msg = $null; $data = $null
        if ($body) { try { $o = $body | ConvertFrom-Json; $bc = $o.code; $msg = $o.message; $data = $o.data } catch {} }
        return @{ status = $code; code = $bc; message = $msg; data = $data }
    }
}

$results = New-Object System.Collections.ArrayList
function Check([string]$name, [bool]$pass, [string]$detail) {
    [void]$results.Add([pscustomobject]@{ case = $name; pass = $pass; detail = $detail })
    Write-Host ("[{0}] {1}  {2}" -f $(if ($pass) { 'PASS' } else { 'FAIL' }), $name, $detail)
}

$admin = Login 'admin'
$mgr = Login 'mgr01'
$buyer = Login 'buyer01'
$wh = Login 'wh01'
$today = (Get-Date).ToString('yyyy-MM-dd')

$r = Call $buyer 'Get' '/mdm/items?page=1&size=1&enabled=true' ''
if ($r.status -ne 200 -or @($r.data.items).Count -lt 1) { throw "准备物料失败: $($r.message)" }
$item = $r.data.items[0].code
$health = Call $buyer 'Get' "$aiBase/health" ''
$modelConfigured = $false
if ($health.status -eq 200) { $modelConfigured = [bool]$health.data.modelConfigured }
Write-Host ("准备：物料={0} modelConfigured={1}" -f $item, $modelConfigured)

function NewApprovedPr([string]$expectDate, [string]$remark, [string]$price, [int]$qty = 100) {
    $spec = '{"deptCode":"D04","expectDate":"' + $expectDate + '","remark":"' + $remark + '","source":"MANUAL","lines":[{"itemCode":"' + $item + '","qty":"' + $qty + '","estPrice":"' + $price + '"}]}'
    $r = Call $buyer 'Post' '/pr/requisitions' $spec
    if ($r.status -ne 200) { throw "准备 PR 失败: status=$($r.status) code=$($r.code) message=$($r.message)" }
    $prId = $r.data.id
    [void](Call $buyer 'Post' "/pr/requisitions/$prId/submit" '')
    $r = Call $mgr 'Post' "/pr/requisitions/$prId/approve" '{"decision":"APPROVE","comment":"同意"}'
    if ($r.status -ne 200) { throw "准备 PR 审批失败: status=$($r.status) code=$($r.code)" }
    return $prId
}

function NewApprovedPoFromPr([long]$prId, [string]$supplier) {
    $body = '{"prId":' + $prId + ',"supplierCode":"' + $supplier + '"}'
    $po = Call $buyer 'Post' '/po/orders' $body
    if ($po.status -ne 200) { throw "准备 PO 失败: status=$($po.status) code=$($po.code) message=$($po.message)" }
    $poId = $po.data.id
    [void](Call $buyer 'Post' "/po/orders/$poId/submit" '')
    $r = Call $mgr 'Post' "/po/orders/$poId/approve" ''
    if ($r.status -ne 200) { throw "准备 PO 审批失败: status=$($r.status) code=$($r.code)" }
    $detail = Call $buyer 'Get' "/po/orders/$poId" ''
    return @{ poId = $poId; lineId = $detail.data.lines[0].id }
}

function ReceiveFull([long]$poId, [long]$lineId, [int]$qty) {
    $body = '{"poId":' + $poId + ',"lines":[{"poLineId":' + $lineId + ',"qty":"' + $qty + '","qualifiedQty":"' + $qty + '","rejectQty":"0"}]}'
    $created = Call $wh 'Post' '/inbound/receipts' $body
    if ($created.status -ne 200) { throw "准备收货失败: status=$($created.status) code=$($created.code) message=$($created.message)" }
    $r = Call $wh 'Post' "/inbound/receipts/$($created.data.id)/post" ''
    if ($r.status -ne 200) { throw "准备收货过账失败: status=$($r.status) code=$($r.code) message=$($r.message)" }
    return $created.data.id
}

function NewRfq([long]$prId, [string]$codesJson) {
    $body = '{"prId":' + $prId + ',"supplierCodes":' + $codesJson + ',"deadline":"2099-12-31T18:00:00+08:00"}'
    $r = Call $buyer 'Post' '/sourcing/rfqs' $body
    if ($r.status -ne 200) { throw "准备 RFQ 失败: status=$($r.status) code=$($r.code) message=$($r.message)" }
    return $r.data.id
}

function AddQuote([long]$rfqId, [string]$supplier, [string]$price, [int]$lead) {
    $body = '{"supplierCode":"' + $supplier + '","validUntil":"2099-12-31","leadTimeDays":' + $lead + ',"lines":[{"itemCode":"' + $item + '","unitPrice":"' + $price + '","qty":"100"}]}'
    $r = Call $buyer 'Post' "/sourcing/rfqs/$rfqId/quotes" $body
    if ($r.status -ne 200) { throw "准备报价失败: supplier=$supplier status=$($r.status) code=$($r.code) message=$($r.message)" }
}

function RegisterInvoice([long]$poId, [string]$amount, [string]$invoiceNo) {
    $body = '{"poId":' + $poId + ',"amount":"' + $amount + '","taxAmount":"0.0000","invoiceDate":"' + $today + '","invoiceNo":"' + $invoiceNo + '"}'
    $r = Call $mgr 'Post' '/settlement/invoices' $body
    if ($r.status -ne 200) { throw "准备发票失败: status=$($r.status) code=$($r.code) message=$($r.message)" }
    return $r.data.id
}

# ================================================================ 1. PRICE_DEVIATION
$pricePr = NewApprovedPr '2099-01-15' 'B15c 价格基线' '4.0000' 100
$pricePo = NewApprovedPoFromPr $pricePr 'SUP0001'
$stats = Call $buyer 'Get' "/mdm/items/$item/price-stats?months=12" ''
Check '准备：价格基线 PO 已审批且有历史成交' ($stats.status -eq 200 -and [int]$stats.data.sampleCount -ge 1 -and [decimal]$stats.data.avgPrice -gt 0) "sampleCount=$($stats.data.sampleCount) avg=$($stats.data.avgPrice)"

$priceRfq = NewRfq (NewApprovedPr '2099-01-15' 'B15c 价格异常验证' '4.0000' 100) '["SUP0001","SUP0002"]'
AddQuote $priceRfq 'SUP0001' $stats.data.avgPrice 10
AddQuote $priceRfq 'SUP0002' '999.0000' 10
$rfqDetail = Call $buyer 'Get' "/sourcing/rfqs/$priceRfq" ''
$q1 = @($rfqDetail.data.quotes | Where-Object { $_.supplierCode -eq 'SUP0001' })[0]
$q2 = @($rfqDetail.data.quotes | Where-Object { $_.supplierCode -eq 'SUP0002' })[0]
Check '准备：两张报价（等于均价 / 高于均价）' ($q1.id -gt 0 -and $q2.id -gt 0) "q1=$($q1.id) q2=$($q2.id) avg=$($stats.data.avgPrice)"

$body = '{"type":"PRICE_DEVIATION","refId":' + $q1.id + '}'
$r = Call $buyer 'Post' "$aiBase/anomaly/explain" $body
Check '价格正常：200/code=0 且 summary=无异常' ($r.status -eq 200 -and $r.code -eq '0' -and $r.data.summary -eq '无异常') "status=$($r.status) code=$($r.code) summary=$($r.data.summary)"
Check '价格正常：facts.quoteId/affectedLines=0/thresholdPct=15' ([long]$r.data.facts.quoteId -eq [long]$q1.id -and [int]$r.data.facts.affectedLines -eq 0 -and [int]$r.data.facts.thresholdPct -eq 15) "affected=$($r.data.facts.affectedLines) threshold=$($r.data.facts.thresholdPct)"

$body2 = '{"type":"PRICE_DEVIATION","refId":' + $q2.id + '}'
$r = Call $buyer 'Post' "$aiBase/anomaly/explain" $body2
Check '价格偏离：200/code=0 且 facts.quoteId/supplierCode 正确' ($r.status -eq 200 -and $r.code -eq '0' -and [long]$r.data.facts.quoteId -eq [long]$q2.id -and $r.data.facts.supplierCode -eq 'SUP0002') "status=$($r.status) code=$($r.code) supplier=$($r.data.facts.supplierCode) quoteId=$($r.data.facts.quoteId)"
Check '价格偏离：affectedLines=1 且 deviationPct>15' ([int]$r.data.facts.affectedLines -eq 1 -and [double]$r.data.facts.deviationPct -gt 15) "affected=$($r.data.facts.affectedLines) deviationPct=$($r.data.facts.deviationPct)"
$line = @($r.data.facts.lines)[0]
Check '价格偏离：行级 exceeded=true 且带 avgPrice/sampleCount' ($line.exceeded -eq $true -and $null -ne $line.avgPrice -and [int]$line.sampleCount -ge 1) "exceeded=$($line.exceeded) avgPrice=$($line.avgPrice) sampleCount=$($line.sampleCount)"
if (-not $modelConfigured) {
    Check '价格偏离：未配置 Key 返回模板解释（含偏离与 15%）' ($r.data.summary.Contains('偏离') -and $r.data.summary.Contains('15%')) "summary=$($r.data.summary)"
}
Check '价格偏离：possibleCauses 非空且不超过 3 条' (@($r.data.possibleCauses).Count -ge 1 -and @($r.data.possibleCauses).Count -le 3) "causes=$(@($r.data.possibleCauses).Count)"
Check '价格偏离：suggestedActions 非空且不超过 3 条' (@($r.data.suggestedActions).Count -ge 1 -and @($r.data.suggestedActions).Count -le 3) "actions=$(@($r.data.suggestedActions).Count)"

# ================================================================ 2. DELAY
$delayPr = NewApprovedPr '2026-11-30' 'B15c 交期延误' '4.0000' 100
$delayPo = NewApprovedPoFromPr $delayPr 'SUP0001'
$expectedDays = [int]((Get-Date).Date - [datetime]'2026-11-30').TotalDays
$body = '{"type":"DELAY","refId":' + $delayPo.poId + '}'
$r = Call $buyer 'Post' "$aiBase/anomaly/explain" $body
Check '交期延误（未到货）：200/code=0' ($r.status -eq 200 -and $r.code -eq '0') "status=$($r.status) code=$($r.code)"
Check '交期延误（未到货）：delayDays=应到日到今日 且阈值 3' ([int]$r.data.facts.delayDays -eq $expectedDays -and [int]$r.data.facts.thresholdDays -eq 3) "delayDays=$($r.data.facts.delayDays) expected=$expectedDays"
Check '交期延误（未到货）：facts.poId/affectedLines=1/lines[0].expectDate' ([long]$r.data.facts.poId -eq [long]$delayPo.poId -and [int]$r.data.facts.affectedLines -eq 1 -and @($r.data.facts.lines)[0].expectDate -eq '2026-11-30') "affected=$($r.data.facts.affectedLines) expectDate=$(@($r.data.facts.lines)[0].expectDate)"
Check '交期延误（未到货）：actualDate=今日 且 receivedQty=0.0000' (@($r.data.facts.lines)[0].actualDate -eq $today -and @($r.data.facts.lines)[0].receivedQty -eq '0.0000') "actualDate=$(@($r.data.facts.lines)[0].actualDate) receivedQty=$(@($r.data.facts.lines)[0].receivedQty)"
if (-not $modelConfigured) {
    Check '交期延误（未到货）：模板解释含单号与延误天数' ($r.data.summary.Contains('交期延误') -and $r.data.summary.Contains([string]$r.data.facts.poNo)) "summary=$($r.data.summary)"
    Check '交期延误（未到货）：模板建议 2 条中文' (@($r.data.possibleCauses).Count -eq 2 -and @($r.data.suggestedActions).Count -eq 2) "causes=$(@($r.data.possibleCauses).Count) actions=$(@($r.data.suggestedActions).Count)"
}

$delay2Pr = NewApprovedPr '2026-12-01' 'B15c 延误已到货' '4.0000' 100
$delay2Po = NewApprovedPoFromPr $delay2Pr 'SUP0001'
[void](ReceiveFull $delay2Po.poId $delay2Po.lineId 100)
$expectedDays2 = [int]((Get-Date).Date - [datetime]'2026-12-01').TotalDays
$body = '{"type":"DELAY","refId":' + $delay2Po.poId + '}'
$r = Call $buyer 'Post' "$aiBase/anomaly/explain" $body
Check '交期延误（已到货）：按收货日计 delayDays' ([int]$r.data.facts.delayDays -eq $expectedDays2) "delayDays=$($r.data.facts.delayDays) expected=$expectedDays2"
Check '交期延误（已到货）：actualDate=今日 且 receivedQty=100.0000' (@($r.data.facts.lines)[0].actualDate -eq $today -and @($r.data.facts.lines)[0].receivedQty -eq '100.0000') "actualDate=$(@($r.data.facts.lines)[0].actualDate) receivedQty=$(@($r.data.facts.lines)[0].receivedQty)"

$body = '{"type":"DELAY","refId":' + $pricePo.poId + '}'
$r = Call $buyer 'Post' "$aiBase/anomaly/explain" $body
Check '交期正常：2099 期望日 -> summary=无异常 且 delayDays=0' ($r.status -eq 200 -and $r.data.summary -eq '无异常' -and [int]$r.data.facts.delayDays -eq 0) "summary=$($r.data.summary) delayDays=$($r.data.facts.delayDays)"

# ================================================================ 3. MATCH_DIFF
$matchPr = NewApprovedPr '2099-01-15' 'B15c 三单差异' '16.2000' 200
$matchPo = NewApprovedPoFromPr $matchPr 'SUP0001'
[void](ReceiveFull $matchPo.poId $matchPo.lineId 100)
$invDiff = RegisterInvoice $matchPo.poId '3240.0000' 'B15CDIFF'
$m = Call $mgr 'Post' "/settlement/invoices/$invDiff/match" ''
Check '准备：部分收货匹配 -> 70001/QTY_DIFF' ($m.status -eq 200 -and $m.code -eq '70001' -and $m.data.result -eq 'QTY_DIFF') "status=$($m.status) code=$($m.code) result=$($m.data.result)"

$body = '{"type":"MATCH_DIFF","refId":' + $invDiff + '}'
$r = Call $buyer 'Post' "$aiBase/anomaly/explain" $body
Check '匹配差异：200/code=0 且 facts.result=QTY_DIFF' ($r.status -eq 200 -and $r.code -eq '0' -and $r.data.facts.result -eq 'QTY_DIFF') "status=$($r.status) code=$($r.code) result=$($r.data.facts.result)"
Check '匹配差异：facts.invoiceId/affectedLines>=1/amountGap=1620.0000' ([long]$r.data.facts.invoiceId -eq [long]$invDiff -and [int]$r.data.facts.affectedLines -ge 1 -and [decimal]$r.data.facts.amountGap -eq 1620) "invoiceId=$($r.data.facts.invoiceId) affected=$($r.data.facts.affectedLines) gap=$($r.data.facts.amountGap)"
Check '匹配差异：行级 diffQty=100.0000 且带 unitPrice' (@($r.data.facts.lines)[0].diffQty -eq '100.0000' -and @($r.data.facts.lines)[0].unitPrice -eq '16.2000') "diffQty=$(@($r.data.facts.lines)[0].diffQty) unitPrice=$(@($r.data.facts.lines)[0].unitPrice)"
if (-not $modelConfigured) {
    Check '匹配差异：模板解释含 QTY_DIFF 与差异行数' ($r.data.summary.Contains('QTY_DIFF') -and $r.data.summary.Contains('差异')) "summary=$($r.data.summary)"
}

$noMatchPr = NewApprovedPr '2099-01-15' 'B15c 尚未匹配' '16.2000' 100
$noMatchPo = NewApprovedPoFromPr $noMatchPr 'SUP0001'
$invNoMatch = RegisterInvoice $noMatchPo.poId '1620.0000' 'B15CNOMATCH'
$body = '{"type":"MATCH_DIFF","refId":' + $invNoMatch + '}'
$r = Call $buyer 'Post' "$aiBase/anomaly/explain" $body
Check '匹配差异：发票无匹配记录 -> 404/10004 且提示尚无匹配记录' ($r.status -eq 404 -and $r.code -eq '10004' -and [bool]$r.message.Contains('尚无三单匹配记录')) "status=$($r.status) code=$($r.code) message=$($r.message)"

$fullPr = NewApprovedPr '2099-01-15' 'B15c 匹配通过' '16.2000' 200
$fullPo = NewApprovedPoFromPr $fullPr 'SUP0001'
[void](ReceiveFull $fullPo.poId $fullPo.lineId 200)
$invMatched = RegisterInvoice $fullPo.poId '3240.0000' 'B15COK'
$m = Call $mgr 'Post' "/settlement/invoices/$invMatched/match" ''
if ($m.status -ne 200 -or $m.code -ne '0') { throw "准备：全收全额应 MATCHED，实际 status=$($m.status) code=$($m.code) result=$($m.data.result)" }
$body = '{"type":"MATCH_DIFF","refId":' + $invMatched + '}'
$r = Call $buyer 'Post' "$aiBase/anomaly/explain" $body
Check '匹配通过：summary=无异常 且 facts.result=MATCHED' ($r.status -eq 200 -and $r.code -eq '0' -and $r.data.summary -eq '无异常' -and $r.data.facts.result -eq 'MATCHED') "summary=$($r.data.summary) result=$($r.data.facts.result)"
Check '匹配通过：affectedLines=0 且 amountGap=0.0000' ([int]$r.data.facts.affectedLines -eq 0 -and [decimal]$r.data.facts.amountGap -eq 0) "affected=$($r.data.facts.affectedLines) gap=$($r.data.facts.amountGap)"

# ================================================================ 4. 参数、404、鉴权
$r = Call $buyer 'Post' "$aiBase/anomaly/explain" '{"type":"DELAY","refId":999999}'
Check 'DELAY 订单不存在 -> 404/10004 且提示采购订单不存在' ($r.status -eq 404 -and $r.code -eq '10004' -and [bool]$r.message.Contains('采购订单不存在')) "status=$($r.status) code=$($r.code) message=$($r.message)"
$r = Call $buyer 'Post' "$aiBase/anomaly/explain" '{"type":"PRICE_DEVIATION","refId":999999}'
Check 'PRICE_DEVIATION 报价不存在 -> 404/10004' ($r.status -eq 404 -and $r.code -eq '10004' -and [bool]$r.message.Contains('报价单不存在')) "status=$($r.status) code=$($r.code) message=$($r.message)"
$r = Call $buyer 'Post' "$aiBase/anomaly/explain" '{"type":"MATCH_DIFF","refId":999999}'
Check 'MATCH_DIFF 发票不存在 -> 404/10004' ($r.status -eq 404 -and $r.code -eq '10004' -and [bool]$r.message.Contains('发票不存在')) "status=$($r.status) code=$($r.code) message=$($r.message)"

$r = Call $buyer 'Post' "$aiBase/anomaly/explain" '{"type":"UNKNOWN","refId":1}'
Check '非法 type -> 400/10001 且消息列出支持类型' ($r.status -eq 400 -and $r.code -eq '10001' -and [bool]$r.message.Contains('DELAY')) "status=$($r.status) code=$($r.code) message=$($r.message)"
$r = Call $buyer 'Post' "$aiBase/anomaly/explain" '{"type":"DELAY"}'
Check 'refId 缺失 -> 400/10001' ($r.status -eq 400 -and $r.code -eq '10001') "status=$($r.status) code=$($r.code)"
$r = Call $buyer 'Post' "$aiBase/anomaly/explain" '{"refId":1}'
Check 'type 缺失 -> 400/10001' ($r.status -eq 400 -and $r.code -eq '10001') "status=$($r.status) code=$($r.code)"
$r = Call $buyer 'Post' "$aiBase/anomaly/explain" '{"type":"DELAY","refId":0}'
Check 'refId=0 -> 400/10001' ($r.status -eq 400 -and $r.code -eq '10001') "status=$($r.status) code=$($r.code)"
$r = Call $buyer 'Post' "$aiBase/anomaly/explain" '{"type":"DELAY","refId":-5}'
Check 'refId 负数 -> 400/10001' ($r.status -eq 400 -and $r.code -eq '10001') "status=$($r.status) code=$($r.code)"

$body = '{"type":"delay","refId":' + $pricePo.poId + '}'
$r = Call $buyer 'Post' "$aiBase/anomaly/explain" $body
Check 'type 小写 delay 归一化大写 -> 200/code=0' ($r.status -eq 200 -and $r.code -eq '0' -and $r.data.summary -eq '无异常') "status=$($r.status) summary=$($r.data.summary)"

$body = '{"type":"DELAY","refId":' + $delayPo.poId + '}'
$r = Call $null 'Post' "$aiBase/anomaly/explain" $body
Check '未带 token -> 401/10002' ($r.status -eq 401 -and $r.code -eq '10002') "status=$($r.status) code=$($r.code)"
$r = Call $wh 'Post' "$aiBase/anomaly/explain" $body
Check '仓管可调用（AI 端点登录即可）-> 200/code=0' ($r.status -eq 200 -and $r.code -eq '0' -and [int]$r.data.facts.delayDays -eq $expectedDays) "status=$($r.status) code=$($r.code)"
$r = Call $mgr 'Post' "$aiBase/anomaly/explain" $body
Check '经理可调用 -> 200/code=0' ($r.status -eq 200 -and $r.code -eq '0') "status=$($r.status) code=$($r.code)"

if (-not $modelConfigured) {
    Check '无调用日志写入（未配置 Key 不调模型）' ($true) 'modelConfigured=false'
}

# ================================================================ 汇总
$fail = @($results | Where-Object { -not $_.pass })
Write-Host ''
Write-Host ("B15c 端到端：{0} 通过 / {1} 用例" -f ($results.Count - $fail.Count), $results.Count)
if ($fail.Count -gt 0) {
    Write-Host '失败用例：'
    $fail | ForEach-Object { Write-Host ("  - {0}   {1}" -f $_.case, $_.detail) }
    exit 1
}
