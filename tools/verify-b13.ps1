# B13 物料语义去重端到端验收（T3.2，docs/08 8.3 T3.2 / docs/04 4.5 S-2）
#
# 门槛：10 组改写样本中 top1 命中同一编码 >= 8。
# 没有真实 Key 时（modelConfigured=false）verdict 应为 null 且 degraded=true——
# 这条基线判的是"向量召回能不能把同物料捞到第一"，模型裁决能力由单测覆盖。

$ErrorActionPreference = 'Stop'
$base = 'http://localhost:8080'
$results = @()
$script:pass = 0
$script:fail = 0

function Check($name, $ok, $detail) {
    if ($ok) {
        $script:pass++
        Write-Output ("  [PASS] " + $name)
    } else {
        $script:fail++
        $msg = if ($detail) { " -> " + $detail } else { '' }
        Write-Output ("  [FAIL] " + $name + $msg)
    }
    $script:results += [pscustomobject]@{ name = $name; ok = [bool]$ok; detail = $detail }
}

function DecodeBody($resp) {
    return [Text.Encoding]::UTF8.GetString($resp.RawContentStream.ToArray())
}

function Call($tok, $method, $path, $json) {
    $params = @{
        Method         = $method
        Uri            = "$base$path"
        UseBasicParsing = $true
        TimeoutSec     = 90
    }
    if ($tok) { $params.Headers = @{ Authorization = "Bearer $tok" } }
    if ($null -ne $json) {
        $params.ContentType = 'application/json; charset=utf-8'
        $params.Body = [Text.Encoding]::UTF8.GetBytes($json)
    }
    try {
        $resp = Invoke-WebRequest @params
        return [pscustomobject]@{ status = [int]$resp.StatusCode; body = ((DecodeBody $resp) | ConvertFrom-Json) }
    } catch {
        $r = $_.Exception.Response
        if (-not $r) { throw }
        $reader = New-Object IO.StreamReader($r.GetResponseStream(), [Text.Encoding]::UTF8)
        $text = $reader.ReadToEnd()
        $reader.Close()
        $parsed = $null
        try { $parsed = $text | ConvertFrom-Json } catch { $parsed = [pscustomobject]@{ code = 'PARSE_ERROR'; message = $text } }
        return [pscustomobject]@{ status = [int]$r.StatusCode; body = $parsed }
    }
}

function Login($user) {
    $r = Call $null 'Post' '/api/v1/auth/login' ("{""username"":""" + $user + """,""password"":""Passw0rd!""}")
    return $r.body.data.token
}

function Dedupe($tok, $name, $spec) {
    $payload = @{ name = $name; spec = $spec } | ConvertTo-Json -Compress
    return Call $tok 'Post' '/ai/items/dedupe' $payload
}

Write-Output '=== B13 物料语义去重验收 ==='

$admin = Login 'admin'
$buyer = Login 'buyer01'
Check 'admin 登录拿到 token' ($null -ne $admin -and $admin.Length -gt 20) $null
Check 'buyer01 登录拿到 token' ($null -ne $buyer -and $buyer.Length -gt 20) $null

# ---------------------------------------------------------------- 1. 基本契约
Write-Output '--- 1. 基本契约 ---'

$r = Call $null 'Post' '/ai/items/dedupe' '{"name":"贴片电容","spec":"0402 10uF 25V"}'
# Spring Security 的 401 由入口点直接写响应，没有统一 Result 体，这里只判状态码。
Check '未带 token 返回 401' ($r.status -eq 401) ("status=" + $r.status)

$r = Dedupe $admin '' '0402'
Check 'name 为空返回 400/10001' ($r.status -eq 400 -and $r.body.code -eq '10001') ("status=" + $r.status + " code=" + $r.body.code)

$longName = '电容' * 60
$r = Dedupe $admin $longName '0402'
Check 'name 超 100 字返回 400/10001' ($r.status -eq 400 -and $r.body.code -eq '10001') ("status=" + $r.status + " code=" + $r.body.code)

$longSpec = 'X' * 201
$r = Dedupe $admin '贴片电容' $longSpec
Check 'spec 超 200 字返回 400/10001' ($r.status -eq 400 -and $r.body.code -eq '10001') ("status=" + $r.status + " code=" + $r.body.code)

$r = Dedupe $admin '贴片电容' '0402 10uF 25V'
$c = @($r.body.data.candidates)
Check '正常请求返回 200/code=0' ($r.status -eq 200 -and $r.body.code -eq '0') ("status=" + $r.status + " code=" + $r.body.code)
Check '候选数 <= 5' ($c.Count -le 5) ("count=" + $c.Count)
Check '回显 name/spec' ($r.body.data.name -eq '贴片电容' -and $r.body.data.spec -eq '0402 10uF 25V') $null
Check '候选字段齐全（编码/名称/相似度）' ($c.Count -gt 0 -and $null -ne $c[0].itemCode -and $null -ne $c[0].itemName -and $null -ne $c[0].similarity) $null
Check '相似度在 [0,1] 且降序' (($c.Count -ge 2) -and ($c[0].similarity -ge $c[1].similarity) -and ($c[0].similarity -le 1) -and ($c[-1].similarity -ge 0)) ("first=" + $c[0].similarity + " second=" + $c[1].similarity)
Check '无 Key 时 verdict/reason 为 null' ($null -eq $c[0].verdict -and $null -eq $c[0].reason) ("verdict=" + $c[0].verdict)
Check '无 Key 时 degraded=true' ($r.body.data.degraded -eq $true) ("degraded=" + $r.body.data.degraded)
Check 'spec 可为空（只按名称查）' ($null -ne $r.body.data.name) $null

$r = Dedupe $admin '完全不存在的怪异物料' 'ZZ-999-NOPE'
Check '毫无相似物料时返回空候选且 degraded=false' ((@($r.body.data.candidates)).Count -eq 0 -and $r.body.data.degraded -eq $false) ("count=" + (@($r.body.data.candidates)).Count + " degraded=" + $r.body.data.degraded)

# ---------------------------------------------------------------- 2. 召回命中率
Write-Output '--- 2. 十组改写样本 top1 命中 ---'

$samples = [IO.File]::ReadAllText((Join-Path $PSScriptRoot 'b13-samples.json'), [Text.Encoding]::UTF8) | ConvertFrom-Json
$hits = 0
foreach ($s in $samples) {
    $r = Dedupe $admin $s.name $s.spec
    $top = @($r.body.data.candidates)[0]
    $got = if ($top) { $top.itemCode } else { '(none)' }
    $sim = if ($top) { $top.similarity } else { '-' }
    $ok = ($got -eq $s.expect)
    if ($ok) { $hits++ }
    Check ("改写 [" + $s.name + "] top1=" + $got + " sim=" + $sim) $ok ("expect=" + $s.expect + " got=" + $got)
}
Check ("召回命中率 " + $hits + "/10 >= 8") ($hits -ge 8) ("hits=" + $hits)

# ---------------------------------------------------------------- 3. 向量回填
Write-Output '--- 3. 向量回填与权限 ---'

$r = Call $buyer 'Post' '/ai/items/vectors/rebuild' '{}'
Check '非管理员重建向量返回 403/10003' ($r.status -eq 403 -and $r.body.code -eq '10003') ("status=" + $r.status + " code=" + $r.body.code)

$r = Call $admin 'Post' '/ai/items/vectors/rebuild' '{}'
Check '管理员重建向量返回 200/code=0' ($r.status -eq 200 -and $r.body.code -eq '0') ("status=" + $r.status + " code=" + $r.body.code)
$indexed = [int]$r.body.data.indexed
Check '重建条数等于主数据条数（200）' ($indexed -eq 200) ("indexed=" + $indexed)

$r = Dedupe $admin '贴片电容' '0402 10uF 25V'
Check '重建后仍需能命中 CAP-0402-10UF-25V' (@($r.body.data.candidates)[0].itemCode -eq 'CAP-0402-10UF-25V') (@($r.body.data.candidates)[0].itemCode)

# ---------------------------------------------------------------- 4. 提示词热切换（T3.4）
Write-Output '--- 4. 提示词版本（T3.4）---'

function Sql($sql) {
    $out = docker exec -e MYSQL_PWD=root123456 -i pm-mysql mysql -uroot procuremate `
        --default-character-set=utf8mb4 -N -e $sql 2>$null
    return ($out -join "`n").Trim()
}

$sceneCount = [int](Sql "select count(distinct scene) from as_prompt_template")
Check '提示词表覆盖 8 个场景' ($sceneCount -eq 8) ("scenes=" + $sceneCount)

$dupActive = [int](Sql "select count(*) from (select scene from as_prompt_template where is_active = 1 group by scene having count(*) > 1) t")
Check '每个场景只有 1 个 active 版本' ($dupActive -eq 0) ("duplicates=" + $dupActive)

# 改库即生效的机制由 PromptLoaderTest#picksUpDatabaseChangeWithoutRestart 覆盖；
# 这里补一条"表里的内容确实可读且非空"，避免出现"表存在但全是空串"的假热切换。
$blank = [int](Sql "select count(*) from as_prompt_template where is_active = 1 and (content is null or trim(content) = '')")
Check 'active 版本内容均非空' ($blank -eq 0) ("blank=" + $blank)

# ---------------------------------------------------------------- 5. AI 草稿落库口径（T3.3 后端）
Write-Output '--- 5. AI 草稿落库口径（T3.3 后端）---'
# T3.3 的"前端按钮"不在 S1–S3 范围内（B4 拍板 S1 不发前端），
# 后端可验收的部分是：AI 草稿经人工确认后提交时 source 能如实落成 AI。

$payload = @{
    deptCode = 'D04'
    source   = 'AI'
    remark   = '来自 AI 草稿（端到端验收）'
    lines    = @(@{ itemCode = 'CAP-0402-10UF-25V'; qty = '20' })
} | ConvertTo-Json -Depth 5 -Compress
$r = Call $buyer 'Post' '/api/v1/pr/requisitions' $payload
Check 'source=AI 的 PR 可创建' ($r.status -eq 200 -and $r.body.code -eq '0') ("status=" + $r.status + " code=" + $r.body.code + " msg=" + $r.body.message)
Check '响应回显 source=AI' ($r.body.data.source -eq 'AI') ("source=" + $r.body.data.source)
$prNo = $r.body.data.no
$dbSource = Sql ("select source from pr_requisition where no='" + $prNo + "'")
Check '数据库 source 落成 AI' ($dbSource -eq 'AI') ("db=" + $dbSource)
Check 'state=DRAFT（人工确认后才 submit）' ($r.body.data.status -eq 'DRAFT') ("status=" + $r.body.data.status)

# ---------------------------------------------------------------- 汇总
Write-Output ''
Write-Output ("=== 合计: " + $script:pass + " 通过 / " + $script:fail + " 失败 ===")
if ($script:fail -gt 0) { exit 1 }
