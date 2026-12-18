# B14 验收：KB_QA 接入 RAG（docs/04 S-6、docs/05 5.5、docs/03 3.11、docs/08 T4.4）
# 运行方式（必须）：powershell -NoProfile -ExecutionPolicy Bypass -File .\tools\verify-b14.ps1
# 说明：
#   1) 本文件必须 UTF-8 with BOM，否则 PS 5.1 按 GBK 读中文断言全挂。
#   2) 本环境模型 Key 是占位符（AI_API_KEY=sk-placeholder）：
#      - 有命中的 KB_QA 流：断言 chat 先发 citation 事件（与真实 /kb/search 命中一致），
#        随后模型 401 走 error(90001) 且无 done；若配了真实 Key（/ai/health 的
#        modelConfigured=true），改为断言 done 且无 error。
#      - 无命中的 KB_QA 流：固定话术「知识库中未找到相关依据。」+ done，完全不调模型。
#      - GENERAL 场景即使检索有命中也不发 citation（RAG 只挂 KB_QA）。
#   3) 没有索引文档时，脚本会用 tools/kb-corpus/contract-01.txt 补一份；已有就复用。
$ErrorActionPreference = 'Stop'
Add-Type -AssemblyName System.Net.Http
$base = 'http://localhost:8080/api/v1'
$aiBase = 'http://localhost:8080/ai'
$CorpusDir = Join-Path $PSScriptRoot 'kb-corpus'
$script:results = New-Object System.Collections.ArrayList

function DecodeBody($resp) {
    return [Text.Encoding]::UTF8.GetString($resp.RawContentStream.ToArray())
}

# 调业务 API（返回统一 Result 包裹的 JSON）
function CallApi([string]$tok, [string]$method, [string]$path, [string]$json) {
    $h = @{}
    if ($tok) { $h['Authorization'] = "Bearer $tok" }
    $params = @{ Uri = "$base$path"; Method = $method; Headers = $h; UseBasicParsing = $true }
    if ($json) {
        $params['Body'] = [Text.Encoding]::UTF8.GetBytes($json)
        $params['ContentType'] = 'application/json; charset=utf-8'
    }
    try {
        $resp = Invoke-WebRequest @params
        $obj = DecodeBody $resp | ConvertFrom-Json
        return @{ status = [int]$resp.StatusCode; code = $obj.code; message = $obj.message; data = $obj.data }
    } catch {
        $sc = [int]$_.Exception.Response.StatusCode
        $body = $_.ErrorDetails.Message
        if (-not $body) {
            $stream = $_.Exception.Response.GetResponseStream()
            if ($stream) {
                $reader = New-Object IO.StreamReader($stream, [Text.Encoding]::UTF8)
                $body = $reader.ReadToEnd()
                $reader.Close()
            }
        }
        $bc = $null; $msg = $null; $data = $null
        if ($body) { try { $o = $body | ConvertFrom-Json; $bc = $o.code; $msg = $o.message; $data = $o.data } catch {} }
        return @{ status = $sc; code = $bc; message = $msg; data = $data }
    }
}

# 调 /ai 下的普通 JSON 端点
function CallAi([string]$tok, [string]$method, [string]$path) {
    $h = @{}
    if ($tok) { $h['Authorization'] = "Bearer $tok" }
    try {
        $resp = Invoke-WebRequest -Uri "$aiBase$path" -Method $method -Headers $h -UseBasicParsing
        $obj = DecodeBody $resp | ConvertFrom-Json
        return @{ status = [int]$resp.StatusCode; code = $obj.code; message = $obj.message; data = $obj.data }
    } catch {
        $sc = [int]$_.Exception.Response.StatusCode
        $body = $_.ErrorDetails.Message
        if (-not $body) {
            $stream = $_.Exception.Response.GetResponseStream()
            if ($stream) {
                $reader = New-Object IO.StreamReader($stream, [Text.Encoding]::UTF8)
                $body = $reader.ReadToEnd()
                $reader.Close()
            }
        }
        $bc = $null; $msg = $null; $data = $null
        if ($body) { try { $o = $body | ConvertFrom-Json; $bc = $o.code; $msg = $o.message; $data = $o.data } catch {} }
        return @{ status = $sc; code = $bc; message = $msg; data = $data }
    }
}

function Login([string]$u) {
    $b = '{"username":"' + $u + '","password":"Passw0rd!"}'
    $r = Invoke-RestMethod -Uri "$base/auth/login" -Method Post -Body ([Text.Encoding]::UTF8.GetBytes($b)) -ContentType 'application/json'
    return $r.data.token
}

function Search([string]$tok, [string]$query, [int]$topK) {
    $payload = @{ query = $query; topK = $topK } | ConvertTo-Json -Compress
    return CallApi $tok 'Post' '/kb/search' $payload
}

function Upload([string]$tok, [string]$path, [string]$docType, [string]$title) {
    $client = New-Object System.Net.Http.HttpClient
    $client.DefaultRequestHeaders.Authorization =
        (New-Object System.Net.Http.Headers.AuthenticationHeaderValue('Bearer', $tok))
    $form = New-Object System.Net.Http.MultipartFormDataContent
    $bytes = [IO.File]::ReadAllBytes($path)
    $fileContent = New-Object -TypeName System.Net.Http.ByteArrayContent -ArgumentList @(, $bytes)
    $fileContent.Headers.ContentType =
        [System.Net.Http.Headers.MediaTypeHeaderValue]::Parse('text/plain; charset=utf-8')
    $form.Add($fileContent, 'file', [IO.Path]::GetFileName($path))
    $form.Add((New-Object System.Net.Http.StringContent($docType)), 'docType')
    $form.Add((New-Object System.Net.Http.StringContent($title, [Text.Encoding]::UTF8)), 'title')
    try {
        $resp = $client.PostAsync(($base + '/kb/documents'), $form).Result
        $body = $resp.Content.ReadAsStringAsync().Result
        $obj = $null
        try { $obj = $body | ConvertFrom-Json } catch { }
        return @{ status = [int]$resp.StatusCode; code = $obj.code; data = $obj.data; body = $body }
    } finally {
        $client.Dispose()
    }
}

function WaitIndexed([string]$tok, [long]$id, [int]$timeoutSeconds = 90) {
    $deadline = (Get-Date).AddSeconds($timeoutSeconds)
    $last = $null
    while ((Get-Date) -lt $deadline) {
        $r = CallApi $tok 'Get' ('/kb/documents/' + $id + '/index-status') $null
        $last = $r.data
        if ($last.status -eq 'SUCCESS' -or $last.status -eq 'FAILED') { return $last }
        Start-Sleep -Milliseconds 400
    }
    return $last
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

# 取某个事件名的全部 data（索引编号 1..N 时用来逐条断言）
function SseAllDataOf([string]$text, [string]$ev) {
    $out = New-Object System.Collections.ArrayList
    $lines = @($text -split "`n")
    for ($i = 0; $i -lt $lines.Count; $i++) {
        if ($lines[$i].Trim() -eq "event:$ev" -and ($i + 1) -lt $lines.Count) {
            $d = $lines[$i + 1].Trim()
            if ($d.StartsWith('data:')) { [void]$out.Add($d.Substring(5).Trim()) }
        }
    }
    return @($out)
}

function Check([string]$name, [bool]$pass, [string]$detail) {
    [void]$script:results.Add([pscustomobject]@{ case = $name; pass = $pass; detail = $detail })
    Write-Host ("[{0}] {1}  {2}" -f $(if ($pass) { 'PASS' } else { 'FAIL' }), $name, $detail)
}

# ---------------------------------------------------------------- 0. 登录与前置
$admin = Login 'admin'
$health = CallAi $admin 'GET' '/health'
$modelConfigured = [bool]$health.data.modelConfigured
Write-Host ("模型 Key 已配置 = " + $modelConfigured + "（false 时用 error 90001 验证 RAG 前的 citation 顺序）")

$probe = Search $admin '质量异议期是多久' 6
if (@($probe.data.hits).Count -eq 0) {
    Write-Host '  检索无命中，补传 contract-01.txt ...'
    $src = Join-Path $CorpusDir 'contract-01.txt'
    $title = ([IO.File]::ReadAllLines($src, [Text.Encoding]::UTF8))[0] -replace '^标题：', ''
    $up = Upload $admin $src 'contract' $title
    if ($up.status -eq 200 -and $up.data.id) {
        $st = WaitIndexed $admin ([long]$up.data.id) 90
        Write-Host ("  补传文档 id=" + $up.data.id + " 索引=" + $st.status)
    } else {
        Write-Host ("  补传失败: " + $up.body)
    }
    $probe = Search $admin '质量异议期是多久' 6
}
$searchHits = @($probe.data.hits)
Check '前置：检索「质量异议期」有命中' ($probe.status -eq 200 -and $searchHits.Count -gt 0) ("hits=" + $searchHits.Count)

# ---------------------------------------------------------------- 1. 有命中的 KB_QA
$sse = ChatSse $admin '{"message":"质量异议期是多久","scene":"KB_QA"}'
$evs = @(SseEvents $sse.text)
$metaRaw = SseDataOf $sse.text 'meta'
$convId = $null
if ($metaRaw) { $convId = ($metaRaw | ConvertFrom-Json).conversationId }

Check '有命中：SSE 首个事件是 meta' ($sse.ok -and $evs.Count -gt 0 -and $evs[0] -eq 'meta') ("events=" + ($evs -join ','))
Check '有命中：meta 带 conversationId 且已建会话' ($convId -gt 0) ("conversationId=" + $convId)
Check '有命中：meta 在 citation 之前' ($evs.Count -ge 2 -and $evs[0] -eq 'meta' -and $evs[1] -eq 'citation') ("events=" + ($evs -join ','))

$citRaw = @(SseAllDataOf $sse.text 'citation')
$cits = @()
foreach ($raw in $citRaw) { $cits += ($raw | ConvertFrom-Json) }
Check '有命中：citation 条数 = 1..6（封顶 finalTopN）' ($cits.Count -ge 1 -and $cits.Count -le 6) ("count=" + $cits.Count)
if ($cits.Count -gt 0) {
    $c0 = $cits[0]
    # txt 语料没有页码，pageNo 为 null 是正常值；这里只断言字段存在且非页维度字段有效。
    Check 'citation 首条字段齐全（index=1/title/pageNo 键/chunkId/documentId）' ($c0.index -eq 1 -and $c0.title.Length -gt 0 -and $citRaw[0].Contains('"pageNo"') -and $c0.chunkId -gt 0 -and $c0.documentId -gt 0) ($citRaw[0])
    $seqOk = $true
    for ($i = 0; $i -lt $cits.Count; $i++) { if ($cits[$i].index -ne ($i + 1)) { $seqOk = $false } }
    Check 'citation 的 index 连续 1..N' $seqOk ((($cits | ForEach-Object { $_.index }) -join ','))
    Check 'citation 的 chunkId 均来自实际检索命中' (@($searchHits | Where-Object { $_.chunkId -eq $c0.chunkId }).Count -ge 1) ("chunkId=" + $c0.chunkId + " title=" + $c0.title)
    $missing = @()
    foreach ($c in $cits) {
        if (@($searchHits | Where-Object { $_.chunkId -eq $c.chunkId }).Count -eq 0) { $missing += $c.chunkId }
    }
    Check '所有 citation 的 chunkId 都能在 /kb/search 命中里找到' ($missing.Count -eq 0) ("missing=" + ($missing -join ','))
}

if ($modelConfigured) {
    $done = SseDataOf $sse.text 'done'
    Check '有命中+真实 Key：以 done 结束且无 error' (($evs -contains 'done') -and -not ($evs -contains 'error')) ("events=" + ($evs -join ','))
    Check 'done 带 tokenIn/tokenOut/latencyMs' ($done -and $null -ne ($done | ConvertFrom-Json).tokenIn -and $null -ne ($done | ConvertFrom-Json).latencyMs) $done
    $detail = CallAi $admin 'GET' ("/conversations/" + $convId)
    $msgs = @($detail.data.messages)
    $asst = @($msgs | Where-Object { $_.role -eq 'assistant' })
    Check '有命中+真实 Key：assistant 消息落 citations' ($asst.Count -ge 1 -and $asst[-1].citations.Length -gt 2 -and $asst[-1].citations.Contains('"index"')) ("citations=" + $asst[-1].citations)
} else {
    $errRaw = SseDataOf $sse.text 'error'
    $err = $null
    if ($errRaw) { $err = $errRaw | ConvertFrom-Json }
    Check '有命中+占位 Key：以 error 结束且无 done' ($sse.ok -and ($evs -contains 'error') -and -not ($evs -contains 'done')) ("events=" + ($evs -join ','))
    Check '有命中+占位 Key：error.code=90001' ($err -and $err.code -eq '90001') $errRaw
    Check '有命中+占位 Key：citation 在 error 之前发出' (@($evs).IndexOf('citation') -lt @($evs).IndexOf('error')) ("events=" + ($evs -join ','))
}

$detail = CallAi $admin 'GET' ("/conversations/" + $convId)
$msgs = @($detail.data.messages)
Check '有命中：会话详情含 user 消息且内容一致' ($detail.status -eq 200 -and $msgs.Count -ge 1 -and $msgs[0].role -eq 'user' -and $msgs[0].content -eq '质量异议期是多久') ("messages=" + $msgs.Count)
$del = CallAi $admin 'DELETE' ("/conversations/" + $convId)
Check '有命中：清理会话 200' ($del.status -eq 200 -and $del.code -eq '0') ("code=" + $del.code)

# ---------------------------------------------------------------- 2. 无命中的 KB_QA
# local-hash 向量下短随机串也可能撞桶；单字符查询桶少、容易与语料不相交。
# 逐个候选探测，选第一个 /kb/search 0 命中的字符作为无命中查询。
$noHitQuery = $null
foreach ($cand in @('§', '÷', '彡', '฿', '¤', '丿')) {
    $probe0 = Search $admin $cand 6
    if ($probe0.status -eq 200 -and @($probe0.data.hits).Count -eq 0) { $noHitQuery = $cand; break }
}
Check '前置：找到无命中查询（/kb/search hits=0）' ($null -ne $noHitQuery) ("query=" + $noHitQuery)
if ($null -eq $noHitQuery) { $noHitQuery = '§' }
$r0 = Search $admin $noHitQuery 6
Check '前置：无命中查询 /kb/search hits 为空' ($r0.status -eq 200 -and @($r0.data.hits).Count -eq 0) ("query=" + $noHitQuery + " hits=" + @($r0.data.hits).Count)

$sse0 = ChatSse $admin ('{"message":"' + $noHitQuery + '","scene":"KB_QA"}')
$evs0 = @(SseEvents $sse0.text)
$meta0Raw = SseDataOf $sse0.text 'meta'
$convId0 = $null
if ($meta0Raw) { $convId0 = ($meta0Raw | ConvertFrom-Json).conversationId }
$delta0Raw = SseDataOf $sse0.text 'delta'
$delta0 = $null
if ($delta0Raw) { $delta0 = $delta0Raw | ConvertFrom-Json }
$done0Raw = SseDataOf $sse0.text 'done'
$done0 = $null
if ($done0Raw) { $done0 = $done0Raw | ConvertFrom-Json }

Check '无命中 KB_QA：事件序列为 meta + delta + done' ($sse0.ok -and $evs0.Count -ge 3 -and $evs0[0] -eq 'meta' -and ($evs0 -contains 'delta') -and ($evs0 -contains 'done')) ("events=" + ($evs0 -join ','))
Check '无命中 KB_QA：不发 citation、不发 error' ((@($evs0) -notcontains 'citation') -and (@($evs0) -notcontains 'error')) ("events=" + ($evs0 -join ','))
Check '无命中 KB_QA：delta 为固定话术「知识库中未找到相关依据。」' ($delta0 -and $delta0.text -eq '知识库中未找到相关依据。') $delta0Raw
Check '无命中 KB_QA：done 带 tokenIn/tokenOut/latencyMs' ($done0 -and $null -ne $done0.tokenIn -and $null -ne $done0.tokenOut -and $null -ne $done0.latencyMs) $done0Raw
Check '无命中 KB_QA：未调用模型 tokenIn=0/tokenOut=0' ($done0 -and $done0.tokenIn -eq 0 -and $done0.tokenOut -eq 0) $done0Raw

$detail0 = CallAi $admin 'GET' ("/conversations/" + $convId0)
$msgs0 = @($detail0.data.messages)
Check '无命中 KB_QA：会话落 user + assistant 两条消息' ($detail0.status -eq 200 -and $msgs0.Count -eq 2) ("messages=" + $msgs0.Count)
if ($msgs0.Count -eq 2) {
    Check '无命中 KB_QA：assistant 内容=固定话术' ($msgs0[1].role -eq 'assistant' -and $msgs0[1].content -eq '知识库中未找到相关依据。') $msgs0[1].content
    Check '无命中 KB_QA：assistant citations=[]' ($msgs0[1].citations -eq '[]') ("citations=" + $msgs0[1].citations)
}
$del0 = CallAi $admin 'DELETE' ("/conversations/" + $convId0)
Check '无命中 KB_QA：清理会话 200' ($del0.status -eq 200 -and $del0.code -eq '0') ("code=" + $del0.code)

# ---------------------------------------------------------------- 3. GENERAL 不走 RAG
$sse1 = ChatSse $admin '{"message":"质量异议期是多久","scene":"GENERAL"}'
$evs1 = @(SseEvents $sse1.text)
Check 'GENERAL 场景：不出现 citation（RAG 只挂 KB_QA）' (@($evs1) -notcontains 'citation') ("events=" + ($evs1 -join ','))
$meta1Raw = SseDataOf $sse1.text 'meta'
if ($meta1Raw) {
    $convId1 = ($meta1Raw | ConvertFrom-Json).conversationId
    [void](CallAi $admin 'DELETE' ("/conversations/" + $convId1))
}

# ---------------------------------------------------------------- 4. 未认证
$unauth = CallAi $null 'POST' '/chat'
Check '未认证 /ai/chat 仍被拒绝' ($unauth.status -eq 401 -or $unauth.code -eq '10002') ("status=" + $unauth.status + " code=" + $unauth.code)

# ---------------------------------------------------------------- 汇总
$total = $script:results.Count
$pass = @($script:results | Where-Object { $_.pass }).Count
Write-Host ''
Write-Host ("B14 结果：" + $pass + "/" + $total + " 通过")
if ($pass -ne $total) {
    $script:results | Where-Object { -not $_.pass } | ForEach-Object { Write-Host ("  FAIL " + $_.case + " — " + $_.detail) }
    exit 1
}
exit 0
