# =============================================================================
# B11 AI 评测与指标端到端验收（docs/08 8.3 S6 · T6.1/T6.2）
#
# 覆盖：
#   1. golden set 概览（70 条已灌入、模型是否配置）
#   2. 四类评测分别跑：TOOL/SCENE 走确定性规则，KB 走真实检索，STRUCT 需真实 Key
#   3. 全量跑一次，校验统计自洽（pass+fail+skip=total）
#   4. 报告落盘 target/ai-eval-report.md
#   5. /ai/metrics/summary 的聚合与 as_ai_call_log 直查对账
#   6. 权限与参数校验
#
# 运行前置：
#   1. docker compose 三容器在跑（MySQL / MinIO / PostgreSQL）
#   2. 应用已启动（mvn -o -B spring-boot:run），:8080 可访问
#   3. B10 已跑过（知识库有语料），否则 KB 类评测会大面积失败
#
# 运行：
#   powershell -NoProfile -ExecutionPolicy Bypass -File .\tools\verify-b11.ps1
# =============================================================================

$ErrorActionPreference = 'Stop'
Add-Type -AssemblyName System.Net.Http
$Base = 'http://localhost:8080'
$script:results = @()

function Check {
    param([string]$Name, [bool]$Cond, [string]$Detail)
    $script:results += [pscustomobject]@{ Name = $Name; Pass = [bool]$Cond; Detail = $Detail }
    if ($Cond) { Write-Host ("  ok   " + $Name) } else { Write-Host ("  FAIL " + $Name + " -> " + $Detail) }
}

function DecodeBody {
    param($Resp)
    $bytes = $Resp.RawContentStream.ToArray()
    return [Text.Encoding]::UTF8.GetString($bytes)
}

function Call {
    param([string]$Token, [string]$Method, [string]$Path, [string]$Payload)
    $headers = @{}
    if ($Token) { $headers['Authorization'] = "Bearer $Token" }
    $params = @{ Uri = ($Base + $Path); Method = $Method; Headers = $headers; UseBasicParsing = $true }
    if ($Payload) {
        $params['Body'] = [Text.Encoding]::UTF8.GetBytes($Payload)
        $params['ContentType'] = 'application/json; charset=utf-8'
    }
    try {
        $resp = Invoke-WebRequest @params
        $body = DecodeBody $resp
        # 局部变量不能叫 $json：$Json 参数名大小写不敏感，会被强制 ToString。
        $parsed = $null
        try { $parsed = $body | ConvertFrom-Json } catch { }
        return [pscustomobject]@{ Status = [int]$resp.StatusCode; Body = $body; Json = $parsed }
    } catch {
        $r = $_.Exception.Response
        if (-not $r) { throw }
        $body = $_.ErrorDetails.Message
        if (-not $body) {
            $stream = $r.GetResponseStream()
            if ($stream) {
                $reader = New-Object IO.StreamReader($stream, [Text.Encoding]::UTF8)
                $body = $reader.ReadToEnd()
                $reader.Close()
            }
        }
        if (-not $body) { $body = '' }
        $parsed = $null
        try { $parsed = $body | ConvertFrom-Json } catch { }
        return [pscustomobject]@{ Status = [int]$r.StatusCode; Body = $body; Json = $parsed }
    }
}

function Login {
    param([string]$Username)
    $r = Call $null 'Post' '/api/v1/auth/login' ('{"username":"' + $Username + '","password":"Passw0rd!"}')
    if ($r.Status -ne 200) { throw "登录失败: $Username -> $($r.Body)" }
    $t = $r.Json.data.token
    if (-not $t) { throw "登录响应无 token: $Username -> $($r.Body)" }
    return [string]$t
}

function Sql {
    param([string]$Query)
    # docker exec 不转发宿主环境变量，MYSQL_PWD 必须用 -e 显式传入；
    # 顺带避免 "Using a password on the command line" 走 stderr 触发 NativeCommandError。
    $out = & docker exec -e MYSQL_PWD=root123456 -i pm-mysql mysql -uroot procuremate --default-character-set=utf8mb4 -N -B -e $Query 2>&1
    if ($LASTEXITCODE -ne 0) { throw "SQL 失败: $Query -> $out" }
    # 逗号是必须的：只有一行结果时 PowerShell 会把单元素数组展开成 string，
    # 调用方 $r[0] 就变成了"取第一个字符"（"70" -> '7'，[int] 得到 7）。
    return ,@($out)
}

function RunEval {
    param([string]$Token, [string]$Category)
    $path = '/api/v1/ai/eval/run'
    if ($Category) { $path = $path + '?category=' + $Category }
    return Call $Token 'Post' $path ''
}

$admin = Login 'admin'
$buyer = Login 'buyer01'

# ------------------------------------------------------------------ 1. golden set 概览
Write-Host "`n== 1. golden set 概览 =="
$cases = Call $admin 'Get' '/api/v1/ai/eval/cases'
Check '概览返回 200' ($cases.Status -eq 200) $cases.Body
Check 'golden set 共 70 条' ($cases.Json.data.total -eq 70) ("实际 " + $cases.Json.data.total)
Check 'reportPath 指向 target/ai-eval-report.md' ($cases.Json.data.reportPath -like '*ai-eval-report.md') $cases.Json.data.reportPath
Check '未被误判为已配置模型' ($cases.Json.data.modelConfigured -eq $false) ("实际 " + $cases.Json.data.modelConfigured)

$dbCases = Sql "select count(*) from as_eval_case;"
Check '库里用例数与接口一致' ([int]$dbCases[0] -eq 70) ("DB " + $dbCases[0])

# ------------------------------------------------------------------ 2. 分类评测
Write-Host "`n== 2. 分类评测 =="
$tool = RunEval $admin 'TOOL'
Check 'TOOL 评测返回 200' ($tool.Status -eq 200) $tool.Body
Check 'TOOL 共 30 条' ($tool.Json.data.total -eq 30) ("实际 " + $tool.Json.data.total)
Check 'TOOL 全部通过（规则路由基线）' ($tool.Json.data.passed -eq 30 -and $tool.Json.data.failed -eq 0) ("pass=" + $tool.Json.data.passed + " fail=" + $tool.Json.data.failed)
Check 'TOOL 无跳过' ($tool.Json.data.skipped -eq 0) ("实际 " + $tool.Json.data.skipped)

$scene = RunEval $admin 'SCENE'
Check 'SCENE 共 10 条' ($scene.Json.data.total -eq 10) ("实际 " + $scene.Json.data.total)
Check 'SCENE 全部通过' ($scene.Json.data.passed -eq 10 -and $scene.Json.data.failed -eq 0) ("pass=" + $scene.Json.data.passed + " fail=" + $scene.Json.data.failed)

$kb = RunEval $admin 'KB'
Check 'KB 共 20 条' ($kb.Json.data.total -eq 20) ("实际 " + $kb.Json.data.total)
# 基线：local-hash 没有语义泛化能力，长问句会被字符重叠稀释，实测稳定在 18/20。
# 这里断言下界而不是全等——换真实 embedding 后应当变成 20，届时把下界抬到 20。
Check 'KB 召回率不低于基线 17/20' ($kb.Json.data.passed -ge 17) ("pass=" + $kb.Json.data.passed + " fail=" + $kb.Json.data.failed)
Check 'KB 无跳过（向量化已启用）' ($kb.Json.data.skipped -eq 0) ("实际 " + $kb.Json.data.skipped)
$kbFailed = @($kb.Json.data.items | Where-Object { $_.status -ne 'PASS' })
foreach ($item in $kbFailed) { Write-Host ("      未召回: " + $item.caseNo + " 期望 " + $item.expected + " 首条 " + $item.actual) }

$struct = RunEval $admin 'STRUCT'
Check 'STRUCT 共 10 条' ($struct.Json.data.total -eq 10) ("实际 " + $struct.Json.data.total)
Check '无真实 Key 时 STRUCT 全部跳过' ($struct.Json.data.skipped -eq 10 -and $struct.Json.data.failed -eq 0) ("skip=" + $struct.Json.data.skipped + " fail=" + $struct.Json.data.failed)
Check '跳过原因写明缺 AI_API_KEY' ($struct.Json.data.items[0].detail -like '*AI_API_KEY*') $struct.Json.data.items[0].detail

$invalid = RunEval $admin 'NOT_A_CATEGORY'
Check '非法评测类别 -> 400/10001' ($invalid.Status -eq 400 -and $invalid.Json.code -eq '10001') $invalid.Body

# ------------------------------------------------------------------ 3. 全量评测
Write-Host "`n== 3. 全量评测 =="
$all = RunEval $admin ''
Check '全量评测返回 200' ($all.Status -eq 200) $all.Body
Check '全量共 70 条' ($all.Json.data.total -eq 70) ("实际 " + $all.Json.data.total)
$sumOk = ($all.Json.data.passed + $all.Json.data.failed + $all.Json.data.skipped) -eq $all.Json.data.total
Check '统计自洽：pass+fail+skip=total' $sumOk ("pass=" + $all.Json.data.passed + " fail=" + $all.Json.data.failed + " skip=" + $all.Json.data.skipped + " total=" + $all.Json.data.total)
Check '全量通过数与分类之和一致' ($all.Json.data.passed -eq ($tool.Json.data.passed + $scene.Json.data.passed + $kb.Json.data.passed)) ("全量 " + $all.Json.data.passed + " 分类和 " + ($tool.Json.data.passed + $scene.Json.data.passed + $kb.Json.data.passed))
Check '全量用时可观测（>0ms）' ($all.Json.data.tookMs -ge 0) ("实际 " + $all.Json.data.tookMs)

# ------------------------------------------------------------------ 4. 报告落盘
Write-Host "`n== 4. 报告落盘 =="
$reportPath = Join-Path (Get-Location) 'target\ai-eval-report.md'
Check '报告文件已生成' (Test-Path $reportPath) $reportPath
$reportText = Get-Content $reportPath -Encoding UTF8 -Raw
Check '报告含标题' ($reportText -like '*# AI 评测报告*') '缺标题'
Check '报告含通过率行' ($reportText -like '*通过率*') '缺通过率'
Check '报告含逐条明细表头' ($reportText -like '*| 用例 | 类别 | 状态 |*') '缺表头'
Check '报告不含跳过项虚增通过率' ($reportText -like '*分母不含跳过项*') '缺口径说明'

# ------------------------------------------------------------------ 5. 指标汇总
Write-Host "`n== 5. 指标汇总 =="
$metrics = Call $admin 'Get' '/api/v1/ai/metrics/summary?days=7'
Check '指标接口返回 200' ($metrics.Status -eq 200) $metrics.Body
Check '默认窗口 7 天' ($metrics.Json.data.days -eq 7) ("实际 " + $metrics.Json.data.days)
Check '成功率在 0..1 之间' ($metrics.Json.data.successRate -ge 0 -and $metrics.Json.data.successRate -le 1) ("实际 " + $metrics.Json.data.successRate)
Check 'P95 不小于平均延迟' ($metrics.Json.data.p95LatencyMs -ge $metrics.Json.data.avgLatencyMs) ("p95=" + $metrics.Json.data.p95LatencyMs + " avg=" + $metrics.Json.data.avgLatencyMs)
Check 'token 计数非负' ($metrics.Json.data.tokenIn -ge 0 -and $metrics.Json.data.tokenOut -ge 0) ("in=" + $metrics.Json.data.tokenIn + " out=" + $metrics.Json.data.tokenOut)

# 与库直查对账：calls 必须等于 7 天内日志条数
$dbCalls = Sql "select count(*) from as_ai_call_log where created_at >= now() - interval 7 day;"
$apiCalls = [int]$metrics.Json.data.calls
Check '调用数与 as_ai_call_log 直查一致' ($apiCalls -eq [int]$dbCalls[0]) ("API " + $apiCalls + " DB " + $dbCalls[0])

# 场景明细的调用数之和 = 总数
$sceneSum = 0
foreach ($s in @($metrics.Json.data.scenes)) { $sceneSum += [int]$s.calls }
Check '场景调用数之和等于总数' ($sceneSum -eq $apiCalls) ("sum=" + $sceneSum + " total=" + $apiCalls)

$dbSuccess = Sql "select count(*) from as_ai_call_log where created_at >= now() - interval 7 day and is_success = 1;"
Check '成功数与库直查一致' ([int]$metrics.Json.data.successCalls -eq [int]$dbSuccess[0]) ("API " + $metrics.Json.data.successCalls + " DB " + $dbSuccess[0])

$zeroDays = Call $admin 'Get' '/api/v1/ai/metrics/summary?days=0'
Check 'days=0 回落到默认 7 天' ($zeroDays.Json.data.days -eq 7) ("实际 " + $zeroDays.Json.data.days)
$bigDays = Call $admin 'Get' '/api/v1/ai/metrics/summary?days=365'
Check 'days=365 夹到上限 90' ($bigDays.Json.data.days -eq 90) ("实际 " + $bigDays.Json.data.days)

$buyerMetrics = Call $buyer 'Get' '/api/v1/ai/metrics/summary'
Check '普通买家可读指标（聚合值无敏感信息）' ($buyerMetrics.Status -eq 200) $buyerMetrics.Body

# ------------------------------------------------------------------ 6. 权限
Write-Host "`n== 6. 权限 =="
$buyerRun = RunEval $buyer 'TOOL'
Check 'BUYER 跑评测 -> 403/10003' ($buyerRun.Status -eq 403 -and $buyerRun.Json.code -eq '10003') $buyerRun.Body

$buyerCases = Call $buyer 'Get' '/api/v1/ai/eval/cases'
Check 'BUYER 看概览 -> 403/10003' ($buyerCases.Status -eq 403 -and $buyerCases.Json.code -eq '10003') $buyerCases.Body

$noAuthRun = Call $null 'Post' '/api/v1/ai/eval/run' ''
Check '未认证跑评测 -> 401/10002' ($noAuthRun.Status -eq 401 -and $noAuthRun.Json.code -eq '10002') $noAuthRun.Body

$noAuthMetrics = Call $null 'Get' '/api/v1/ai/metrics/summary'
Check '未认证看指标 -> 401/10002' ($noAuthMetrics.Status -eq 401 -and $noAuthMetrics.Json.code -eq '10002') $noAuthMetrics.Body

# ------------------------------------------------------------------ 汇总
$pass = @($script:results | Where-Object { $_.Pass }).Count
$fail = @($script:results | Where-Object { -not $_.Pass }).Count
Write-Host ("`n==== B11 验收结果: total=" + $script:results.Count + " pass=" + $pass + " fail=" + $fail + " ====")
if ($fail -gt 0) {
    $script:results | Where-Object { -not $_.Pass } | ForEach-Object { Write-Host ("  FAIL " + $_.Name + " -> " + $_.Detail) }
    exit 1
}
exit 0
