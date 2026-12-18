# B3 PR 模块端到端验证
# 运行方式（必须，二选一）：
#   1) powershell -NoProfile -ExecutionPolicy Bypass -File .\tools\verify-b3.ps1
#   2) 若被"未数字签名"拦截，先复制成 .ps1.bak 再用 -File 运行
# 注意：本文件必须保存为 UTF-8 with BOM，否则 Windows PowerShell 5.1 会按 GBK 读取，
#       脚本里的中文断言（'李明'、'同意采购'）会变成乱码而假失败。
# 前置：应用已在 8080 启动，数据库已执行 seed（用户/物料/权限）。
$ErrorActionPreference = 'Stop'
$base = 'http://localhost:8080/api/v1'

function Login([string]$u) {
    $b = '{"username":"' + $u + '","password":"Passw0rd!"}'
    $r = Invoke-RestMethod -Uri "$base/auth/login" -Method Post -Body ([Text.Encoding]::UTF8.GetBytes($b)) -ContentType 'application/json'
    return $r.data.token
}

# 统一按 UTF-8 解码响应体：Invoke-WebRequest 的 .Content 在服务端未声明 charset 时
# 会退回 ISO-8859-1，中文全变乱码。
function DecodeBody($resp) {
    $bytes = $resp.RawContentStream.ToArray()
    return [Text.Encoding]::UTF8.GetString($bytes)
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
        return @{ status = [int]$resp.StatusCode; code = $obj.code; data = $obj.data }
    } catch {
        $code = [int]$_.Exception.Response.StatusCode
        $body = $null
        $stream = $_.Exception.Response.GetResponseStream()
        if ($stream) {
            $reader = New-Object System.IO.StreamReader($stream)
            $body = $reader.ReadToEnd()
        }
        if (-not $body) { $body = $_.ErrorDetails.Message }
        $bc = $null
        $data = $null
        if ($body) { try { $o = $body | ConvertFrom-Json; $bc = $o.code; $data = $o.data } catch {} }
        return @{ status = $code; code = $bc; data = $data; body = $body }
    }
}

$results = New-Object System.Collections.ArrayList
function Check([string]$name, [bool]$pass, [string]$detail) {
    [void]$results.Add([pscustomobject]@{ case = $name; pass = $pass; detail = $detail })
}

$admin = Login 'admin'
$mgr = Login 'mgr01'
$buyer = Login 'buyer01'

# 取两个可用物料
$r = Call $buyer 'Get' '/mdm/items?page=1&size=5&enabled=true' ''
$item1 = $r.data.items[0].code
$item2 = $r.data.items[1].code

# ---------------------------------------------------------------- 创建
$createJson = '{"deptCode":"D04","expectDate":"2026-12-31","remark":"B3 冒烟：产线换型备料","source":"MANUAL","lines":[{"itemCode":"' + $item1 + '","qty":"200","estPrice":"0.0850","remark":"电容"},{"itemCode":"' + $item2 + '","qty":"500","estPrice":"0.0120","remark":"电阻"}]}'
$r = Call $buyer 'Post' '/pr/requisitions' $createJson
$prId = $r.data.id
$prNo = $r.data.no
Check 'POST /pr/requisitions create' ($r.status -eq 200 -and $r.data.status -eq 'DRAFT' -and $r.data.lines.Count -eq 2) "status=$($r.status) code=$($r.code) no=$prNo"
Check 'create: no format PR+yyyyMM+4' ($prNo -match '^PR\d{10}$') "no=$prNo"
Check 'create: line amount = qty*price' ($r.data.lines[0].amount -eq '17.0000' -and $r.data.lines[1].amount -eq '6.0000') "l1=$($r.data.lines[0].amount) l2=$($r.data.lines[1].amount)"
Check 'create: total = sum(lines)' ($r.data.totalAmount -eq '23.0000') "total=$($r.data.totalAmount)"
Check 'create: requesterId = buyer01' ($r.data.requesterId -eq 3) "requesterId=$($r.data.requesterId)"
Check 'create: unit snapshot from MDM' ($r.data.lines[0].unit -eq 'PCS') "unit=$($r.data.lines[0].unit)"

# ---------------------------------------------------------------- 详情与列表
$r = Call $buyer 'Get' "/pr/requisitions/$prId" ''
Check 'GET /pr/requisitions/{id}' ($r.status -eq 200 -and $r.data.requesterName -eq '李明' -and $r.data.lines.Count -eq 2) "name=$($r.data.requesterName) lines=$(@($r.data.lines).Count)"
Check 'detail: line_no continuous' ($r.data.lines[0].lineNo -eq 1 -and $r.data.lines[1].lineNo -eq 2) "no1=$($r.data.lines[0].lineNo) no2=$($r.data.lines[1].lineNo)"

$r = Call $buyer 'Get' "/pr/requisitions?status=DRAFT&keyword=$prNo&page=1&size=10" ''
Check 'GET list filter status+keyword' ($r.status -eq 200 -and $r.data.total -ge 1 -and $r.data.items[0].requesterName -eq '李明') "total=$($r.data.total)"

$r = Call $buyer 'Get' '/pr/requisitions?status=SUBMITTED&page=1&size=5' ''
Check 'GET list by status' ($r.status -eq 200) "total=$($r.data.total)"

$r = Call $buyer 'Get' '/pr/requisitions?page=1&size=1000' ''
Check 'GET size>100 clamped' ($r.status -eq 200 -and $r.data.size -eq 100) "size=$($r.data.size)"

# ---------------------------------------------------------------- 编辑（全量替换）
$updateJson = '{"deptCode":"D04","expectDate":"2027-01-15","remark":"B3 冒烟：改期","lines":[{"itemCode":"' + $item1 + '","qty":"100","estPrice":"0.0900"}]}'
$r = Call $buyer 'Put' "/pr/requisitions/$prId" $updateJson
Check 'PUT /pr/requisitions replace lines' ($r.status -eq 200 -and $r.data.lines.Count -eq 1 -and $r.data.lines[0].lineNo -eq 1) "status=$($r.status) lines=$(@($r.data.lines).Count)"
Check 'PUT recompute amount/total' ($r.data.lines[0].amount -eq '9.0000' -and $r.data.totalAmount -eq '9.0000') "amount=$($r.data.lines[0].amount) total=$($r.data.totalAmount)"
Check 'PUT updates expectDate' ($r.data.expectDate -eq '2027-01-15') "expect=$($r.data.expectDate)"
$vAfterUpdate = $r.data.version
Check 'PUT bumps version' ($vAfterUpdate -gt 0) "version=$vAfterUpdate"

# ---------------------------------------------------------------- 提交
$r = Call $buyer 'Post' "/pr/requisitions/$prId/submit" ''
Check 'POST submit DRAFT->SUBMITTED' ($r.status -eq 200 -and $r.data.status -eq 'SUBMITTED') "status=$($r.data.status)"

# ---------------------------------------------------------------- 状态机冲突
$r = Call $buyer 'Put' "/pr/requisitions/$prId" $updateJson
Check 'PUT non-draft -> 30001/409' ($r.status -eq 409 -and $r.code -eq '30001') "status=$($r.status) code=$($r.code)"
Check 'status conflict returns currentStatus' ($r.data.currentStatus -eq 'SUBMITTED') "currentStatus=$($r.data.currentStatus)"

$r = Call $buyer 'Post' "/pr/requisitions/$prId/submit" ''
Check 'submit twice -> 30001' ($r.code -eq '30001') "code=$($r.code)"

$r = Call $buyer 'Post' "/pr/requisitions/$prId/approve" '{"decision":"APPROVE"}'
Check 'BUYER approve -> 403' ($r.status -eq 403 -and $r.code -eq '10003') "status=$($r.status) code=$($r.code)"

# 非法 decision 必须在 SUBMITTED 状态下测，否则先被状态机拦成 30001
$badDecisionJson = '{"decision":"MAYBE"}'
$r = Call $mgr 'Post' "/pr/requisitions/$prId/approve" $badDecisionJson
Check 'approve unknown decision -> 10001' ($r.code -eq '10001') "code=$($r.code)"

# ---------------------------------------------------------------- 审批
$r = Call $mgr 'Post' "/pr/requisitions/$prId/approve" '{"decision":"REJECT"}'
Check 'REJECT without comment -> 30004' ($r.status -eq 400 -and $r.code -eq '30004') "status=$($r.status) code=$($r.code)"

$approveJson = '{"decision":"APPROVE","comment":"同意采购"}'
$r = Call $mgr 'Post' "/pr/requisitions/$prId/approve" $approveJson
Check 'POST approve -> APPROVED' ($r.status -eq 200 -and $r.data.status -eq 'APPROVED') "status=$($r.data.status) code=$($r.code)"
# 用 .Contains 而不是 -like：-like 里 [APPROVE] 是字符类，永远匹配不上字面量方括号
Check 'approve comment appended to remark' ($r.data.remark.Contains('[APPROVE] 同意采购')) "remark=$($r.data.remark)"

$r = Call $mgr 'Post' "/pr/requisitions/$prId/approve" '{"decision":"APPROVE"}'
Check 'approve twice -> 30001' ($r.code -eq '30001') "code=$($r.code)"

# ---------------------------------------------------------------- 驳回路径
$draft2 = '{"deptCode":"D02","lines":[{"itemCode":"' + $item1 + '","qty":"10","estPrice":"1.0000"}]}'
$r = Call $buyer 'Post' '/pr/requisitions' $draft2
$prId2 = $r.data.id
Check 'create without expectDate/remark' ($r.status -eq 200 -and $r.data.deptCode -eq 'D02') "dept=$($r.data.deptCode)"

Call $buyer 'Post' "/pr/requisitions/$prId2/submit" '' | Out-Null
$r = Call $mgr 'Post' "/pr/requisitions/$prId2/approve" '{"decision":"REJECT","comment":"预算不足"}'
Check 'REJECT -> REJECTED' ($r.status -eq 200 -and $r.data.status -eq 'REJECTED') "status=$($r.data.status)"

$r = Call $buyer 'Post' "/pr/requisitions/$prId2/cancel" ''
Check 'cancel REJECTED -> 30001' ($r.code -eq '30001') "code=$($r.code)"

# ---------------------------------------------------------------- 取消
# 注意：拼接必须整体加括号。PowerShell 参数模式下 `+` 是独立 token，
# `Call ... 'a' + $x + 'b'` 只把 'a' 当第 4 个实参，body 会被截断成半个 JSON。
$cancelBody = '{"lines":[{"itemCode":"' + $item1 + '","qty":"5","estPrice":"2.0000"}]}'
$r = Call $buyer 'Post' '/pr/requisitions' $cancelBody
$prId3 = $r.data.id
$r = Call $buyer 'Post' "/pr/requisitions/$prId3/cancel" ''
Check 'cancel DRAFT -> CANCELLED' ($r.status -eq 200 -and $r.data.status -eq 'CANCELLED') "status=$($r.data.status) code=$($r.code)"

# ---------------------------------------------------------------- 入参校验
$r = Call $buyer 'Post' '/pr/requisitions' '{"lines":[]}'
Check 'empty lines -> 10001/30002' ($r.code -eq '10001' -or $r.code -eq '30002') "code=$($r.code)"

$r = Call $buyer 'Post' '/pr/requisitions' '{"lines":[{"itemCode":"NOT-EXIST-999","qty":"1","estPrice":"1"}]}'
Check 'unknown item -> 30003' ($r.status -eq 400 -and $r.code -eq '30003') "status=$($r.status) code=$($r.code)"

$qtyZero = '{"lines":[{"itemCode":"' + $item1 + '","qty":"0","estPrice":"1"}]}'
$r = Call $buyer 'Post' '/pr/requisitions' $qtyZero
Check 'qty=0 -> 10001' ($r.code -eq '10001') "code=$($r.code) body=$($r.body)"

$qtyNeg = '{"lines":[{"itemCode":"' + $item1 + '","qty":"-5","estPrice":"1"}]}'
$r = Call $buyer 'Post' '/pr/requisitions' $qtyNeg
Check 'qty<0 -> 10001' ($r.code -eq '10001') "code=$($r.code) body=$($r.body)"

$r = Call $buyer 'Get' '/pr/requisitions/999999' ''
Check 'GET missing -> 10004/404' ($r.status -eq 404 -and $r.code -eq '10004') "status=$($r.status) code=$($r.code)"

$r = Call '' 'Get' '/pr/requisitions?page=1&size=5' ''
Check 'GET without token -> 401' ($r.status -eq 401) "status=$($r.status)"

# ---------------------------------------------------------------- 幂等
$key = [guid]::NewGuid().ToString()
$idemJson = '{"lines":[{"itemCode":"' + $item1 + '","qty":"7","estPrice":"3.0000"}]}'
$idemHeaders = @{ 'Authorization' = "Bearer $buyer"; 'Idempotency-Key' = $key }
$b1 = Invoke-WebRequest -Uri "$base/pr/requisitions" -Method Post -Headers $idemHeaders -Body ([Text.Encoding]::UTF8.GetBytes($idemJson)) -ContentType 'application/json'
$no1 = (DecodeBody $b1 | ConvertFrom-Json).data.no
$b2 = Invoke-WebRequest -Uri "$base/pr/requisitions" -Method Post -Headers $idemHeaders -Body ([Text.Encoding]::UTF8.GetBytes($idemJson)) -ContentType 'application/json'
$no2 = (DecodeBody $b2 | ConvertFrom-Json).data.no
Check 'idempotent replay returns same PR' ($no1 -eq $no2) "$no1 vs $no2"

$otherJson = '{"lines":[{"itemCode":"' + $item1 + '","qty":"8","estPrice":"3.0000"}]}'
$r = Call $buyer 'Post' '/pr/requisitions' $otherJson
$r2 = Call $buyer 'Post' '/pr/requisitions' $otherJson
# 不带幂等键的两次请求应生成两张不同单据
Check 'no idempotency-key -> distinct PRs' ($r.data.no -ne $r2.data.no) "$($r.data.no) vs $($r2.data.no)"

$results | ForEach-Object { "{0} | {1} | {2}" -f $(if($_.pass){'PASS'}else{'FAIL'}), $_.case, $_.detail }
"---"
"total={0} pass={1} fail={2}" -f $results.Count, (@($results | Where-Object { $_.pass }).Count), (@($results | Where-Object { -not $_.pass }).Count)
