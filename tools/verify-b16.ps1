# =============================================================================
# B16b 混合检索端到端验收（docs/08 T4.3）
#
# 覆盖：向量 + 全文 + 编号 ILIKE 三路召回经 RRF 融合后，通过 POST /kb/search 暴露；
# 文档元数据过滤（docType / supplierCode / categoryCode）、finalTopN 截断、topK 夹紧、
# 错误码与权限、软删后编号不再可见。
#
# 运行前置：
#   1. docker compose 三容器在跑（MySQL / MinIO / PostgreSQL）
#   2. 应用已启动（mvn -o -B spring-boot:run），:8080 可访问
#   3. ai.embedding.provider = local-hash（默认），无需 API Key
#
# 运行：
#   powershell -NoProfile -ExecutionPolicy Bypass -File .\tools\verify-b16.ps1
# =============================================================================

$ErrorActionPreference = 'Stop'
Add-Type -AssemblyName System.Net.Http
$Base = 'http://localhost:8080'
$script:results = @()
$script:created = @()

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
        try { $parsed = $body | ConvertFrom-Json } catch {
            Write-Host ("  [JSON 解析失败] " + $_.Exception.Message)
            Write-Host ("  [原始响应] " + $body)
        }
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

function Upload {
    param(
        [string]$Token,
        [string]$Path,
        [string]$DocType,
        [string]$Title,
        [string]$SupplierCode,
        [string]$CategoryCode,
        [string]$ValidTo
    )
    $client = New-Object System.Net.Http.HttpClient
    $client.DefaultRequestHeaders.Authorization =
        (New-Object System.Net.Http.Headers.AuthenticationHeaderValue('Bearer', $Token))
    $form = New-Object System.Net.Http.MultipartFormDataContent
    $bytes = [IO.File]::ReadAllBytes($Path)
    $fileContent = New-Object -TypeName System.Net.Http.ByteArrayContent -ArgumentList @(, $bytes)
    $fileContent.Headers.ContentType =
        [System.Net.Http.Headers.MediaTypeHeaderValue]::Parse('text/plain; charset=utf-8')
    $form.Add($fileContent, 'file', [IO.Path]::GetFileName($Path))
    $form.Add((New-Object System.Net.Http.StringContent($DocType)), 'docType')
    if ($Title) { $form.Add((New-Object System.Net.Http.StringContent($Title, [Text.Encoding]::UTF8)), 'title') }
    if ($SupplierCode) { $form.Add((New-Object System.Net.Http.StringContent($SupplierCode)), 'supplierCode') }
    if ($CategoryCode) { $form.Add((New-Object System.Net.Http.StringContent($CategoryCode)), 'categoryCode') }
    if ($ValidTo) { $form.Add((New-Object System.Net.Http.StringContent($ValidTo)), 'validTo') }
    try {
        $resp = $client.PostAsync(($Base + '/api/v1/kb/documents'), $form).Result
        $body = $resp.Content.ReadAsStringAsync().Result
        $parsed = $null
        try { $parsed = $body | ConvertFrom-Json } catch { }
        return [pscustomobject]@{ Status = [int]$resp.StatusCode; Body = $body; Json = $parsed }
    } finally {
        $client.Dispose()
    }
}

function WaitIndexed {
    param([string]$Token, [long]$Id, [int]$TimeoutSeconds = 90)
    $deadline = (Get-Date).AddSeconds($TimeoutSeconds)
    $last = $null
    while ((Get-Date) -lt $deadline) {
        $r = Call $Token 'Get' ("/api/v1/kb/documents/" + $Id + "/index-status")
        $last = $r.Json.data
        if ($last.status -eq 'SUCCESS' -or $last.status -eq 'FAILED') { return $last }
        Start-Sleep -Milliseconds 400
    }
    return $last
}

function Search {
    param([string]$Token, [string]$Query, [int]$TopK, $Filters)
    $payload = @{ query = $Query }
    if ($null -ne $TopK) { $payload['topK'] = $TopK }
    if ($Filters) { $payload['filters'] = $Filters }
    $json = $payload | ConvertTo-Json -Depth 5 -Compress
    return Call $Token 'Post' '/api/v1/kb/search' $json
}

function Hits {
    param($Resp)
    if ($null -eq $Resp.Json -or $null -eq $Resp.Json.data) { return @() }
    return @($Resp.Json.data.hits)
}

# ------------------------------------------------------------------ 0. 登录与临时文件
Write-Host "`n== 0. 登录与准备临时文档 =="
$admin = Login 'admin'
$buyer = Login 'buyer01'
Check 'admin 登录成功' ($admin.Length -gt 20) 'token 为空'

$tmpDir = Join-Path $env:TEMP ("pm-b16-" + [guid]::NewGuid().ToString('N'))
New-Item -ItemType Directory -Path $tmpDir | Out-Null
$utf8NoBom = New-Object Text.UTF8Encoding($false)

$fileA = Join-Path $tmpDir 'contract.txt'
$textA = @(
    '标题：混合检索测试合同'
    '合同编号：HT-TEST-20261222'
    '第一条 卖方逾期交货的，每逾期一日按逾期部分货款的千分之三向买方支付违约金。'
    '第二条 质量异议期为到货验收合格之日起七个工作日。'
) -join "`n"
[IO.File]::WriteAllText($fileA, $textA, $utf8NoBom)

$fileB = Join-Path $tmpDir 'policy.txt'
$textB = @(
    '标题：混合检索测试廉洁制度'
    '制度编号：ZHI-TEST-20261222'
    '第一条 采购人员应坚持廉洁从业，禁止收受供应商礼品、礼金。'
) -join "`n"
[IO.File]::WriteAllText($fileB, $textB, $utf8NoBom)

$fileC = Join-Path $tmpDir 'cert.txt'
$textC = @(
    '标题：混合检索测试认证证书'
    '证书编号：CERT-TEST-20261222'
    '认证范围：采购流程质量管理体系。'
) -join "`n"
[IO.File]::WriteAllText($fileC, $textC, $utf8NoBom)

# ------------------------------------------------------------------ 1. 上传并等待索引
Write-Host "`n== 1. 上传 3 份测试文档 =="
$rA = Upload $admin $fileA 'contract' '混合检索测试合同' 'SUP0001' 'MRO' $null
$rB = Upload $admin $fileB 'policy' '混合检索测试廉洁制度' 'SUP0002' 'CAP' $null
$rC = Upload $admin $fileC 'cert' '混合检索测试认证证书' 'SUP0003' 'MRO' $null
Check '合同文档上传成功' ($rA.Status -eq 200 -and $rA.Json.code -eq '0') $rA.Body
Check '制度文档上传成功' ($rB.Status -eq 200 -and $rB.Json.code -eq '0') $rB.Body
Check '证书文档上传成功' ($rC.Status -eq 200 -and $rC.Json.code -eq '0') $rC.Body
if ($rA.Status -eq 200) { $docA = [long]$rA.Json.data.id; $script:created += $docA }
if ($rB.Status -eq 200) { $docB = [long]$rB.Json.data.id; $script:created += $docB }
if ($rC.Status -eq 200) { $docC = [long]$rC.Json.data.id; $script:created += $docC }
Check '三份文档 id 非空且互不相同' ($docA -gt 0 -and $docB -gt 0 -and $docC -gt 0 -and $docA -ne $docB -and $docB -ne $docC -and $docA -ne $docC) "$docA,$docB,$docC"

$sA = WaitIndexed $admin $docA 90
$sB = WaitIndexed $admin $docB 90
$sC = WaitIndexed $admin $docC 90
Check '合同文档索引 SUCCESS' ($sA.status -eq 'SUCCESS') $sA.errorMsg
Check '制度文档索引 SUCCESS' ($sB.status -eq 'SUCCESS') $sB.errorMsg
Check '证书文档索引 SUCCESS' ($sC.status -eq 'SUCCESS') $sC.errorMsg

# ------------------------------------------------------------------ 2. 编号召回（identifier ILIKE）
Write-Host "`n== 2. 编号类查询 =="
$qA = Search $admin 'HT-TEST-20261222' 20 $null
$hA = Hits $qA
Check '编号 HT-TEST-20261222 命中合同文档' (@($hA | Where-Object { $_.documentId -eq $docA }).Count -gt 0) ("hits=" + $hA.Count + " body=" + $qA.Body)
Check '编号查询首位为合同文档' ($hA.Count -gt 0 -and $hA[0].documentId -eq $docA) ("first=" + $(if ($hA.Count -gt 0) { $hA[0].documentId } else { 'none' }))
if ($hA.Count -gt 0) {
    Check '命中 score 为 RRF 融合分（0 < score < 0.1）' ($hA[0].score -gt 0 -and $hA[0].score -lt 0.1) ("score=" + $hA[0].score)
    Check '命中回填了文档标题' ($hA[0].title -eq '混合检索测试合同') ("title=" + $hA[0].title)
}

$qB = Search $admin 'ZHI-TEST-20261222' 20 $null
$hB = Hits $qB
Check '编号 ZHI-TEST-20261222 首位为制度文档' ($hB.Count -gt 0 -and $hB[0].documentId -eq $docB) ("hits=" + $hB.Count)

$qC = Search $admin 'CERT-TEST-20261222' 20 $null
$hC = Hits $qC
Check '编号 CERT-TEST-20261222 首位为证书文档' ($hC.Count -gt 0 -and $hC[0].documentId -eq $docC) ("hits=" + $hC.Count)

$qMulti = Search $admin 'HT-TEST-20261222 ZHI-TEST-20261222 CERT-TEST-20261222' 20 $null
$hMulti = Hits $qMulti
$docIds = @($hMulti | ForEach-Object { $_.documentId })
Check '多编号查询同时召回三份文档' ($docIds -contains $docA -and $docIds -contains $docB -and $docIds -contains $docC) ("docIds=" + ($docIds -join ','))
Check '多编号查询结果不重复' (@($docIds | Sort-Object -Unique).Count -eq $docIds.Count) ("docIds=" + ($docIds -join ','))

# ------------------------------------------------------------------ 3. 全文 / 向量文本召回
Write-Host "`n== 3. 文本查询 =="
$qText = Search $admin '质量异议期是多久' 20 $null
$hText = Hits $qText
Check '中文文本查询有命中且包含合同文档' (@($hText | Where-Object { $_.documentId -eq $docA }).Count -gt 0) ("hits=" + $hText.Count + " body=" + $qText.Body)

$qFull = Search $admin '廉洁从业' 20 $null
$hFull = Hits $qFull
Check '中文文本「廉洁从业」命中制度文档' (@($hFull | Where-Object { $_.documentId -eq $docB }).Count -gt 0) ("hits=" + $hFull.Count + " body=" + $qFull.Body)

# ------------------------------------------------------------------ 4. 元数据过滤
Write-Host "`n== 4. 过滤条件透传到三路召回 =="
$rFilterType = Search $admin 'ZHI-TEST-20261222' 20 @{ docType = @('policy') }
$hFilterType = Hits $rFilterType
$badTypes = @($hFilterType | Where-Object { $_.docType -ne 'policy' })
Check 'docType=policy 过滤后含制度文档' (@($hFilterType | Where-Object { $_.documentId -eq $docB }).Count -gt 0) ("hits=" + $hFilterType.Count + " body=" + $rFilterType.Body)
Check 'docType=policy 过滤后无其他类型' ($badTypes.Count -eq 0) ("bad=" + $badTypes.Count)

$rFilterContract = Search $admin 'ZHI-TEST-20261222' 20 @{ docType = @('contract') }
$hFilterContract = Hits $rFilterContract
Check 'docType=contract 过滤后不出现制度文档' (@($hFilterContract | Where-Object { $_.documentId -eq $docB }).Count -eq 0) ("hits=" + $hFilterContract.Count + " body=" + $rFilterContract.Body)

$rSupplierOk = Search $admin 'ZHI-TEST-20261222' 20 @{ supplierCode = 'SUP0002' }
$hSupplierOk = Hits $rSupplierOk
Check 'supplierCode=SUP0002 仍能召回制度文档' (@($hSupplierOk | Where-Object { $_.documentId -eq $docB }).Count -gt 0) ("hits=" + $hSupplierOk.Count + " body=" + $rSupplierOk.Body)
Check 'supplierCode=SUP0002 结果均来自该供应商' (@($hSupplierOk | Where-Object { $_.supplierCode -ne 'SUP0002' }).Count -eq 0) ("bad=" + @($hSupplierOk | Where-Object { $_.supplierCode -ne 'SUP0002' }).Count)

$rSupplierBad = Search $admin 'HT-TEST-20261222' 20 @{ supplierCode = 'SUP0002' }
$hSupplierBad = Hits $rSupplierBad
Check 'supplierCode 不同时合同文档不可见' (@($hSupplierBad | Where-Object { $_.documentId -eq $docA }).Count -eq 0) ("hits=" + $hSupplierBad.Count + " body=" + $rSupplierBad.Body)

$rCategoryOk = Search $admin 'CERT-TEST-20261222' 20 @{ categoryCode = 'MRO' }
$hCategoryOk = Hits $rCategoryOk
Check 'categoryCode=MRO 仍能召回证书文档' (@($hCategoryOk | Where-Object { $_.documentId -eq $docC }).Count -gt 0) ("hits=" + $hCategoryOk.Count + " body=" + $rCategoryOk.Body)

$rCategoryBad = Search $admin 'HT-TEST-20261222' 20 @{ categoryCode = 'CAP' }
$hCategoryBad = Hits $rCategoryBad
Check 'categoryCode 不同时合同文档不可见' (@($hCategoryBad | Where-Object { $_.documentId -eq $docA }).Count -eq 0) ("hits=" + $hCategoryBad.Count + " body=" + $rCategoryBad.Body)

# ------------------------------------------------------------------ 5. 截断、夹紧与错误码
Write-Host "`n== 5. finalTopN / topK / 错误码 / 权限 =="
$rTop = Search $admin '20261222 采购 测试' 1000 $null
$hTop = Hits $rTop
Check 'topK=1000 被夹紧后请求仍成功' ($rTop.Status -eq 200 -and $rTop.Json.code -eq '0') $rTop.Body
Check '结果条数不超过 finalTopN=6' ($hTop.Count -le 6) ("hits=" + $hTop.Count)

$rBlank = Search $admin '   ' 6 $null
Check '空查询 -> 400/10001' ($rBlank.Status -eq 400 -and $rBlank.Json.code -eq '10001') $rBlank.Body

$rBadType = Search $admin '违约金' 6 @{ docType = @('no-such-type') }
Check '未知 docType -> 400/10001' ($rBadType.Status -eq 400 -and $rBadType.Json.code -eq '10001') $rBadType.Body

$rAnon = Search $null '违约金' 6 $null
Check '未带 token -> 401/10002' ($rAnon.Status -eq 401 -and $rAnon.Json.code -eq '10002') $rAnon.Body

$rBuyer = Search $buyer 'HT-TEST-20261222' 20 $null
Check 'BUYER 角色可检索' ($rBuyer.Status -eq 200 -and (Hits $rBuyer).Count -gt 0) $rBuyer.Body

# ------------------------------------------------------------------ 6. 软删后编号不可见 + 清理
Write-Host "`n== 6. 软删与清理 =="
for ($i = 0; $i -lt $script:created.Count; $i++) {
    $id = $script:created[$i]
    $del = Call $admin 'Delete' ("/api/v1/kb/documents/" + $id)
    Check ("文档 " + $id + " 软删成功") ($del.Status -eq 200 -and $del.Json.code -eq '0') $del.Body
}
$rAfterDelete = Search $admin 'HT-TEST-20261222' 20 $null
$hAfterDelete = Hits $rAfterDelete
Check '软删后编号查询不再出现已删文档' (@($hAfterDelete | Where-Object { $_.documentId -eq $docA }).Count -eq 0) ("hits=" + $hAfterDelete.Count)
Remove-Item -Recurse -Force $tmpDir -ErrorAction SilentlyContinue

# ------------------------------------------------------------------ 汇总
$pass = @($script:results | Where-Object { $_.Pass }).Count
$fail = @($script:results | Where-Object { -not $_.Pass }).Count
Write-Host ("`n===== B16b 混合检索验收: total=" + $script:results.Count + " pass=" + $pass + " fail=" + $fail + " =====")
if ($fail -gt 0) {
    $script:results | Where-Object { -not $_.Pass } | ForEach-Object { Write-Host ("  FAIL " + $_.Name + " -> " + $_.Detail) }
    exit 1
}
