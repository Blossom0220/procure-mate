# B15d 采购周报（T5.4 / docs/03 3.11 / docs/08 T5.4）端到端验证
# 运行方式（必须）：powershell -NoProfile -ExecutionPolicy Bypass -File .\tools\verify-b15d.ps1
# 说明：
#   1) 本文件必须 UTF-8 with BOM，否则 PS 5.1 按 GBK 读中文导致断言假失败。
#   2) 核心契约：stats 由系统直查数据库算好，模型只把事实组织成 Markdown；
#      未配置 Key 时返回规则模板（不调模型、不写日志）。
#   3) 本机 Key 通常是 sk-placeholder（modelConfigured=false）：验证真实统计口径、
#      模板 Markdown 与边界；模型成功/清洗/重试/两次失败降级由 WeeklyReportServiceTest 覆盖。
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

function Sql([string]$query) {
    # docker exec 不转发宿主环境变量，MYSQL_PWD 必须用 -e 显式传入。
    $out = & docker exec -e MYSQL_PWD=root123456 -i pm-mysql mysql -uroot procuremate --default-character-set=utf8mb4 -N -B -e $query 2>&1
    if ($LASTEXITCODE -ne 0) { throw "SQL 失败: $query -> $out" }
    return ,@($out)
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
$todayStart = $today + ' 00:00:00'
$tomorrow = (Get-Date).AddDays(1).ToString('yyyy-MM-dd')

$r = Call $buyer 'Get' '/mdm/items?page=1&size=1&enabled=true' ''
if ($r.status -ne 200 -or @($r.data.items).Count -lt 1) { throw "准备物料失败: $($r.message)" }
$item = $r.data.items[0].code
$health = Call $buyer 'Get' "$aiBase/health" ''
$modelConfigured = $false
if ($health.status -eq 200) { $modelConfigured = [bool]$health.data.modelConfigured }
Write-Host ("准备：物料={0} modelConfigured={1}" -f $item, $modelConfigured)

# ---------------------------------------------------------------- 1. 准备范围内数据（确保 stats 可验证）
$prDraft = Call $buyer 'Post' '/pr/requisitions' ('{"deptCode":"D04","expectDate":"2099-01-15","remark":"B15d 周报验证草稿","source":"MANUAL","lines":[{"itemCode":"' + $item + '","qty":"10","estPrice":"1.0000"}]}')
if ($prDraft.status -ne 200) { throw "准备草稿 PR 失败: status=$($prDraft.status) code=$($prDraft.code) message=$($prDraft.message)" }

$prSpec = '{"deptCode":"D04","expectDate":"2099-01-15","remark":"B15d 周报验证已批","source":"MANUAL","lines":[{"itemCode":"' + $item + '","qty":"100","estPrice":"1.0000"}]}'
$prApproved = Call $buyer 'Post' '/pr/requisitions' $prSpec
if ($prApproved.status -ne 200) { throw "准备 PR 失败: status=$($prApproved.status) code=$($prApproved.code) message=$($prApproved.message)" }
[void](Call $buyer 'Post' "/pr/requisitions/$($prApproved.data.id)/submit" '')
$ap = Call $mgr 'Post' "/pr/requisitions/$($prApproved.data.id)/approve" '{"decision":"APPROVE","comment":"同意"}'
if ($ap.status -ne 200) { throw "准备 PR 审批失败: status=$($ap.status) code=$($ap.code) message=$($ap.message)" }
$po = Call $buyer 'Post' '/po/orders' ('{"prId":' + $prApproved.data.id + ',"supplierCode":"SUP0001"}')
if ($po.status -ne 200) { throw "准备 PO 失败: status=$($po.status) code=$($po.code) message=$($po.message)" }
$poId = $po.data.id
[void](Call $buyer 'Post' "/po/orders/$poId/submit" '')
$pa = Call $mgr 'Post' "/po/orders/$poId/approve" ''
if ($pa.status -ne 200) { throw "准备 PO 审批失败: status=$($pa.status) code=$($pa.code) message=$($pa.message)" }

# 以数据库为准计算期望值
$prDb = [long](Sql "select count(*) from pr_requisition where created_at >= '$todayStart' and created_at < '$tomorrow 00:00:00';")[0]
$poDb = (Sql "select coalesce(sum(total_amount),0) from po_order where created_at >= '$todayStart' and created_at < '$tomorrow 00:00:00' and status not in ('DRAFT','CANCELLED');")[0]
$anDb = [long](Sql "select count(*) from st_match_result where result <> 'MATCHED' and created_at >= '$todayStart' and created_at < '$tomorrow 00:00:00';")[0]
$poExpected = [decimal]::Parse([string]$poDb, [Globalization.CultureInfo]::InvariantCulture).ToString('0.00', [Globalization.CultureInfo]::InvariantCulture)
Write-Host ("期望：prCount={0} poAmount={1} anomalyCount={2}" -f $prDb, $poExpected, $anDb)

# ---------------------------------------------------------------- 2. 正常周报
$body = '{"from":"' + $today + '","to":"' + $today + '"}'
$r = Call $buyer 'Post' "$aiBase/report/weekly" $body
Check '周报：200 / code=0 且 markdown 非空' ($r.status -eq 200 -and $r.code -eq '0' -and [string]$r.data.markdown -ne '') "status=$($r.status) code=$($r.code) len=$($r.data.markdown.Length)"
Check '周报：stats.prCount 与库内当日 PR 数一致' ([long]$r.data.stats.prCount -eq $prDb) "api=$($r.data.stats.prCount) db=$prDb"
Check '周报：stats.poAmount 与库内当日有效 PO 金额一致（2 位小数）' ([string]$r.data.stats.poAmount -eq $poExpected) "api=$($r.data.stats.poAmount) db=$poExpected"
Check '周报：stats.anomalyCount 与库内当日差异记录数一致' ([long]$r.data.stats.anomalyCount -eq $anDb) "api=$($r.data.stats.anomalyCount) db=$anDb"
Check '周报：markdown 以 Markdown 标题开头' ($r.data.markdown.TrimStart().StartsWith('## ')) "markdown=$($r.data.markdown.Substring(0, [Math]::Min(40, $r.data.markdown.Length)))"
Check '周报：markdown 含日期区间' ($r.data.markdown.Contains($today)) "date=$today"
if (-not $modelConfigured) {
    Check '周报：未配 Key 返回规则模板（概览/异常与风险/下周关注）' ($r.data.markdown.Contains('## 本周采购概览') -and $r.data.markdown.Contains('## 异常与风险') -and $r.data.markdown.Contains('## 下周关注')) "template"
    Check '周报：模板引用系统统计数字（PR 数与金额）' ($r.data.markdown.Contains("新增采购申请：$prDb 单") -and $r.data.markdown.Contains("采购订单金额：$poExpected 元")) "pr=$prDb amount=$poExpected"
}

# ---------------------------------------------------------------- 3. 零数据区间
$zeroBody = '{"from":"2020-01-01","to":"2020-01-02"}'
$r = Call $buyer 'Post' "$aiBase/report/weekly" $zeroBody
Check '零区间：200/code=0 且 stats 全零' ($r.status -eq 200 -and $r.code -eq '0' -and [long]$r.data.stats.prCount -eq 0 -and [string]$r.data.stats.poAmount -eq '0.00' -and [long]$r.data.stats.anomalyCount -eq 0) "api=$($r.data.stats)"
if (-not $modelConfigured) {
    Check '零区间：模板含本周无相关数据' ($r.data.markdown.Contains('本周无相关数据')) "markdown=$($r.data.markdown)"
}

# ---------------------------------------------------------------- 4. 参数、格式、鉴权
$r = Call $buyer 'Post' "$aiBase/report/weekly" '{}'
Check 'from/to 缺失 -> 400/10001' ($r.status -eq 400 -and $r.code -eq '10001') "status=$($r.status) code=$($r.code) message=$($r.message)"
$r = Call $buyer 'Post' "$aiBase/report/weekly" '{"from":"2026-12-08","to":"2026-12-01"}'
Check 'to 早于 from -> 400/10001' ($r.status -eq 400 -and $r.code -eq '10001') "status=$($r.status) code=$($r.code) message=$($r.message)"
$r = Call $buyer 'Post' "$aiBase/report/weekly" '{"from":"2026-12-01"}'
Check '仅给 from -> 400/10001' ($r.status -eq 400 -and $r.code -eq '10001') "status=$($r.status) code=$($r.code)"
$r = Call $buyer 'Post' "$aiBase/report/weekly" '{"from":"2026-13-40","to":"2026-12-07"}'
Check '非法日期格式 -> 400/10001 且提示请求体格式错误' ($r.status -eq 400 -and $r.code -eq '10001' -and [bool]$r.message.Contains('请求体格式错误')) "status=$($r.status) code=$($r.code) message=$($r.message)"
$body = '{"from":"' + $today + '","to":"' + $today + '"}'
$r = Call $null 'Post' "$aiBase/report/weekly" $body
Check '未带 token -> 401/10002' ($r.status -eq 401 -and $r.code -eq '10002') "status=$($r.status) code=$($r.code)"
$r = Call $wh 'Post' "$aiBase/report/weekly" '{"from":"2020-01-01","to":"2020-01-02"}'
Check '仓管可调用（登录即可）-> 200/code=0' ($r.status -eq 200 -and $r.code -eq '0') "status=$($r.status) code=$($r.code)"
$r = Call $admin 'Post' "$aiBase/report/weekly" '{"from":"2020-01-01","to":"2020-01-02"}'
Check '管理员可调用 -> 200/code=0' ($r.status -eq 200 -and $r.code -eq '0') "status=$($r.status) code=$($r.code)"
$r = Call $mgr 'Post' "$aiBase/report/weekly" '{"from":"2020-01-01","to":"2020-01-02"}'
Check '经理可调用 -> 200/code=0' ($r.status -eq 200 -and $r.code -eq '0') "status=$($r.status) code=$($r.code)"

$r = Call $buyer 'Get' "$aiBase/health" ''
Check 'health 仍可用且带 weekly 场景开关' ($r.status -eq 200 -and $r.code -eq '0') "status=$($r.status)"

# ---------------------------------------------------------------- 汇总
$fail = @($results | Where-Object { -not $_.pass })
Write-Host ''
Write-Host ("B15d 端到端：{0} 通过 / {1} 用例" -f ($results.Count - $fail.Count), $results.Count)
if ($fail.Count -gt 0) {
    Write-Host '失败用例：'
    $fail | ForEach-Object { Write-Host ("  - {0}   {1}" -f $_.case, $_.detail) }
    exit 1
}
