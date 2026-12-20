# B4 询价比价模块端到端验证
# 运行方式（必须，二选一）：
#   1) powershell -NoProfile -ExecutionPolicy Bypass -File .\tools\verify-b4.ps1
#   2) 若被"未数字签名"拦截，先复制成 .ps1.bak 再用 -File 运行
# 注意：
#   1) 本文件必须保存为 UTF-8 with BOM，否则 Windows PowerShell 5.1 按 GBK 读取，中文断言全部假失败。
#   2) 断言里比较中文用 .Contains()，不要用 -like：-like 会把 [xxx] 当字符类。
#   3) 单元素数组会被 ConvertFrom-Json 拆成对象，数量断言一律用 @() 包一层。
#   4) 传给 Call 的 JSON 如果是拼出来的，必须用 () 括起来。PS 在"参数模式"下会把
#      'a' + $b + 'c' 解析成 3 个参数，函数只收到第一个字面量，后端报 JSON 解析失败（500）。
# 前置：应用已在 8080 启动；数据库已 seed；docker 容器 pm-mysql 可执行（仅用于"停用供应商"与
#       "报价过期"两个边界用例，脚本结束会自动还原供应商状态）。
$ErrorActionPreference = 'Stop'
$base = 'http://localhost:8080/api/v1'

function Login([string]$u) {
    $b = '{"username":"' + $u + '","password":"Passw0rd!"}'
    $r = Invoke-RestMethod -Uri "$base/auth/login" -Method Post -Body ([Text.Encoding]::UTF8.GetBytes($b)) -ContentType 'application/json'
    return $r.data.token
}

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
        $bc = $null
        $msg = $null
        $data = $null
        if ($body) { try { $o = $body | ConvertFrom-Json; $bc = $o.code; $msg = $o.message; $data = $o.data } catch {} }
        return @{ status = $code; code = $bc; message = $msg; data = $data }
    }
}

function Sql([string]$sql) {
    # 口令必须用 docker exec -e MYSQL_PWD=... 传进去：docker exec 不转发宿主环境变量，
    # 只在宿主 $env:MYSQL_PWD 里设是无效的（mysql 会报 using password: NO）。
    # 用 MYSQL_PWD 而不是 -p 还能顺带消掉 "Using a password on the command line" 警告，
    # 避免它写 stderr 后被 $ErrorActionPreference='Stop' 当成 NativeCommandError 中断脚本。
    $prev = $ErrorActionPreference
    $ErrorActionPreference = 'Continue'
    docker exec -e MYSQL_PWD=root123456 -i pm-mysql mysql -uroot procuremate -e "$sql" 2>&1 | Out-Null
    $ErrorActionPreference = $prev
}

$results = New-Object System.Collections.ArrayList
function Check([string]$name, [bool]$pass, [string]$detail) {
    [void]$results.Add([pscustomobject]@{ case = $name; pass = $pass; detail = $detail })
    $flag = if ($pass) { 'PASS' } else { 'FAIL' }
    Write-Host ("[{0}] {1}  {2}" -f $flag, $name, $detail)
}

$admin = Login 'admin'
$mgr = Login 'mgr01'
$buyer = Login 'buyer01'

function NewApprovedPr() {
    $r = Call $buyer 'Post' '/pr/requisitions' $spec
    $id = $r.data.id
    [void](Call $buyer 'Post' "/pr/requisitions/$id/submit" '')
    [void](Call $mgr 'Post' "/pr/requisitions/$id/approve" '{"decision":"APPROVE","comment":"同意询价"}')
    return $id
}

function RfqJson([int]$prId, [string]$codes) {
    return ('{"prId":' + $prId + ',"supplierCodes":' + $codes + ',"deadline":"2026-12-12T18:00:00+08:00"}')
}

# ---------------------------------------------------------------- 准备：物料 + 一张 DRAFT 的 PR + 一张 APPROVED 的 PR
$r = Call $buyer 'Get' '/mdm/items?page=1&size=3&enabled=true' ''
$item1 = $r.data.items[0].code
$item2 = $r.data.items[1].code
$item3 = $r.data.items[2].code

$spec = '{"deptCode":"D04","expectDate":"2026-12-31","remark":"B4 冒烟：询价备料","source":"MANUAL","lines":[{"itemCode":"' + $item1 + '","qty":"200","estPrice":"0.0850"},{"itemCode":"' + $item2 + '","qty":"500","estPrice":"0.0120"}]}'
$r = Call $buyer 'Post' '/pr/requisitions' $spec
$draftPrId = $r.data.id
$approvedPrId = NewApprovedPr
$r = Call $buyer 'Get' "/pr/requisitions/$approvedPrId" ''
Check '准备：PR 审批通过' ($r.status -eq 200 -and $r.data.status -eq 'APPROVED') "status=$($r.data.status)"

# 供应商池：SUP0001/SUP0002 受邀并报价，SUP0003 不受邀（用其测 40002）
$invite = '["SUP0001","SUP0002"]'

# ---------------------------------------------------------------- 建单边界
$r = Call $buyer 'Post' '/sourcing/rfqs' (RfqJson $draftPrId $invite)
Check '建单：PR 非 APPROVED -> 30001/409' ($r.status -eq 409 -and $r.code -eq '30001') "status=$($r.status) code=$($r.code)"
Check '建单：409 带回 currentStatus' ($r.data.currentStatus -eq 'DRAFT') "currentStatus=$($r.data.currentStatus)"
Check '建单：409 message 说明当前状态' ($r.message.Contains('只有已审批的申请单')) "message=$($r.message)"

$r = Call $buyer 'Post' '/sourcing/rfqs' ('{"prId":' + $approvedPrId + ',"supplierCodes":["SUP9999"]}')
Check '建单：未知供应商 -> 10004/404' ($r.status -eq 404 -and $r.code -eq '10004') "status=$($r.status) code=$($r.code)"

# 先把基线拉平：历史上失败的运行可能把 SUP0003 留在停用态
Sql "update mdm_supplier set is_enabled=1 where code='SUP0003'"
Sql "update mdm_supplier set is_enabled=0 where code='SUP0003'"
try {
    $r = Call $buyer 'Post' '/sourcing/rfqs' (RfqJson $approvedPrId '["SUP0003"]')
    Check '建单：停用供应商 -> 50002/409' ($r.status -eq 409 -and $r.code -eq '50002') "status=$($r.status) code=$($r.code)"
    Check '建单：50002 message 带供应商编码' ($r.message.Contains('SUP0003')) "message=$($r.message)"
} finally {
    Sql "update mdm_supplier set is_enabled=1 where code='SUP0003'"
}

$r = Call $buyer 'Post' '/sourcing/rfqs' (RfqJson $approvedPrId $invite)
$rfqId = $r.data.id
$rfqNo = $r.data.no
Check 'POST /sourcing/rfqs -> 200/DRAFT' ($r.status -eq 200 -and $r.data.status -eq 'DRAFT') "status=$($r.status) code=$($r.code) no=$rfqNo"
Check '建单：no 格式 RFQ+yyyyMM+4' ($rfqNo -match '^RFQ\d{10}$') "no=$rfqNo"
Check '建单：行来自 PR（2 行，qty 快照）' (@($r.data.lines).Count -eq 2 -and $r.data.lines[0].qty -eq '200.0000') "lines=$(@($r.data.lines).Count) q1=$($r.data.lines[0].qty)"
Check '建单：报价行带 itemCode/unit 快照' ($r.data.lines[0].itemCode -eq $item1 -and $r.data.lines[0].unit -ne $null) "item=$($r.data.lines[0].itemCode) unit=$($r.data.lines[0].unit)"
Check '建单：受邀供应商 2 家' (@($r.data.supplierCodes).Count -eq 2) "codes=$($r.data.supplierCodes -join ',')"
Check '建单：deadline 转 +08 本地时间' ($r.data.deadline -like '2026-12-12T18:00:00*') "deadline=$($r.data.deadline)"

$r = Call $buyer 'Get' "/pr/requisitions/$approvedPrId" ''
Check '建单后 PR -> SOURCING' ($r.data.status -eq 'SOURCING') "prStatus=$($r.data.status)"

# ---------------------------------------------------------------- 详情
$r = Call $buyer 'Get' "/sourcing/rfqs/$rfqId" ''
Check 'GET /sourcing/rfqs/{id}' ($r.status -eq 200 -and $r.data.prNo -ne $null -and $r.data.createdBy -eq 'buyer01') "prNo=$($r.data.prNo) by=$($r.data.createdBy)"
Check '详情：初始无报价无定标' (@($r.data.quotes).Count -eq 0 -and @($r.data.awards).Count -eq 0) "quotes=$(@($r.data.quotes).Count) awards=$(@($r.data.awards).Count)"

# ---------------------------------------------------------------- 报价边界
$r = Call $buyer 'Post' "/sourcing/rfqs/$rfqId/quotes" ('{"supplierCode":"SUP0003","lines":[{"itemCode":"' + $item1 + '","unitPrice":"0.0800","qty":"200"}]}')
Check '报价：未受邀 -> 40002/400' ($r.status -eq 400 -and $r.code -eq '40002') "status=$($r.status) code=$($r.code)"
Check '报价：40002 message 带供应商编码' ($r.message.Contains('SUP0003')) "message=$($r.message)"

$r = Call $buyer 'Post' "/sourcing/rfqs/$rfqId/quotes" ('{"supplierCode":"SUP0001","validUntil":"2026-12-01","lines":[{"itemCode":"' + $item1 + '","unitPrice":"0.0800","qty":"200"}]}')
Check '报价：有效期已过 -> 40001/409' ($r.status -eq 409 -and $r.code -eq '40001') "status=$($r.status) code=$($r.code)"

$r = Call $buyer 'Post' "/sourcing/rfqs/$rfqId/quotes" ('{"supplierCode":"SUP0001","validUntil":"2026-12-31","lines":[{"itemCode":"' + $item3 + '","unitPrice":"0.1000","qty":"1"}]}')
Check '报价：物料不在询价范围 -> 40004/400' ($r.status -eq 400 -and $r.code -eq '40004') "status=$($r.status) code=$($r.code)"

$r = Call $buyer 'Post' "/sourcing/rfqs/$rfqId/quotes" ('{"supplierCode":"SUP0001","validUntil":"2026-12-31","lines":[{"itemCode":"' + $item1 + '","unitPrice":"0.0800","qty":"200"},{"itemCode":"' + $item1 + '","unitPrice":"0.0900","qty":"200"}]}')
Check '报价：同一物料重复 -> 10001/400' ($r.status -eq 400 -and $r.code -eq '10001') "status=$($r.status) code=$($r.code)"

$r = Call $buyer 'Post' "/sourcing/rfqs/$rfqId/quotes" ('{"supplierCode":"SUP0001","lines":[{"itemCode":"' + $item1 + '","unitPrice":"-1","qty":"0"}]}')
Check '报价：负数单价/零数量 -> 10001/400' ($r.status -eq 400 -and $r.code -eq '10001') "status=$($r.status) code=$($r.code)"

$r = Call $buyer 'Post' '/sourcing/rfqs/999999/quotes' '{"supplierCode":"SUP0001","lines":[{"itemCode":"X","unitPrice":"1","qty":"1"}]}'
Check '报价：RFQ 不存在 -> 10004/404' ($r.status -eq 404 -and $r.code -eq '10004') "status=$($r.status) code=$($r.code)"

# ---------------------------------------------------------------- 报价成功
$q1 = '{"supplierCode":"SUP0001","validUntil":"2026-12-31","leadTimeDays":5,"lines":[{"itemCode":"' + $item1 + '","unitPrice":"0.0810","qty":"200"},{"itemCode":"' + $item2 + '","unitPrice":"0.0120","qty":"500"}]}'
$r = Call $buyer 'Post' "/sourcing/rfqs/$rfqId/quotes" $q1
Check '报价 SUP0001 -> 200' ($r.status -eq 200) "status=$($r.status) code=$($r.code)"
Check '报价：RFQ DRAFT -> QUOTING' ($r.data.status -eq 'QUOTING') "rfqStatus=$($r.data.status)"
$quote1 = @($r.data.quotes) | Where-Object { $_.supplierCode -eq 'SUP0001' } | Select-Object -First 1
Check '报价：总额 = 200*0.0810+500*0.0120' ($quote1.totalAmount -eq '22.2000') "total=$($quote1.totalAmount)"
Check '报价：行金额 = 单价*数量' ($quote1.lines[0].amount -eq '16.2000' -and $quote1.lines[1].amount -eq '6.0000') "a1=$($quote1.lines[0].amount) a2=$($quote1.lines[1].amount)"
Check '报价：来源 MANUAL、状态 SUBMITTED' ($quote1.source -eq 'MANUAL' -and $quote1.status -eq 'SUBMITTED') "source=$($quote1.source) status=$($quote1.status)"

$q2 = '{"supplierCode":"SUP0002","validUntil":"2026-12-31","leadTimeDays":9,"lines":[{"itemCode":"' + $item1 + '","unitPrice":"0.0780","qty":"200"},{"itemCode":"' + $item2 + '","unitPrice":"0.0125","qty":"500"}]}'
$r = Call $buyer 'Post' "/sourcing/rfqs/$rfqId/quotes" $q2
$quote2 = @($r.data.quotes) | Where-Object { $_.supplierCode -eq 'SUP0002' } | Select-Object -First 1
Check '报价 SUP0002 -> 总数 2 家' (@($r.data.quotes).Count -eq 2) "quotes=$(@($r.data.quotes).Count)"
Check '报价 SUP0002 总额 = 21.8500' ($quote2.totalAmount -eq '21.8500') "total=$($quote2.totalAmount)"

# 同一供应商重报 = 覆盖更新，不产生重复行
$q1b = '{"supplierCode":"SUP0001","validUntil":"2026-12-31","leadTimeDays":5,"lines":[{"itemCode":"' + $item1 + '","unitPrice":"0.0800","qty":"200"},{"itemCode":"' + $item2 + '","unitPrice":"0.0118","qty":"500"}]}'
$r = Call $buyer 'Post' "/sourcing/rfqs/$rfqId/quotes" $q1b
$q1u = @($r.data.quotes) | Where-Object { $_.supplierCode -eq 'SUP0001' } | Select-Object -First 1
Check '重报：仍 2 家、无重复' (@($r.data.quotes).Count -eq 2) "quotes=$(@($r.data.quotes).Count)"
Check '重报：金额被覆盖为 21.9000' ($q1u.totalAmount -eq '21.9000') "total=$($q1u.totalAmount)"
Check '重报：行明细仍 2 行' (@($q1u.lines).Count -eq 2) "lines=$(@($q1u.lines).Count)"

# ---------------------------------------------------------------- 比价
$r = Call $buyer 'Get' "/sourcing/rfqs/$rfqId/comparison" ''
$cmp = $r.data
Check 'GET comparison -> 200' ($r.status -eq 200 -and @($cmp.items).Count -eq 2) "items=$(@($cmp.items).Count)"
Check '比价：aiRecommendation 在 S1 恒为 null' ($cmp.aiRecommendation -eq $null) "ai=$($cmp.aiRecommendation)"
$c1 = @($cmp.items) | Where-Object { $_.itemCode -eq $item1 } | Select-Object -First 1
$c2 = @($cmp.items) | Where-Object { $_.itemCode -eq $item2 } | Select-Object -First 1
Check '比价：物料1 最优单价 0.0780' ($c1.bestPrice -eq '0.0780' -and @($c1.quotes).Count -eq 2) "best=$($c1.bestPrice) quotes=$(@($c1.quotes).Count)"
Check '比价：物料2 最优单价 0.0118' ($c2.bestPrice -eq '0.0118') "best=$($c2.bestPrice)"
$rec1 = @(@($c1.quotes) | Where-Object { $_.recommended -eq $true -or $_.isRecommended -eq $true })
$rec2 = @(@($c2.quotes) | Where-Object { $_.recommended -eq $true -or $_.isRecommended -eq $true })
Check '比价：每行恰好 1 个首选' ($rec1.Count -eq 1 -and $rec2.Count -eq 1) "item1=$($rec1.Count) item2=$($rec2.Count)"
$maxScore1 = (@($c1.quotes) | ForEach-Object { [double]$_.score } | Measure-Object -Maximum).Maximum
Check '比价：首选即加权分最高' ([double]$rec1[0].score -eq $maxScore1) "recommended=$($rec1[0].supplierCode)/$($rec1[0].score) max=$maxScore1"
Check '比价：三档得分齐全且两位小数' ($c1.quotes[0].score -match '^\d+\.\d{2}$' -and $c1.quotes[0].onTimeRate -match '^\d+(\.\d+)?$' -and $c1.quotes[0].qualityRate -match '^\d+(\.\d+)?$') "score=$($c1.quotes[0].score) ot=$($c1.quotes[0].onTimeRate) q=$($c1.quotes[0].qualityRate)"
Check '比价：带供应商名称快照' ($c1.quotes[0].supplierName -ne $null -and $c1.quotes[0].supplierName -ne '') "name=$($c1.quotes[0].supplierName)"

# ---------------------------------------------------------------- 定标边界
$r = Call $buyer 'Post' "/sourcing/rfqs/$rfqId/award" ('{"selections":[{"itemCode":"' + $item1 + '","supplierCode":"SUP0003","unitPrice":"0.0700","decidedBy":"USER","reason":"压价"}]}')
Check '定标：供应商无该物料报价 -> 40003/409' ($r.status -eq 409 -and $r.code -eq '40003') "status=$($r.status) code=$($r.code)"

$r = Call $buyer 'Post' "/sourcing/rfqs/$rfqId/award" ('{"selections":[{"itemCode":"' + $item3 + '","supplierCode":"SUP0001","unitPrice":"0.0800","decidedBy":"USER","reason":"x"}]}')
Check '定标：物料不在询价范围 -> 40004/400' ($r.status -eq 400 -and $r.code -eq '40004') "status=$($r.status) code=$($r.code)"

$r = Call $buyer 'Post' "/sourcing/rfqs/$rfqId/award" ('{"selections":[{"itemCode":"' + $item1 + '","supplierCode":"SUP0001","unitPrice":"0.0800","decidedBy":"USER","reason":"x"},{"itemCode":"' + $item1 + '","supplierCode":"SUP0002","unitPrice":"0.0800","decidedBy":"USER","reason":"x"}]}')
Check '定标：同一物料重复 -> 10001/400' ($r.status -eq 400 -and $r.code -eq '10001') "status=$($r.status) code=$($r.code)"

$r = Call $buyer 'Post' "/sourcing/rfqs/$rfqId/award" '{"selections":[]}'
Check '定标：空 selections -> 10001/400' ($r.status -eq 400 -and $r.code -eq '10001') "status=$($r.status) code=$($r.code)"

# ---------------------------------------------------------------- 定标成功（一次定完全部行）
$awardJson = '{"selections":[{"itemCode":"' + $item1 + '","supplierCode":"SUP0002","unitPrice":"0.0001","decidedBy":"USER","reason":"价格最优"},{"itemCode":"' + $item2 + '","supplierCode":"SUP0001","unitPrice":"0.0001","decidedBy":"USER","reason":"交期最优"}]}'
$r = Call $buyer 'Post' "/sourcing/rfqs/$rfqId/award" $awardJson
Check 'POST award -> 200/CLOSED' ($r.status -eq 200 -and $r.data.status -eq 'CLOSED') "status=$($r.status) rfq=$($r.data.status) code=$($r.code)"
Check '定标：2 条定标记录' (@($r.data.awards).Count -eq 2) "awards=$(@($r.data.awards).Count)"
$a1 = @($r.data.awards) | Where-Object { $_.itemCode -eq $item1 } | Select-Object -First 1
Check '定标：单价取报价单真实单价（忽略请求 0.0001）' ($a1.unitPrice -eq '0.0780') "unitPrice=$($a1.unitPrice)"
Check '定标：落 decidedBy/reason' ($a1.decidedBy -eq 'USER' -and $a1.reason.Contains('价格最优')) "by=$($a1.decidedBy) reason=$($a1.reason)"

$r = Call $buyer 'Post' "/sourcing/rfqs/$rfqId/quotes" $q1b
Check '定标后改价 -> 30001/409（已关闭）' ($r.status -eq 409 -and $r.code -eq '30001') "status=$($r.status) code=$($r.code)"
Check '定标后改价：message 说明已关闭' ($r.message.Contains('已关闭')) "message=$($r.message)"

$r = Call $buyer 'Post' "/sourcing/rfqs/$rfqId/award" $awardJson
Check '已定标再定标 -> 30001/409' ($r.status -eq 409 -and $r.code -eq '30001') "status=$($r.status) code=$($r.code)"

$r = Call $buyer 'Post' "/sourcing/rfqs/$rfqId/close" ''
Check '已定标再关闭 -> 30001/409' ($r.status -eq 409 -and $r.code -eq '30001') "status=$($r.status) code=$($r.code)"

# ---------------------------------------------------------------- 未定标关闭
$pr2 = NewApprovedPr
$r = Call $buyer 'Post' '/sourcing/rfqs' (RfqJson $pr2 $invite)
$rfq2 = $r.data.id
[void](Call $buyer 'Post' "/sourcing/rfqs/$rfq2/quotes" $q1)
$r = Call $buyer 'Post' "/sourcing/rfqs/$rfq2/close" ''
Check '未定标关闭 -> CLOSED' ($r.status -eq 200 -and $r.data.status -eq 'CLOSED' -and @($r.data.awards).Count -eq 0) "status=$($r.data.status) awards=$(@($r.data.awards).Count)"
$r = Call $buyer 'Post' "/sourcing/rfqs/$rfq2/close" ''
Check '重复关闭 -> 30001/409' ($r.status -eq 409 -and $r.code -eq '30001') "status=$($r.status) code=$($r.code)"

# ---------------------------------------------------------------- 全部报价过期
$pr3 = NewApprovedPr
$r = Call $buyer 'Post' '/sourcing/rfqs' (RfqJson $pr3 $invite)
$rfq3 = $r.data.id
[void](Call $buyer 'Post' "/sourcing/rfqs/$rfq3/quotes" $q1)
Sql "update sc_quote set valid_until='2026-12-01' where rfq_id=$rfq3"
$r = Call $buyer 'Get' "/sourcing/rfqs/$rfq3/comparison" ''
Check '比价：报价全部过期 -> 40003/409' ($r.status -eq 409 -and $r.code -eq '40003') "status=$($r.status) code=$($r.code)"

# ---------------------------------------------------------------- 无报价比价
$pr4 = NewApprovedPr
$r = Call $buyer 'Post' '/sourcing/rfqs' (RfqJson $pr4 $invite)
$rfq4 = $r.data.id
$r = Call $buyer 'Get' "/sourcing/rfqs/$rfq4/comparison" ''
Check '比价：尚无报价 -> 40003/409' ($r.status -eq 409 -and $r.code -eq '40003') "status=$($r.status) code=$($r.code)"

# ---------------------------------------------------------------- OCR
# B15a 起 /quotes/ocr 由 ai 包的 QuoteOcrController 实现（multipart file），
# 覆盖校验/无 Key 等用例见 tools/verify-b15.ps1，这里不再断言 S1 占位 80005。

# ---------------------------------------------------------------- 权限与录入校验
$prA = NewApprovedPr
$r = Call $admin 'Post' '/sourcing/rfqs' (RfqJson $prA $invite)
Check 'admin 可建单（ADMIN 放行）' ($r.status -eq 200) "status=$($r.status) code=$($r.code)"

$r = Call $buyer 'Post' '/sourcing/rfqs' (RfqJson $prA '[]')
Check '建单：空供应商 -> 10001/400' ($r.status -eq 400 -and $r.code -eq '10001') "status=$($r.status) code=$($r.code)"

$prD = NewApprovedPr
$r = Call $buyer 'Post' '/sourcing/rfqs' ('{"prId":' + $prD + ',"supplierCodes":["SUP0001"],"deadline":"2026-13-45"}')
Check '建单：deadline 非法 -> 10001/400' ($r.status -eq 400 -and $r.code -eq '10001') "status=$($r.status) code=$($r.code)"

$r = Call '' 'Get' "/sourcing/rfqs/$rfqId" ''
Check '未带 token -> 401/10002' ($r.status -eq 401 -and $r.code -eq '10002') "status=$($r.status) code=$($r.code)"

$wh = Login 'wh01'
$r = Call $wh 'Post' '/sourcing/rfqs' (RfqJson $prA $invite)
Check '仓管建单 -> 403/10003' ($r.status -eq 403 -and $r.code -eq '10003') "status=$($r.status) code=$($r.code)"

# ---------------------------------------------------------------- 列表（前端配套）
$prL = NewApprovedPr
$r = Call $buyer 'Post' '/sourcing/rfqs' (RfqJson $prL '["SUP0001","SUP0002"]')
Check '列表准备：建单成功' ($r.status -eq 200 -and $r.code -eq '0') "status=$($r.status) code=$($r.code)"
$rfqL = $r.data.id

$r = Call $buyer 'Get' '/sourcing/rfqs?page=1&size=5' ''
Check '列表：200 且返回分页结构' ($r.status -eq 200 -and $r.code -eq '0' -and @($r.data.items).Count -le 5 -and $r.data.page -eq 1 -and $r.data.size -eq 5) "status=$($r.status) code=$($r.code) count=$(@($r.data.items).Count)"
$firstItem = @($r.data.items)[0]
Check '列表：单号/PR 单号/状态/供应商字段完整' ($firstItem.PSObject.Properties.Name -contains 'no' -and $firstItem.PSObject.Properties.Name -contains 'prNo' -and $firstItem.PSObject.Properties.Name -contains 'status' -and $firstItem.PSObject.Properties.Name -contains 'supplierCodes') ("fields=$($firstItem.PSObject.Properties.Name -join ',')")

$r = Call $buyer 'Get' "/sourcing/rfqs?prId=$prL" ''
$li = @($r.data.items)
Check '列表：按 prId 过滤命中本单唯一' ($r.status -eq 200 -and $r.data.total -eq 1 -and $li.Count -eq 1 -and $li[0].id -eq $rfqL) "status=$($r.status) total=$($r.data.total) id=$($li[0].id)"
Check '列表：汇总计数与建单一致' ($li[0].status -eq 'DRAFT' -and @($li[0].supplierCodes).Count -eq 2 -and $li[0].quoteCount -eq 0 -and $li[0].awardCount -eq 0 -and $li[0].lineCount -ge 1) ("status=$($li[0].status) suppliers=$(@($li[0].supplierCodes).Count) lines=$($li[0].lineCount)")

$r = Call $buyer 'Get' "/sourcing/rfqs?prId=$prL&status=draft" ''
Check '列表：按 status 过滤（大小写不敏感）' ($r.status -eq 200 -and $r.data.total -eq 1) "status=$($r.status) total=$($r.data.total)"
$r = Call $buyer 'Get' "/sourcing/rfqs?prId=$prL&status=closed" ''
Check '列表：按 status 过滤无匹配为空' ($r.status -eq 200 -and $r.data.total -eq 0 -and @($r.data.items).Count -eq 0) "status=$($r.status) total=$($r.data.total)"

$r = Call $buyer 'Get' "/sourcing/rfqs?keyword=$($li[0].no)" ''
Check '列表：按单号 keyword 模糊命中' ($r.status -eq 200 -and $r.data.total -eq 1 -and @($r.data.items)[0].id -eq $rfqL) "status=$($r.status) total=$($r.data.total)"

$r = Call $buyer 'Get' '/sourcing/rfqs?page=1&size=999' ''
Check '列表：size>100 被夹到 100' ($r.status -eq 200 -and $r.data.size -eq 100) "status=$($r.status) size=$($r.data.size)"

$r = Call '' 'Get' '/sourcing/rfqs?page=1&size=5' ''
Check '列表：未带 token -> 401/10002' ($r.status -eq 401 -and $r.code -eq '10002') "status=$($r.status) code=$($r.code)"

$wh = Login 'wh01'
$r = Call $wh 'Get' '/sourcing/rfqs?page=1&size=5' ''
Check '列表：仓管只读可访问 -> 200' ($r.status -eq 200 -and $r.code -eq '0') "status=$($r.status) code=$($r.code)"

# ---------------------------------------------------------------- 汇总
$fail = @($results | Where-Object { -not $_.pass })
Write-Host ''
Write-Host ("B4 端到端：{0} 通过 / {1} 用例" -f ($results.Count - $fail.Count), $results.Count)
if ($fail.Count -gt 0) {
    Write-Host '失败用例：'
    $fail | ForEach-Object { Write-Host ("  - {0}   {1}" -f $_.case, $_.detail) }
    exit 1
}
