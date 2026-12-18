# B9 验收：AI 对话链路（docs/03 3.11、docs/05 5.5、docs/04 4.8/4.9/4.10）
# 运行方式（必须）：powershell -NoProfile -ExecutionPolicy Bypass -File .\tools\verify-b9.ps1
# 说明：
#   1) 本文件必须 UTF-8 with BOM，否则 PS 5.1 按 GBK 读中文断言全挂。
#   2) 本机没有真实模型 Key（application.yml 里是 sk-placeholder），
#      所以"成功流"那一路无法端到端验证；脚本验证的是：会话持久化、闸门、
#      输入护栏、SSE 事件序列与错误码、失败审计落库。模型接通后的 done 事件
#      由 AiChatServiceTest 的单元测试覆盖（Mock ChatClient）。
#   3) 断言中文一律 .Contains()，不用 -like。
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

function CallSale([string]$tok, [string]$method, [string]$path) {
    $h = @{}
    if ($tok) { $h['Authorization'] = "Bearer $tok" }
    try {
        $resp = Invoke-WebRequest -Uri "$aiBase$path" -Method $method -Headers $h
        $obj = DecodeBody $resp | ConvertFrom-Json
        return @{ status = [int]$resp.StatusCode; code = $obj.code; message = $obj.message; data = $obj.data }
    } catch {
        $sc = [int]$_.Exception.Response.StatusCode
        $body = $null
        $stream = $_.Exception.Response.GetResponseStream()
        if ($stream) { $body = (New-Object System.IO.StreamReader($stream)).ReadToEnd() }
        if (-not $body) { $body = $_.ErrorDetails.Message }
        $bc = $null; $msg = $null; $data = $null
        if ($body) { try { $o = $body | ConvertFrom-Json; $bc = $o.code; $msg = $o.message; $data = $o.data } catch {} }
        return @{ status = $sc; code = $bc; message = $msg; data = $data }
    }
}

# SSE 请求：返回原始事件文本（不解析），由调用方断言事件名顺序。
function ChatSse([string]$tok, [string]$json) {
    $h = @{ Authorization = "Bearer $tok" }
    try {
        $resp = Invoke-WebRequest -Uri "$aiBase/chat" -Method Post -Headers $h -Body ([Text.Encoding]::UTF8.GetBytes($json)) -ContentType 'application/json' -UseBasicParsing -TimeoutSec 60
        return @{ ok = $true; text = (DecodeBody $resp) }
    } catch {
        return @{ ok = $false; text = ''; error = $_.Exception.Message }
    }
}

function SseEvents([string]$text) {
    $names = New-Object System.Collections.ArrayList
    foreach ($line in ($text -split "`n")) {
        if ($line -match '^event:(\S+)') { [void]$names.Add($Matches[1]) }
    }
    return @($names)
}

function SseDataOf([string]$text, [string]$ev) {
    $lines = @($text -split "`n")
    for ($i = 0; $i -lt $lines.Count; $i++) {
        if ($lines[$i].Trim() -eq "event:$ev" -and ($i + 1) -lt $lines.Count) {
            $d = $lines[$i + 1].Trim()
            if ($d.StartsWith('data:')) { return $d.Substring(5).Trim() }
        }
    }
    return $null
}

$results = New-Object System.Collections.ArrayList
function Check([string]$name, [bool]$pass, [string]$detail) {
    [void]$results.Add([pscustomobject]@{ case = $name; pass = $pass; detail = $detail })
    Write-Host ("[{0}] {1}  {2}" -f $(if ($pass) { 'PASS' } else { 'FAIL' }), $name, $detail)
}

$admin = Login 'admin'
$buyer = Login 'buyer01'

# ---------------------------------------------------------------- 健康与闸门
$health = CallSale $admin 'GET' '/health'
Check 'health 返回模型与限额' ($health.status -eq 200 -and $health.data.maxInputChars -eq 2000 -and $health.data.dailyCalls -eq 2000) ($health.data | ConvertTo-Json -Compress)

$gate = CallSale $admin 'GET' '/gate'
Check 'gate 返回熔断状态' ($gate.status -eq 200 -and $null -ne $gate.data.circuitOpen) ($gate.data | ConvertTo-Json -Compress)

$unauth = CallSale $null 'GET' '/conversations'
Check '未认证 401/10002' ($unauth.status -eq 401 -and $unauth.code -eq '10002') ("status=$($unauth.status) code=$($unauth.code)")

# ---------------------------------------------------------------- 会话列表
$convList = CallSale $admin 'GET' '/conversations'
Check '会话列表 200' ($convList.status -eq 200 -and $null -ne @($convList.data)) ("count=$(@($convList.data).Count)")

# ---------------------------------------------------------------- SSE：输入护栏
$tooLong = 'x' * 2100
$sse = ChatSse $admin ('{"message":"' + $tooLong + '","scene":"GENERAL"}')
$evs = SseEvents $sse.text
$errData = SseDataOf $sse.text 'error'
Check '超长输入 → 仅 error 且无 done' ($sse.ok -and ($evs -contains 'error') -and -not ($evs -contains 'done')) ($evs -join ',')
Check '超长输入 → 90008' ($errData -and ($errData | ConvertFrom-Json).code -eq '90008') $errData

# ---------------------------------------------------------------- SSE：未知场景
$sse2 = ChatSse $buyer '{"message":"你好","scene":"NOT_A_SCENE"}'
$evs2 = SseEvents $sse2.text
$err2 = SseDataOf $sse2.text 'error'
Check '未注册场景 → 90009' ($evs2 -contains 'error' -and ($err2 | ConvertFrom-Json).code -eq '90009') (($evs2 -join ',') + ' ' + $err2)

# ---------------------------------------------------------------- SSE：模型不可用（无 Key）
# 本环境 Key 是占位符，模型必然 401 → 期望 meta + error(90001) + done 不出现。
# B14 起 KB_QA 走 RAG（无命中直接返回话术），模型不可用用 GENERAL 验证
$sse3 = ChatSse $admin '{"message":"库存有多少","scene":"GENERAL"}'
$evs3 = SseEvents $sse3.text
$err3 = SseDataOf $sse3.text 'error'
Check '模型不可用 → error 且无 done' ($sse3.ok -and ($evs3 -contains 'error') -and -not ($evs3 -contains 'done')) ($evs3 -join ',')
Check '模型不可用 → 90001' ($err3 -and ($err3 | ConvertFrom-Json).code -eq '90001') $err3

# meta 里的 conversationId 必须能查回会话，且 user 消息已落库
$meta3 = SseDataOf $sse3.text 'meta'
$convId = ($meta3 | ConvertFrom-Json).conversationId
Check 'meta 带 conversationId' ($convId -gt 0) "conversationId=$convId"

$detail = CallSale $admin 'GET' "/conversations/$convId"
$msgs = @($detail.data.messages)
Check '会话详情含 user 消息' ($detail.status -eq 200 -and $msgs.Count -ge 1 -and $msgs[0].role -eq 'user') ("messages=$($msgs.Count)")

# 失败也要落 as_ai_call_log（is_success=0, error_code=90001）——由 Be 单测覆盖 DB，
# 这里用"删会话后列表不含它"验证级联删除与归属校验。
$del = CallSale $admin 'DELETE' "/conversations/$convId"
Check '删除会话 200' ($del.status -eq 200 -and $del.code -eq '0') ("code=$($del.code)")
$detail2 = CallSale $admin 'GET' "/conversations/$convId"
Check '删除后详情 404/10003' ($detail2.status -eq 404 -or $detail2.code -eq '10003') ("status=$($detail2.status) code=$($detail2.code)")

# 归属校验：买家不能读管理员的会话
$other = ChatSse $admin '{"message":"第二条","scene":"GENERAL"}'
$otherMeta = SseDataOf $other.text 'meta'
$otherId = ($otherMeta | ConvertFrom-Json).conversationId
$cross = CallSale $buyer 'GET' "/conversations/$otherId"
Check '跨用户会话 403/10003' ($cross.status -eq 403 -or $cross.code -eq '10003') ("status=$($cross.status) code=$($cross.code)")
[void](CallSale $admin 'DELETE' "/conversations/$otherId")

# ---------------------------------------------------------------- 汇总
$total = $results.Count
$pass = @($results | Where-Object { $_.pass }).Count
Write-Host ''
Write-Host ("B9 结果：$pass/$total 通过")
if ($pass -ne $total) {
    $results | Where-Object { -not $_.pass } | ForEach-Object { Write-Host ("  FAIL {0} — {1}" -f $_.case, $_.detail) }
    exit 1
}
exit 0
