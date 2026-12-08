# =============================================================================
# B10 知识库与 RAG 端到端验收（docs/03 3.10）
#
# 覆盖 7 个端点 + 20 份语料索引 + 检索可见性（软删/过期）+ 权限 + 错误码。
#
# 运行前置：
#   1. docker compose 三容器在跑（MySQL / MinIO / PostgreSQL）
#   2. 应用已启动（mvn -o -B spring-boot:run），:8080 可访问
#   3. ai.embedding.provider = local-hash（默认），无需 API Key
#
# 运行：
#   powershell -NoProfile -ExecutionPolicy Bypass -File .\tools\verify-b10.ps1
# =============================================================================

$ErrorActionPreference = 'Stop'
Add-Type -AssemblyName System.Net.Http
$Base = 'http://localhost:8080'
$CorpusDir = Join-Path $PSScriptRoot 'kb-corpus'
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
        # 注意：局部变量绝不能叫 $json——Parameter 名 $Json 与它大小写不敏感同名，
        # 赋值给 [string] 参数会被强制 ToString，解析结果直接退化成一行文本。
        $parsed = $null
        try {
            $parsed = $body | ConvertFrom-Json
        } catch {
            Write-Host ("  [JSON 解析失败] " + $_.Exception.Message)
            Write-Host ("  [原始响应] " + $body)
        }
        return [pscustomobject]@{ Status = [int]$resp.StatusCode; Body = $body; Json = $parsed }
    } catch {
        $r = $_.Exception.Response
        if (-not $r) { throw }
        # PS 5.1 的 HttpWebResponse 没有 RawContentStream（那是 PS 6+ 的 HttpResponseMessage），
        # 且 GetResponseStream() 常常已被 Invoke-WebRequest 消费为空。
        # ErrorDetails.Message 是 5.1 里唯一稳定能拿到错误响应体的地方。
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
        $json = $null
        try { $json = $body | ConvertFrom-Json } catch { }
        return [pscustomobject]@{ Status = [int]$resp.StatusCode; Body = $body; Json = $json }
    } finally {
        $client.Dispose()
    }
}

function WaitIndexed {
    param([string]$Token, [long]$Id, [int]$TimeoutSeconds = 60)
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

# ------------------------------------------------------------------ 0. 登录与清理
Write-Host "`n== 0. 登录与清理 =="
$admin = Login 'admin'
$mgr = Login 'mgr01'
$buyer = Login 'buyer01'
Check 'admin 登录成功' ($admin.Length -gt 20) 'token 为空'

$existing = Call $admin 'Get' '/api/v1/kb/documents?page=1&size=100'
$oldItems = @($existing.Json.data.items)
foreach ($d in $oldItems) {
    if ($d.status -ne 'DELETED') { Call $admin 'Delete' ("/api/v1/kb/documents/" + $d.id) | Out-Null }
}
Write-Host ("  已软删历史文档 " + $oldItems.Count + " 份")

# ------------------------------------------------------------------ 1. 上传 20 份语料
Write-Host "`n== 1. 上传 20 份语料 =="
$files = Get-ChildItem (Join-Path $CorpusDir '*.txt') | Sort-Object Name
Check '语料文件数为 20' ($files.Count -eq 20) ("实际 " + $files.Count)

$documents = @()
$uploadFails = 0
foreach ($f in $files) {
    $docType = ($f.BaseName -split '-')[0]
    $lines = [IO.File]::ReadAllLines($f.FullName, [Text.Encoding]::UTF8)
    $title = $lines[0] -replace '^标题：', ''
    $supplier = $null
    $category = $null
    if ($docType -eq 'contract' -or $docType -eq 'quote' -or $docType -eq 'cert') { $supplier = 'SUP0001' }
    if ($docType -eq 'cert') { $category = 'MRO' }
    $r = Upload $admin $f.FullName $docType $title $supplier $category $null
    if ($r.Status -ne 200) {
        $uploadFails++
        Write-Host ("  上传失败 " + $f.Name + " -> " + $r.Body)
        continue
    }
    $documents += [pscustomobject]@{
        File    = $f.Name
        Id      = $r.Json.data.id
        Title   = $title
        DocType = $docType
        Status  = $r.Json.data.status
    }
}
Check '20 份语料全部上传成功' ($uploadFails -eq 0) ("失败 " + $uploadFails)
Check '上传后状态为 INDEXING' (@($documents | Where-Object { $_.Status -eq 'INDEXING' }).Count -eq 20) '存在非 INDEXING 文档'

# ------------------------------------------------------------------ 2. 等待索引完成
Write-Host "`n== 2. 等待索引完成 =="
$notReady = @()
foreach ($d in $documents) {
    $status = WaitIndexed $admin $d.Id 90
    if ($status.status -ne 'SUCCESS') {
        $notReady += ($d.File + ':' + $status.status + ':' + $status.errorMsg)
    }
}
Check '20 份文档索引任务全部 SUCCESS' ($notReady.Count -eq 0) ($notReady -join '; ')

$view = Call $admin 'Get' '/api/v1/kb/documents?page=1&size=100'
$items = @($view.Json.data.items)
Check '列表总数 20' ($items.Count -eq 20) ("实际 " + $items.Count)
$noChunks = @($items | Where-Object { $_.chunkCount -le 0 })
Check '每份文档 chunkCount > 0' ($noChunks.Count -eq 0) ("异常 " + $noChunks.Count + " 份")
$notReadyDocs = @($items | Where-Object { $_.status -ne 'READY' })
Check '每份文档状态 READY' ($notReadyDocs.Count -eq 0) ("异常 " + $notReadyDocs.Count + " 份")

$contractDoc = $documents | Where-Object { $_.File -eq 'contract-01.txt' } | Select-Object -First 1
$detail = Call $admin 'Get' ("/api/v1/kb/documents/" + $contractDoc.Id)
Check '详情标题为中文且正确' ($detail.Json.data.title -eq $contractDoc.Title) ("实际 " + $detail.Json.data.title)
Check '详情 docType=contract' ($detail.Json.data.docType -eq 'contract') $detail.Json.data.docType
Check '详情 docVersion=1' ($detail.Json.data.docVersion -eq 1) ("实际 " + $detail.Json.data.docVersion)

$idx = Call $admin 'Get' ("/api/v1/kb/documents/" + $contractDoc.Id + "/index-status")
Check '索引进度 SUCCESS/DONE/100' ($idx.Json.data.status -eq 'SUCCESS' -and $idx.Json.data.stage -eq 'DONE' -and $idx.Json.data.progress -eq 100) $idx.Body

# ------------------------------------------------------------------ 3. 列表过滤
Write-Host "`n== 3. 列表过滤 =="
$contracts = Call $admin 'Get' '/api/v1/kb/documents?docType=contract&page=1&size=50'
$contractItems = @($contracts.Json.data.items)
Check '按 docType=contract 过滤得到 5 份' ($contractItems.Count -eq 5) ("实际 " + $contractItems.Count)
$badType = @($contractItems | Where-Object { $_.docType -ne 'contract' })
Check '过滤结果类型均为 contract' ($badType.Count -eq 0) ("异常 " + $badType.Count)

$isoList = Call $admin 'Get' '/api/v1/kb/documents?keyword=ISO&page=1&size=50'
Check '按关键词 ISO 命中 2 份' (@($isoList.Json.data.items).Count -eq 2) ("实际 " + @($isoList.Json.data.items).Count)

$badTypeList = Call $admin 'Get' '/api/v1/kb/documents?docType=nope'
Check '列表未知 docType -> 10001' ($badTypeList.Status -eq 400 -and $badTypeList.Json.code -eq '10001') $badTypeList.Body

# ------------------------------------------------------------------ 4. 检索
Write-Host "`n== 4. 检索 =="
function Search {
    param([string]$Token, [string]$Query, [int]$TopK, $Filters)
    $payload = @{ query = $Query; topK = $TopK }
    if ($Filters) { $payload['filters'] = $Filters }
    $json = $payload | ConvertTo-Json -Depth 5 -Compress
    return Call $Token 'Post' '/api/v1/kb/search' $json
}

$r1 = Search $admin '质量异议期是多久' 6 $null
$h1 = @($r1.Json.data.hits)
Check '检索「质量异议期」有命中' ($h1.Count -gt 0) ("hits=" + $h1.Count + " body=" + $r1.Body)
if ($h1.Count -gt 0) {
    Write-Host ("     top score=" + $h1[0].score + " doc=" + $h1[0].title)
    # local-hash 向量是按字符 n-gram 哈希的，没有语义理解：制度类文档里同样出现
    # “质量”“异议”字样时，排到合同前面完全正常。这里只断言相关性（命中集合里有
    # 合同类），再用 docType 过滤断言过滤能被正确应用。
    Check '检索「质量异议期」命中含合同类' (@($h1 | Where-Object { $_.docType -eq 'contract' }).Count -gt 0) ("实际 " + (($h1 | ForEach-Object { $_.docType }) -join ','))
    Check '命中带中文标题' ($h1[0].title.Length -gt 0) '标题为空'
    Check '命中 score 在 0..1' ($h1[0].score -ge 0 -and $h1[0].score -le 1) ("score=" + $h1[0].score)
}

$r2 = Search $admin 'M10 螺母 单价' 6 $null
$h2 = @($r2.Json.data.hits)
Check '检索「M10 螺母」有命中' ($h2.Count -gt 0) ("hits=" + $h2.Count)
if ($h2.Count -gt 0) {
    $quoteHit = @($h2 | Where-Object { $_.docType -eq 'quote' })
    Check '检索「M10 螺母」命中报价单' ($quoteHit.Count -gt 0) ("类型 " + ($h2 | ForEach-Object { $_.docType }) -join ',')
}

$r3 = Search $admin '违约金 逾期' 6 @{ docType = @('contract') }
$h3 = @($r3.Json.data.hits)
Check '按 docType=contract 过滤检索有命中' ($h3.Count -gt 0) ("hits=" + $h3.Count)
$leak = @($h3 | Where-Object { $_.docType -ne 'contract' })
Check '过滤后无其他类型混入' ($leak.Count -eq 0) ("混入 " + $leak.Count)

$r4 = Search $admin '索赔 返工' 6 @{ docType = @('case') }
$h4 = @($r4.Json.data.hits)
Check '检索案例库有命中' ($h4.Count -gt 0) ("hits=" + $h4.Count)

$r5 = Search $admin 'ISO14001 环境管理体系' 20 $null
Check '检索响应含 took 字段' ($null -ne $r5.Json.data.took) $r5.Body
Check 'finalTopN 上限 6' (@($r5.Json.data.hits).Count -le 6) ("实际 " + @($r5.Json.data.hits).Count)

$r6 = Search $admin '采购' 1000 $null
Check 'topK=1000 被夹紧且不报错' ($r6.Status -eq 200 -and @($r6.Json.data.hits).Count -le 6) $r6.Body

$r7 = Search $admin '  ' 6 $null
Check '空 query -> 10001' ($r7.Status -eq 400 -and $r7.Json.code -eq '10001') $r7.Body

$r8 = Search $admin '违约金' 6 @{ docType = @('no-such-type') }
Check '检索未知 docType -> 10001' ($r8.Status -eq 400 -and $r8.Json.code -eq '10001') $r8.Body

$r9 = Call $null 'Post' '/api/v1/kb/search' '{"query":"违约金","topK":6}'
Check '未认证检索 -> 401/10002' ($r9.Status -eq 401 -and $r9.Json.code -eq '10002') $r9.Body

# ------------------------------------------------------------------ 5. 有效期过滤（EXPIRED）
Write-Host "`n== 5. 有效期过滤 =="
$tmpPath = Join-Path $env:TEMP ('kb-expired-' + [Guid]::NewGuid().ToString('N') + '.txt')
$tmpBody = "标题：过期制度测试`n第一条 本文件用于验证有效期过滤，关键词为 廉洁从业 与 举报邮箱。`n第二条 该文件的有效期已过，检索时不应被召回。"
[IO.File]::WriteAllText($tmpPath, $tmpBody, (New-Object Text.UTF8Encoding($false)))
$expired = Upload $admin $tmpPath 'policy' '过期制度测试' $null $null '2025-01-01'
Check '上传已过期文档成功' ($expired.Status -eq 200) $expired.Body
$expiredId = $expired.Json.data.id
$expiredStatus = WaitIndexed $admin $expiredId 60
Check '过期文档索引仍成功' ($expiredStatus.status -eq 'SUCCESS') $expiredStatus.status

$rExp = Search $admin '廉洁从业 举报邮箱' 20 $null
$expHits = @($rExp.Json.data.hits)
$containsExpired = @($expHits | Where-Object { $_.documentId -eq $expiredId }).Count
Check '已过期文档不出现在检索结果' ($containsExpired -eq 0) ("命中过期文档 " + $containsExpired + " 条")
Remove-Item $tmpPath -Force -ErrorAction SilentlyContinue

# ------------------------------------------------------------------ 6. 软删
Write-Host "`n== 6. 软删 =="
$listBefore = Call $admin 'Get' '/api/v1/kb/documents?page=1&size=100'
$listBeforeDelete = @($listBefore.Json.data.items).Count
Write-Host ("  软删前可见文档 " + $listBeforeDelete + " 份")
$delTarget = $documents | Where-Object { $_.File -eq 'cert-02.txt' } | Select-Object -First 1
$delResp = Call $admin 'Delete' ("/api/v1/kb/documents/" + $delTarget.Id)
Check '软删返回 200' ($delResp.Status -eq 200) $delResp.Body

$afterDelete = Call $admin 'Get' ("/api/v1/kb/documents/" + $delTarget.Id)
Check '软删后状态为 DELETED' ($afterDelete.Json.data.status -eq 'DELETED') $afterDelete.Json.data.status
Check '软删后 chunkCount 归零' ($afterDelete.Json.data.chunkCount -eq 0) ("实际 " + $afterDelete.Json.data.chunkCount)

$listAfter = Call $admin 'Get' '/api/v1/kb/documents?page=1&size=100'
Check '列表默认不含已删除文档' (@($listAfter.Json.data.items).Count -eq $listBeforeDelete - 1) ("实际 " + @($listAfter.Json.data.items).Count + " 期望 " + ($listBeforeDelete - 1))
Check '列表无 DELETED 状态项' (@($listAfter.Json.data.items | Where-Object { $_.status -eq 'DELETED' }).Count -eq 0) '出现了 DELETED 项'

$rDel = Search $admin 'ISO14001 环境管理体系认证' 20 $null
$delHits = @($rDel.Json.data.hits)
Check '软删文档不再被召回' (@($delHits | Where-Object { $_.documentId -eq $delTarget.Id }).Count -eq 0) '仍被召回'

# 软删是终态且没有"恢复"接口，但同一份原文件可以重新入库（旧记录是 DELETED，
# 不会命中去重）。这一步同时验证了"软删后能重新上传"，也让脚本收尾时环境回到
# 20 份可见文档——否则下游的评测/演示会因为少一份证书而误判。
$restoreResp = Upload $admin (Join-Path $CorpusDir 'cert-02.txt') 'cert' 'ISO14001 环境管理体系认证证书' $null $null $null
Check '软删后重新上传 -> 200' ($restoreResp.Status -eq 200) $restoreResp.Body
$restoreId = $restoreResp.Json.data.id
Check '重新上传生成新文档而非复活旧记录' ($restoreId -ne $delTarget.Id) ("旧 " + $delTarget.Id + " 新 " + $restoreId)
$restored = WaitIndexed $admin $restoreId 60
Check '重新上传的文档索引成功' ($restored.status -eq 'SUCCESS') $restored.status

# ------------------------------------------------------------------ 7. 权限
Write-Host "`n== 7. 权限 =="
$buyerUpload = Upload $buyer (Join-Path $CorpusDir 'policy-01.txt') 'policy' '买家上传' $null $null $null
Check 'BUYER 上传 -> 403/10003' ($buyerUpload.Status -eq 403 -and $buyerUpload.Json.code -eq '10003') $buyerUpload.Body

$mgrRebuild = Call $mgr 'Post' '/api/v1/kb/rebuild' ''
Check 'BUYER_MANAGER 重建 -> 403/10003' ($mgrRebuild.Status -eq 403 -and $mgrRebuild.Json.code -eq '10003') $mgrRebuild.Body

$mgrDelete = Call $mgr 'Delete' ("/api/v1/kb/documents/" + $delTarget.Id)
Check 'BUYER_MANAGER 可删除 -> 200' ($mgrDelete.Status -eq 200) $mgrDelete.Body

$noAuth = Call $null 'Get' '/api/v1/kb/documents'
Check '未认证列表 -> 401/10002' ($noAuth.Status -eq 401 -and $noAuth.Json.code -eq '10002') $noAuth.Body

$notFound = Call $admin 'Get' '/api/v1/kb/documents/999999'
Check '文档不存在 -> 404/10004' ($notFound.Status -eq 404 -and $notFound.Json.code -eq '10004') $notFound.Body

# ------------------------------------------------------------------ 8. 错误码
Write-Host "`n== 8. 上传校验 =="
$badTypeUpload = Upload $admin (Join-Path $CorpusDir 'policy-01.txt') 'unknown-type' '类型错误' $null $null $null
Check '未知 docType -> 400/10001' ($badTypeUpload.Status -eq 400 -and $badTypeUpload.Json.code -eq '10001') $badTypeUpload.Body

$exePath = Join-Path $env:TEMP 'kb-bad.exe'
[IO.File]::WriteAllBytes($exePath, [byte[]](1, 2, 3, 4))
$badExt = Upload $admin $exePath 'policy' '可执行文件' $null $null $null
Check '不支持格式 -> 400/80003' ($badExt.Status -eq 400 -and $badExt.Json.code -eq '80003') $badExt.Body
Remove-Item $exePath -Force -ErrorAction SilentlyContinue

$badValid = Upload $admin (Join-Path $CorpusDir 'policy-01.txt') 'policy' '日期错误' $null $null '2027/12/31'
Check '非法有效期 -> 400/10001' ($badValid.Status -eq 400 -and $badValid.Json.code -eq '10001') $badValid.Body

# ------------------------------------------------------------------ 9. 全量重建
Write-Host "`n== 9. 全量重建 =="
# 先取一次"当前可见文档数"，再重建——排队数就是重建那一刻的 READY 文档数。
# 不能写死 20：第 6 段软删一份又重传一份，每跑一遍脚本都会多留一份 cert-02
# （开发库可接受；生产不会反复重放验收脚本）。
$listBeforeRebuild = Call $admin 'Get' '/api/v1/kb/documents?page=1&size=100'
$rebuild = Call $admin 'Post' '/api/v1/kb/rebuild' ''
Check 'ADMIN 重建返回 200' ($rebuild.Status -eq 200) $rebuild.Body
Check '重建返回 accepted=true' ($rebuild.Json.data.accepted -eq $true) $rebuild.Body
$expectedQueued = $listBeforeRebuild.Json.data.total
Check '重建排队文档数等于重建前可见文档数' ($rebuild.Json.data.documents -eq $expectedQueued) ("实际 " + $rebuild.Json.data.documents + " 期望 " + $expectedQueued)
Check '重建前切片数 > 0' ($rebuild.Json.data.chunksBefore -gt 0) ("实际 " + $rebuild.Json.data.chunksBefore)

$readyAgain = 0
foreach ($d in $documents) {
    if ($d.File -eq 'cert-02.txt') { continue }
    $st = WaitIndexed $admin $d.Id 90
    if ($st.status -eq 'SUCCESS') { $readyAgain++ }
}
Check '重建后 19 份文档重新索引成功' ($readyAgain -eq 19) ("成功 " + $readyAgain)

$rAfter = Search $admin '质量异议期是多久' 6 $null
Check '重建后检索仍有命中' (@($rAfter.Json.data.hits).Count -gt 0) ("hits=" + @($rAfter.Json.data.hits).Count)

# ------------------------------------------------------------------ 汇总
$pass = @($script:results | Where-Object { $_.Pass }).Count
$fail = @($script:results | Where-Object { -not $_.Pass }).Count
Write-Host ""
Write-Host ("==== B10 验收结果: total=" + $script:results.Count + " pass=" + $pass + " fail=" + $fail + " ====")
if ($fail -gt 0) {
    foreach ($r in @($script:results | Where-Object { -not $_.Pass })) {
        Write-Host ("  FAIL " + $r.Name + " -> " + $r.Detail)
    }
    exit 1
}
exit 0
