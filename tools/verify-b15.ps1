# B15a 报价单 OCR 识别（T5.1）端到端验证
# 运行方式（必须）：powershell -NoProfile -ExecutionPolicy Bypass -File .\tools\verify-b15.ps1
# 说明：
#   1) 本文件必须 UTF-8 with BOM，否则 PS 5.1 按 GBK 读中文导致断言假失败。
#   2) 本机 Key 是 sk-placeholder，modelConfigured=false，成功识别路径由
#      QuoteOcrServiceTest 用 Mock ChatClient 覆盖；这里验证端到端：
#      文件校验、闸门顺序、无 Key 的 80005、鉴权/角色、RFQ 不存在 10004。
#   3) OCR 端点 docs/03 3.6：POST /api/v1/sourcing/rfqs/{id}/quotes/ocr，multipart 字段 file，
#      支持 PDF/JPG/PNG ≤10MB；整单失败返回 80005/422，提示手工录入。
$ErrorActionPreference = 'Stop'
Add-Type -AssemblyName System.Net.Http
$base = 'http://localhost:8080/api/v1'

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

# OCR 上传：multipart/form-data，字段名 file。File 为空时只带一个占位字段，用于验证"未传文件"。
function UploadOcr([string]$tok, [long]$rfqId, [string]$path, [string]$fileName, [string]$contentType, [switch]$NoFile) {
    $client = New-Object System.Net.Http.HttpClient
    if ($tok) {
        $client.DefaultRequestHeaders.Authorization =
            (New-Object System.Net.Http.Headers.AuthenticationHeaderValue('Bearer', $tok))
    }
    $form = New-Object System.Net.Http.MultipartFormDataContent
    try {
        if ($NoFile) {
            $form.Add((New-Object System.Net.Http.StringContent('x')), 'other')
        } else {
            $bytes = [IO.File]::ReadAllBytes($path)
            $fileContent = New-Object -TypeName System.Net.Http.ByteArrayContent -ArgumentList @(, $bytes)
            $fileContent.Headers.ContentType = [System.Net.Http.Headers.MediaTypeHeaderValue]::Parse($contentType)
            $form.Add($fileContent, 'file', $fileName)
        }
        $resp = $client.PostAsync(($base + '/sourcing/rfqs/' + $rfqId + '/quotes/ocr'), $form).Result
        $body = $resp.Content.ReadAsStringAsync().Result
        $json = $null
        try { $json = $body | ConvertFrom-Json } catch { }
        return [pscustomobject]@{ Status = [int]$resp.StatusCode; Body = $body; Json = $json }
    } finally {
        $client.Dispose()
    }
}

$admin = Login 'admin'
$mgr = Login 'mgr01'
$buyer = Login 'buyer01'
$wh = Login 'wh01'

# ---------------------------------------------------------------- 准备：一张 APPROVED 的 PR → 一张 RFQ
$r = Call $buyer 'Get' '/mdm/items?page=1&size=1&enabled=true' ''
if ($r.status -ne 200 -or @($r.data.items).Count -lt 1) { throw "准备物料失败: $($r.message)" }
$item = $r.data.items[0].code

$prSpec = '{"deptCode":"D04","expectDate":"2027-01-15","remark":"B15a OCR 验证","source":"MANUAL","lines":[{"itemCode":"' + $item + '","qty":"100","estPrice":"0.0810"}]}'
$r = Call $buyer 'Post' '/pr/requisitions' $prSpec
if ($r.status -ne 200) { throw "准备 PR 失败: status=$($r.status) code=$($r.code) message=$($r.message)" }
$prId = $r.data.id
[void](Call $buyer 'Post' "/pr/requisitions/$prId/submit" '')
$r = Call $mgr 'Post' "/pr/requisitions/$prId/approve" '{"decision":"APPROVE","comment":"同意询价"}'
if ($r.status -ne 200) { throw "准备 PR 审批失败: status=$($r.status) code=$($r.code)" }
$rfqJson = '{"prId":' + $prId + ',"supplierCodes":["SUP0001"],"deadline":"2027-12-31T18:00:00+08:00"}'
$r = Call $buyer 'Post' '/sourcing/rfqs' $rfqJson
if ($r.status -ne 200) { throw "准备 RFQ 失败: status=$($r.status) code=$($r.code) message=$($r.message)" }
$rfqId = $r.data.id
Check '准备：新建 RFQ 成功' ($rfqId -gt 0) "rfqId=$rfqId"

# ---------------------------------------------------------------- 临时文件
$tmpDir = Join-Path $env:TEMP ('pm-b15a-' + [guid]::NewGuid().ToString('N'))
New-Item -ItemType Directory -Path $tmpDir -Force | Out-Null
$pngPath = Join-Path $tmpDir 'quote.png'
$txtPath = Join-Path $tmpDir 'quote.txt'
$emptyPath = Join-Path $tmpDir 'empty.png'
$pdfPath = Join-Path $tmpDir 'quote.pdf'
$bigPath = Join-Path $tmpDir 'big.png'
try {
    # PNG 文件头 + 少量字节（服务端按扩展名校验后直接交模型，不在这里解码图片）
    [IO.File]::WriteAllBytes($pngPath, [byte[]](137, 80, 78, 71, 13, 10, 26, 10, 0, 0, 0, 13))
    [IO.File]::WriteAllBytes($txtPath, [Text.Encoding]::UTF8.GetBytes('hello'))
    [IO.File]::WriteAllBytes($emptyPath, [byte[]]@())
    [IO.File]::WriteAllBytes($pdfPath, [Text.Encoding]::ASCII.GetBytes('%PDF-1.4 mock'))
    $bigBytes = New-Object byte[] (10 * 1024 * 1024 + 1024)
    [IO.File]::WriteAllBytes($bigPath, $bigBytes)

    # ------------------------------------------------------------ 校验与闸门顺序
    $r = UploadOcr $buyer $rfqId $null $null $null -NoFile
    Check '未传 file -> 400/10001' ($r.Status -eq 400 -and $r.Json.code -eq '10001') "status=$($r.Status) code=$($r.Json.code)"
    Check '未传 file：message 提示上传' ($r.Json.message.Contains('请上传报价单文件')) "message=$($r.Json.message)"

    $r = UploadOcr $buyer $rfqId $txtPath 'quote.txt' 'text/plain'
    Check '扩展名不支持 -> 400/80003' ($r.Status -eq 400 -and $r.Json.code -eq '80003') "status=$($r.Status) code=$($r.Json.code)"
    Check '扩展名不支持：message 说明白名单' ($r.Json.message.Contains('PDF/JPG/PNG')) "message=$($r.Json.message)"

    $r = UploadOcr $buyer $rfqId $emptyPath 'empty.png' 'image/png'
    Check '空文件 -> 422/80005' ($r.Status -eq 422 -and $r.Json.code -eq '80005') "status=$($r.Status) code=$($r.Json.code)"
    Check '空文件：message 提示手工录入' ($r.Json.message.Contains('手工录入')) "message=$($r.Json.message)"

    $r = UploadOcr $buyer $rfqId $bigPath 'big.png' 'image/png'
    Check '超 10MB -> 413/80004' ($r.Status -eq 413 -and $r.Json.code -eq '80004') "status=$($r.Status) code=$($r.Json.code)"
    Check '超 10MB：message 说明大小超限' ($r.Json.message.Contains('文件超过大小限制')) "message=$($r.Json.message)"

    $r = UploadOcr $buyer 99999999 $pngPath 'quote.png' 'image/png'
    Check 'RFQ 不存在 -> 404/10004' ($r.Status -eq 404 -and $r.Json.code -eq '10004') "status=$($r.Status) code=$($r.Json.code)"

    $r = UploadOcr $buyer $rfqId $pngPath 'quote.png' 'image/png'
    Check '无模型 Key -> 422/80005' ($r.Status -eq 422 -and $r.Json.code -eq '80005') "status=$($r.Status) code=$($r.Json.code)"
    Check '无模型 Key：message 说明尚未配置并提示手工录入' ($r.Json.message.Contains('尚未配置模型 API Key') -and $r.Json.message.Contains('手工录入')) "message=$($r.Json.message)"

    $r = UploadOcr $buyer $rfqId $pdfPath 'quote.pdf' 'application/pdf'
    Check 'PDF 无 Key -> 422/80005（不落到文档解析）' ($r.Status -eq 422 -and $r.Json.code -eq '80005' -and -not ($r.Json.code -eq '80001')) "status=$($r.Status) code=$($r.Json.code)"

    # ------------------------------------------------------------ 权限
    $r = UploadOcr $null $rfqId $pngPath 'quote.png' 'image/png'
    Check '未带 token -> 401/10002' ($r.Status -eq 401 -and $r.Json.code -eq '10002') "status=$($r.Status) code=$($r.Json.code)"

    $r = UploadOcr $wh $rfqId $pngPath 'quote.png' 'image/png'
    Check '仓管上传 -> 403/10003' ($r.Status -eq 403 -and $r.Json.code -eq '10003') "status=$($r.Status) code=$($r.Json.code)"

    $r = UploadOcr $mgr $rfqId $pngPath 'quote.png' 'image/png'
    Check '经理上传（放行到无 Key 分支）-> 422/80005' ($r.Status -eq 422 -and $r.Json.code -eq '80005') "status=$($r.Status) code=$($r.Json.code)"

    $r = UploadOcr $admin $rfqId $pngPath 'quote.png' 'image/png'
    Check '管理员上传（放行到无 Key 分支）-> 422/80005' ($r.Status -eq 422 -and $r.Json.code -eq '80005') "status=$($r.Status) code=$($r.Json.code)"
} finally {
    Remove-Item -Recurse -Force $tmpDir -ErrorAction SilentlyContinue
}

# ---------------------------------------------------------------- 汇总
$fail = @($results | Where-Object { -not $_.pass })
Write-Host ''
Write-Host ("B15a 端到端：{0} 通过 / {1} 用例" -f ($results.Count - $fail.Count), $results.Count)
if ($fail.Count -gt 0) {
    Write-Host '失败用例：'
    $fail | ForEach-Object { Write-Host ("  - {0}   {1}" -f $_.case, $_.detail) }
    exit 1
}
