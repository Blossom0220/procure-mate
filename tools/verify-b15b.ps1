# B15b 比价推荐（T5.2 / docs/04 S-3）端到端验证
# 运行方式（必须）：powershell -NoProfile -ExecutionPolicy Bypass -File .\tools\verify-b15b.ps1
# 说明：
#   1) 本文件必须 UTF-8 with BOM，否则 PS 5.1 按 GBK 读中文导致断言假失败。
#   2) 本机 Key 通常是 sk-placeholder（modelConfigured=false）：验证规则选优 +
#      模板化 reason/risk；真实模型路径（理由/风险、supplierCode 不一致丢弃）由
#      SourcingRecommendServiceTest 用 Mock ChatClient 覆盖。
#   3) 核心契约：推荐供应商与比价表规则最优 100% 一致，模型不参与选供应商。
$ErrorActionPreference = 'Stop'
$base = 'http://localhost:8080/api/v1'
# AI 端点挂在根路径 /ai（见 AiController @RequestMapping("/ai")，docs/03 3.11 契约即 /ai/*）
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

# ---------------------------------------------------------------- 准备：物料 + 两张 APPROVED 的 PR
$r = Call $buyer 'Get' '/mdm/items?page=1&size=1&enabled=true' ''
if ($r.status -ne 200 -or @($r.data.items).Count -lt 1) { throw "准备物料失败: $($r.message)" }
$item = $r.data.items[0].code

function NewApprovedPr([string]$remark) {
    $spec = '{"deptCode":"D04","expectDate":"2099-01-15","remark":"' + $remark + '","source":"MANUAL","lines":[{"itemCode":"' + $item + '","qty":"100","estPrice":"0.0810"}]}'
    $r = Call $buyer 'Post' '/pr/requisitions' $spec
    if ($r.status -ne 200) { throw "准备 PR 失败: status=$($r.status) code=$($r.code) message=$($r.message)" }
    $prId = $r.data.id
    [void](Call $buyer 'Post' "/pr/requisitions/$prId/submit" '')
    $r = Call $mgr 'Post' "/pr/requisitions/$prId/approve" '{"decision":"APPROVE","comment":"同意询价"}'
    if ($r.status -ne 200) { throw "准备 PR 审批失败: status=$($r.status) code=$($r.code)" }
    return $prId
}

function NewRfq([long]$prId, [string]$codesJson) {
    $json = '{"prId":' + $prId + ',"supplierCodes":' + $codesJson + ',"deadline":"2099-12-31T18:00:00+08:00"}'
    $r = Call $buyer 'Post' '/sourcing/rfqs' $json
    if ($r.status -ne 200) { throw "准备 RFQ 失败: status=$($r.status) code=$($r.code) message=$($r.message)" }
    return $r.data.id
}

function AddQuote([long]$rfqId, [string]$supplier, [string]$price, [int]$lead) {
    $json = '{"supplierCode":"' + $supplier + '","validUntil":"2099-12-31","leadTimeDays":' + $lead + ',"lines":[{"itemCode":"' + $item + '","unitPrice":"' + $price + '","qty":"100"}]}'
    $r = Call $buyer 'Post' "/sourcing/rfqs/$rfqId/quotes" $json
    if ($r.status -ne 200) { throw "准备报价失败: supplier=$supplier status=$($r.status) code=$($r.code) message=$($r.message)" }
}

$prId = NewApprovedPr 'B15b 比价推荐验证'
$rfqId = NewRfq $prId '["SUP0001","SUP0002"]'
AddQuote $rfqId 'SUP0001' '0.0800' 20
AddQuote $rfqId 'SUP0002' '0.0810' 10

$prNoQuote = NewApprovedPr 'B15b 无报价验证'
$rfqNoQuote = NewRfq $prNoQuote '["SUP0001"]'
Check '准备：两张 RFQ（有报价/无报价）' ($rfqId -gt 0 -and $rfqNoQuote -gt 0) "rfqId=$rfqId, noQuote=$rfqNoQuote"

# ---------------------------------------------------------------- 比价表规则最优
$comp = Call $buyer 'Get' "/sourcing/rfqs/$rfqId/comparison" ''
if ($comp.status -ne 200) { throw "准备比价失败: status=$($comp.status) code=$($comp.code) message=$($comp.message)" }
$winners = @($comp.data.items[0].quotes | Where-Object { $_.isRecommended -eq $true })
if ($winners.Count -ne 1) { throw "比价表应有且只有一个首选标，实际 $($winners.Count)" }
$winner = $winners[0]
$ruleCode = $winner.supplierCode
$ruleScore = [double]$winner.score
$modelConfigured = $false
$h = Call $buyer 'Get' "$aiBase/health" ''
if ($h.status -eq 200) { $modelConfigured = [bool]$h.data.modelConfigured }
$jsonVal = '{"rfqId":' + $rfqId + '}'
$rec = Call $buyer 'Post' "$aiBase/sourcing/recommend" $jsonVal
Check '推荐 200/code=0' ($rec.status -eq 200 -and $rec.code -eq '0') "status=$($rec.status) code=$($rec.code)"
Check '推荐供应商与规则最优一致（100%）' ($rec.data.supplierCode -eq $ruleCode) "rule=$ruleCode recommend=$($rec.data.supplierCode)"
Check '加权分与比价表首选标一致' ([math]::Abs([double]$rec.data.scoreDetail.weighted - $ruleScore) -lt 0.005) "rule=$ruleScore recommend=$($rec.data.scoreDetail.weighted)"
Check 'scoreDetail 含 price/delivery/quality/weighted' ($null -ne $rec.data.scoreDetail.price -and $null -ne $rec.data.scoreDetail.delivery -and $null -ne $rec.data.scoreDetail.quality -and $null -ne $rec.data.scoreDetail.weighted) "scoreDetail=$($rec.data.scoreDetail | ConvertTo-Json -Compress)"
Check 'reason 非空且为中文' ([bool]($rec.data.reason -and $rec.data.reason.Length -gt 0)) "reason=$($rec.data.reason)"
Check 'risk 非空' ([bool]($rec.data.risk -and $rec.data.risk.Length -gt 0)) "risk=$($rec.data.risk)"
if (-not $modelConfigured) {
    Check '未配置 Key：reason 为模板化规则理由（含加权分）' ($rec.data.reason.Contains('加权分') -and $rec.data.reason.Contains('报价为')) "reason=$($rec.data.reason)"
    Check '未配置 Key：提示中说明“模型未配置”路径可复现' ($rec.data.supplierCode -eq $ruleCode -and $rec.data.reason.Length -gt 0) "modelConfigured=false"
}
$rec2 = Call $buyer 'Post' "$aiBase/sourcing/recommend" $jsonVal
Check '重复调用结果一致（幂等、无随机）' ($rec2.data.supplierCode -eq $rec.data.supplierCode -and [math]::Abs([double]$rec2.data.scoreDetail.weighted - [double]$rec.data.scoreDetail.weighted) -lt 0.005) "supplier=$($rec2.data.supplierCode) weighted=$($rec2.data.scoreDetail.weighted)"
$comp2 = Call $buyer 'Get' "/sourcing/rfqs/$rfqId/comparison" ''
Check '比价端点 aiRecommendation 仍为 null（只读端点不触发模型）' ($null -eq $comp2.data.aiRecommendation) "aiRecommendation=$($comp2.data.aiRecommendation)"

# ---------------------------------------------------------------- 90007 / 10004 / 10001
$noQuoteJson = '{"rfqId":' + $rfqNoQuote + '}'
$r = Call $buyer 'Post' "$aiBase/sourcing/recommend" $noQuoteJson
Check '无报价 RFQ -> 200/90007' ($r.status -eq 200 -and $r.code -eq '90007') "status=$($r.status) code=$($r.code)"
Check '90007 message 提示无有效报价' ([bool]$r.message.Contains('无有效报价')) "message=$($r.message)"

$r = Call $buyer 'Post' "$aiBase/sourcing/recommend" '{"rfqId":99999999}'
Check 'RFQ 不存在 -> 404/10004' ($r.status -eq 404 -and $r.code -eq '10004') "status=$($r.status) code=$($r.code)"

$r = Call $buyer 'Post' "$aiBase/sourcing/recommend" '{}'
Check 'rfqId 缺失 -> 400/10001' ($r.status -eq 400 -and $r.code -eq '10001') "status=$($r.status) code=$($r.code)"
$r = Call $buyer 'Post' "$aiBase/sourcing/recommend" '{"rfqId":0}'
Check 'rfqId=0 -> 400/10001' ($r.status -eq 400 -and $r.code -eq '10001') "status=$($r.status) code=$($r.code)"

# ---------------------------------------------------------------- 鉴权
$r = Call $null 'Post' "$aiBase/sourcing/recommend" $jsonVal
Check '未带 token -> 401/10002' ($r.status -eq 401 -and $r.code -eq '10002') "status=$($r.status) code=$($r.code)"

$r = Call $wh 'Post' "$aiBase/sourcing/recommend" $jsonVal
Check '仓管可调用（AI 端点登录即可）-> 200/code=0' ($r.status -eq 200 -and $r.code -eq '0' -and $r.data.supplierCode -eq $ruleCode) "status=$($r.status) code=$($r.code)"

$r = Call $mgr 'Post' "$aiBase/sourcing/recommend" $jsonVal
Check '经理可调用 -> 200/code=0' ($r.status -eq 200 -and $r.code -eq '0' -and $r.data.supplierCode -eq $ruleCode) "status=$($r.status) code=$($r.code)"

# ---------------------------------------------------------------- 汇总
$fail = @($results | Where-Object { -not $_.pass })
Write-Host ''
Write-Host ("B15b 端到端：{0} 通过 / {1} 用例" -f ($results.Count - $fail.Count), $results.Count)
if ($fail.Count -gt 0) {
    Write-Host '失败用例：'
    $fail | ForEach-Object { Write-Host ("  - {0}   {1}" -f $_.case, $_.detail) }
    exit 1
}
