# =============================================================================
# B12 T3.1 自然语言建申请（/ai/pr/draft）端到端验收
#
# 通过标准（docs/08 8.3 T3.1）：
#   - 20 条标注语句，物料编码正确 >= 17 条
#   - 数量正确、部门/交期能识别、需求不明确时返回 needMoreInfo 而不是瞎猜
#   - 闸门：超长 90008、空文本 10001、未登录 401
#
# 说明：本仓库没有真实 AI_API_KEY，走的是 PrDraftParser 规则路径，
# 响应里 modelTrace.fallback=true。规则路径的分数是"基线"——配了 Key 后
# 应在此基础上继续提升，而不是靠降级拿分。
#
# 运行前置：
#   1. docker compose 三容器在跑
#   2. 应用已启动（mvn -o -B spring-boot:run），:8080 可访问
#
# 运行：
#   powershell -NoProfile -ExecutionPolicy Bypass -File .\tools\verify-b12.ps1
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
    return [string]$r.Json.data.token
}

function Draft {
    param([string]$Token, [string]$Text)
    # 文本里可能有双引号/反斜杠：统一走 ConvertTo-Json 转义，别手拼
    $payload = @{ text = $Text } | ConvertTo-Json -Compress
    return Call $Token 'Post' '/ai/pr/draft' $payload
}

$admin = Login 'admin'
$buyer = Login 'buyer01'
$warehouse = Login 'wh01'

# ------------------------------------------------------------------ 1. 健康与闸门
Write-Host "`n== 1. 健康与闸门 =="
$health = Call $admin 'Get' '/ai/health'
Check 'health 返回 200' ($health.Status -eq 200) $health.Body
Check '未配 Key 时如实报告 modelConfigured=false' ($health.Json.data.modelConfigured -eq $false) ("实际 " + $health.Json.data.modelConfigured)

$gate = Call $admin 'Get' '/ai/gate'
Check 'gate 打开' ($gate.Json.data.enabled -eq $true) $gate.Body

$tooLong = '采购电容' + ('啊' * 2100)
$longResp = Draft $admin $tooLong
Check '超长文本返回 90008' ($longResp.Json.code -eq '90008') $longResp.Body
Check '超长不消耗模型调用（HTTP 200 业务码）' ($longResp.Status -eq 200) ("HTTP " + $longResp.Status)

$blank = Draft $admin '   '
Check '空文本返回 10001' ($blank.Json.code -eq '10001') $blank.Body

$anon = Draft '' '采购 0402 10UF 25V 电容 200 个'
Check '未登录返回 401' ($anon.Status -eq 401) ("HTTP " + $anon.Status)

$byWarehouse = Draft $warehouse '0402 10UF 25V 电容 10 个'
Check '仓管也能起草申请（无角色限制）' ($byWarehouse.Status -eq 200) $byWarehouse.Body

# ------------------------------------------------------------------ 2. 20 条标注语句
Write-Host "`n== 2. 20 条标注语句识别 =="
$today = (Get-Date).Date
$monthEnd = [datetime]::new($today.Year, $today.Month,
    [datetime]::DaysInMonth($today.Year, $today.Month)).ToString('yyyy-MM-dd')
$nextMonth = $today.AddMonths(1)
$nextMonthEnd = [datetime]::new($nextMonth.Year, $nextMonth.Month,
    [datetime]::DaysInMonth($nextMonth.Year, $nextMonth.Month)).ToString('yyyy-MM-dd')

# expect 支持一行多个编码（分号分隔），qty 同构
$cases = @(
    @{ text = 'CAP-0402-10UF-25V 要 300 个';      expect = 'CAP-0402-10UF-25V';    qty = '300' },
    @{ text = '0402 10UF 25V 电容 200 个';         expect = 'CAP-0402-10UF-25V';    qty = '200' },
    @{ text = '0402 100NF 50V 电容 500 个';        expect = 'CAP-0402-100NF-50V';   qty = '500' },
    @{ text = '需要两百个 0402 100PF 25V 电容';    expect = 'CAP-0402-100PF-25V';   qty = '200' },
    @{ text = '200个 0402 10UF 25V 电容 和 300个 0402 100NF 16V 电容';
       expect = 'CAP-0402-10UF-25V;CAP-0402-100NF-16V'; qty = '200;300' },
    @{ text = '帮我把 CAP-0402-100NF-25V 报 100 个'; expect = 'CAP-0402-100NF-25V';  qty = '100' },
    @{ text = '三层瓦楞纸箱 400X300X250 要 50 个';  expect = 'BOX-3LAYER-400X300X250'; qty = '50' },
    @{ text = 'BIT-PH1-75MM-S2 要 20 个';           expect = 'BIT-PH1-75MM-S2';      qty = '20' },
    @{ text = 'D02 采购 0402 100NF 25V 电容 300 个，月底前到'; expect = 'CAP-0402-100NF-25V'; qty = '300' },
    @{ text = '下个月月底前要 500 个 0402 100PF 16V 电容';     expect = 'CAP-0402-100PF-16V'; qty = '500' },
    @{ text = '2027-01-15 前到，采购 0402 100NF 25V 电容 150 个'; expect = 'CAP-0402-100NF-25V'; qty = '150' },
    @{ text = '0402 10UF 25V 电容，需要 80 个';     expect = 'CAP-0402-10UF-25V';    qty = '80' },
    @{ text = '采购 D04 200 个 0402 10UF 25V 电容'; expect = 'CAP-0402-10UF-25V';    qty = '200' },
    @{ text = '0402 100NF 25V 电容 30 个，0402 10UF 16V 电容 40 个';
       expect = 'CAP-0402-100NF-25V;CAP-0402-10UF-16V'; qty = '30;40' },
    @{ text = '0402 1UF 16V 电容 100 个';           expect = 'CAP-0402-1UF-16V';     qty = '100' },
    @{ text = '0402 100PF 50V 电容 60 个';          expect = 'CAP-0402-100PF-50V';   qty = '60' },
    @{ text = '三层瓦楞纸箱 300X200X150 要 20 个';  expect = 'BOX-3LAYER-300X200X150'; qty = '20' },
    @{ text = 'CAP-0402-1UF-25V 需要 400 个';       expect = 'CAP-0402-1UF-25V';     qty = '400' },
    @{ text = '0402 10UF 16V 电容 250 个';          expect = 'CAP-0402-10UF-16V';    qty = '250' },
    @{ text = '0402 100NF 16V 电容 120 个';         expect = 'CAP-0402-100NF-16V';   qty = '120' }
)

$correct = 0
$index = 0
foreach ($case in $cases) {
    $index++
    $resp = Draft $buyer $case.text
    $codes = @()
    $qtys = @()
    $fallbackOk = $false
    if ($resp.Json -and $resp.Json.data) {
        foreach ($line in @($resp.Json.data.lines)) {
            $codes += [string]$line.itemCode
            $qtys += [string]$line.qty
        }
        $fallbackOk = ($resp.Json.data.modelTrace.fallback -eq $true)
    }
    $expectCodes = $case.expect.Split(';')
    $expectQtys = $case.qty.Split(';')
    $codeOk = ($codes.Count -eq $expectCodes.Count)
    if ($codeOk) {
        for ($i = 0; $i -lt $expectCodes.Count; $i++) {
            if ($codes[$i] -ne $expectCodes[$i]) { $codeOk = $false }
        }
    }
    $qtyOk = ($qtys.Count -eq $expectQtys.Count)
    if ($qtyOk) {
        for ($i = 0; $i -lt $expectQtys.Count; $i++) {
            if ($qtys[$i] -ne $expectQtys[$i]) { $qtyOk = $false }
        }
    }
    if ($codeOk -and $qtyOk -and $fallbackOk) { $correct++ }
    Check ("[{0,2}] {1}" -f $index, $case.text) ($codeOk -and $qtyOk -and $fallbackOk) `
        ("期望 " + $case.expect + " / " + $case.qty + "，实际 " + ($codes -join ';') + " / " + ($qtys -join ';'))
}

Write-Host ("`n  规则路径正确 " + $correct + " / " + $cases.Count)
Check '20 条标注语句编码+数量正确 >= 17 条（docs/08 8.3 门槛）' ($correct -ge 17) ("实际 " + $correct)

# ------------------------------------------------------------------ 3. 字段识别
Write-Host "`n== 3. 部门与交期 =="
$deptCase = Draft $buyer 'D02 采购 0402 100NF 25V 电容 300 个，月底前到'
Check '识别部门 D02' ($deptCase.Json.data.deptCode -eq 'D02') ("实际 " + $deptCase.Json.data.deptCode)
Check '「月底前到」落到本月最后一天' ($deptCase.Json.data.expectDate -eq $monthEnd) `
    ("实际 " + $deptCase.Json.data.expectDate + "，期望 " + $monthEnd)

$nextCase = Draft $buyer '下个月月底前要 500 个 0402 100PF 16V 电容'
Check '「下个月月底」落到下月最后一天' ($nextCase.Json.data.expectDate -eq $nextMonthEnd) `
    ("实际 " + $nextCase.Json.data.expectDate + "，期望 " + $nextMonthEnd)

$absCase = Draft $buyer '2027-01-15 前到，采购 0402 100NF 25V 电容 150 个'
Check '绝对日期原样识别' ($absCase.Json.data.expectDate -eq '2027-01-15') ("实际 " + $absCase.Json.data.expectDate)
Check '交期句不额外产生空行' (@($absCase.Json.data.lines).Count -eq 1) ("实际 " + @($absCase.Json.data.lines).Count + " 行")

$deptCase2 = Draft $buyer '采购 D04 200 个 0402 10UF 25V 电容'
Check '识别部门 D04' ($deptCase2.Json.data.deptCode -eq 'D04') ("实际 " + $deptCase2.Json.data.deptCode)

# ------------------------------------------------------------------ 4. 模糊需求不瞎猜
Write-Host "`n== 4. 需求不明时给 needMoreInfo =="
$ambiguous = Draft $buyer '0402 10UF 电容 200 个'
Check '只说封装+容值时不猜耐压' ($null -eq @($ambiguous.Json.data.lines)[0].itemCode) `
    ("实际 " + @($ambiguous.Json.data.lines)[0].itemCode)
Check '多候选时 needMoreInfo 提示选择' ((@($ambiguous.Json.data.needMoreInfo) -join ' ') -like '*候选*') `
    ((@($ambiguous.Json.data.needMoreInfo) -join ' | '))

$unknown = Draft $buyer '买点电容和电阻'
Check '完全泛称时返回未识别提示' ((@($unknown.Json.data.needMoreInfo) -join ' ') -like '*未能识别*') `
    ((@($unknown.Json.data.needMoreInfo) -join ' | '))
Check '未识别时仍占位一行便于手填' (@($unknown.Json.data.lines).Count -eq 1) `
    ("实际 " + @($unknown.Json.data.lines).Count)

# ------------------------------------------------------------------ 5. 响应结构
Write-Host "`n== 5. 响应结构 =="
$one = Draft $buyer 'CAP-0402-10UF-25V 要 300 个'
Check 'rawText 原样回显' ($one.Json.data.rawText -eq 'CAP-0402-10UF-25V 要 300 个') $one.Json.data.rawText
Check 'modelTrace 带 fallback=true' ($one.Json.data.modelTrace.fallback -eq $true) ("实际 " + $one.Json.data.modelTrace.fallback)
Check '规则路径 toolCalls 为查价次数（>=0）' ($one.Json.data.modelTrace.toolCalls -ge 0) ("实际 " + $one.Json.data.modelTrace.toolCalls)
Check '行带单位与置信度' ($null -ne @($one.Json.data.lines)[0].unit -and $null -ne @($one.Json.data.lines)[0].confidence) `
    (@($one.Json.data.lines)[0].unit + " / " + @($one.Json.data.lines)[0].confidence)
Check '编码直给时置信度 0.99' ([double]@($one.Json.data.lines)[0].confidence -eq 0.99) ("实际 " + @($one.Json.data.lines)[0].confidence)

# ------------------------------------------------------------------ 汇总
Write-Host "`n================ 汇总 ================"
$pass = @($script:results | Where-Object { $_.Pass }).Count
$fail = @($script:results | Where-Object { -not $_.Pass }).Count
Write-Host ("  用例 " + $script:results.Count + " 项：通过 " + $pass + "，失败 " + $fail)
if ($fail -gt 0) {
    Write-Host "`n失败明细："
    $script:results | Where-Object { -not $_.Pass } | ForEach-Object { Write-Host ("  - " + $_.Name + " -> " + $_.Detail) }
    exit 1
}
Write-Host "`n全部通过。"
