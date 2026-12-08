$ErrorActionPreference = 'Stop'
$base = 'http://localhost:8080/api/v1'

function Login([string]$u) {
    $b = '{"username":"' + $u + '","password":"Passw0rd!"}'
    $r = Invoke-RestMethod -Uri "$base/auth/login" -Method Post -Body ([Text.Encoding]::UTF8.GetBytes($b)) -ContentType 'application/json'
    return $r.data.token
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
        $obj = $resp.Content | ConvertFrom-Json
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
        if ($body) { try { $bc = ($body | ConvertFrom-Json).code } catch {} }
        return @{ status = $code; code = $bc; data = $null; body = $body }
    }
}

$results = New-Object System.Collections.ArrayList
function Check([string]$name, [bool]$pass, [string]$detail) {
    [void]$results.Add([pscustomobject]@{ case = $name; pass = $pass; detail = $detail })
}

$admin = Login 'admin'
$mgr = Login 'mgr01'
$buyer = Login 'buyer01'
$wh = Login 'wh01'

$itemJson = '{"code":"TEST-B2-002","name":"B2 item","spec":"8mm","categoryCode":"ELEC-PAS-CAP","unit":"PCS","safetyStock":"15.25","enabled":true}'
$r = Call $admin 'Post' '/mdm/items' $itemJson
Check 'POST /mdm/items create' ($r.status -eq 200 -and $r.data.code -eq 'TEST-B2-002' -and $r.data.safetyStock -eq '15.2500') "status=$($r.status) code=$($r.code) stock=$($r.data.safetyStock)"

$r = Call $admin 'Post' '/mdm/items' $itemJson
Check 'POST duplicate -> 20001/409' ($r.status -eq 409 -and $r.code -eq '20001') "status=$($r.status) code=$($r.code)"

$bad = '{"code":"TEST-B2-003","name":"x","categoryCode":"NO-SUCH-CAT","unit":"PCS"}'
$r = Call $admin 'Post' '/mdm/items' $bad
Check 'POST bad category -> 20003/400' ($r.status -eq 400 -and $r.code -eq '20003') "status=$($r.status) code=$($r.code)"

$upd = '{"code":"TEST-B2-002","name":"B2 item v2","spec":"9mm","categoryCode":"ELEC-PAS-CAP","unit":"PCS","safetyStock":"30","enabled":true}'
$r = Call $admin 'Put' '/mdm/items/TEST-B2-002' $upd
Check 'PUT /mdm/items update' ($r.status -eq 200 -and $r.data.safetyStock -eq '30.0000' -and $r.data.spec -eq '9mm') "status=$($r.status) stock=$($r.data.safetyStock) spec=$($r.data.spec)"

$r = Call $admin 'Put' '/mdm/items/NOPE' $upd
Check 'PUT missing -> 10004/404' ($r.status -eq 404 -and $r.code -eq '10004') "status=$($r.status) code=$($r.code)"

$r = Call $wh 'Post' '/mdm/items' '{"code":"TEST-WH-001","name":"x","categoryCode":"ELEC-PAS-CAP","unit":"PCS"}'
Check 'WAREHOUSE create -> 403' ($r.status -eq 403) "status=$($r.status)"

$r = Call $buyer 'Post' '/mdm/items' '{"code":"TEST-BY-001","name":"x","categoryCode":"ELEC-PAS-CAP","unit":"PCS"}'
Check 'BUYER create -> 403' ($r.status -eq 403) "status=$($r.status)"

$r = Call $mgr 'Post' '/mdm/items' '{"code":"TEST-MGR-001","name":"mgr item","categoryCode":"ELEC-PAS-CAP","unit":"PCS","safetyStock":"1"}'
Check 'BUYER_MANAGER create -> 200' ($r.status -eq 200) "status=$($r.status) code=$($r.code)"

$r = Call '' 'Get' '/mdm/items?page=1&size=2' ''
Check 'GET without token -> 401' ($r.status -eq 401) "status=$($r.status)"

$r = Call $buyer 'Get' '/mdm/items?keyword=B2&page=1&size=5' ''
Check 'GET /mdm/items keyword' ($r.status -eq 200 -and $r.data.total -ge 1) "total=$($r.data.total)"

$r = Call $buyer 'Get' '/mdm/items/BIT-PH0-100MM-CRV/price-stats?months=12' ''
Check 'GET price-stats' ($r.status -eq 200 -and $null -ne $r.data.avgPrice) "avg=$($r.data.avgPrice) cnt=$($r.data.sampleCount)"

$sup = '{"code":"TEST-SUP-001","name":"B2 supplier","contactName":"Lee","contactPhone":"13800000000","paymentTerms":45,"leadTimeDays":10,"rating":4.5,"enabled":true,"categoryCodes":["ELEC","PACK"]}'
$r = Call $admin 'Post' '/mdm/suppliers' $sup
Check 'POST /mdm/suppliers create' ($r.status -eq 200 -and @($r.data.categoryCodes).Count -eq 2) "status=$($r.status) cats=$(@($r.data.categoryCodes) -join ',')"

$r = Call $admin 'Post' '/mdm/suppliers' $sup
Check 'POST supplier duplicate -> 20004/409' ($r.status -eq 409 -and $r.code -eq '20004') "status=$($r.status) code=$($r.code)"

$r = Call $buyer 'Get' '/mdm/suppliers?categoryCode=ELEC&page=1&size=10' ''
Check 'GET /mdm/suppliers category filter' ($r.status -eq 200 -and $r.data.total -ge 1) "total=$($r.data.total)"

$r = Call $buyer 'Get' '/mdm/suppliers/TEST-SUP-001' ''
Check 'GET /mdm/suppliers/{code}' ($r.status -eq 200 -and $r.data.leadTimeDays -eq 10) "lead=$($r.data.leadTimeDays)"

$r = Call $buyer 'Get' '/mdm/suppliers/SUP0001/score' ''
Check 'GET supplier score' ($r.status -eq 200 -and $null -ne $r.data.orderCount) "orders=$($r.data.orderCount) onTime=$($r.data.onTimeRate) quality=$($r.data.qualityRate) lead=$($r.data.avgLeadTimeDays)"

$r = Call $buyer 'Get' '/mdm/categories' ''
$roots = @($r.data)
Check 'GET /mdm/categories tree' ($r.status -eq 200 -and $roots.Count -ge 5 -and @($roots[0].children).Count -ge 1) "roots=$($roots.Count) firstChildren=$(@($roots[0].children).Count)"

$r = Call $buyer 'Get' '/mdm/items?page=1&size=1000' ''
Check 'GET size>100 clamped to 100' ($r.status -eq 200 -and $r.data.size -eq 100) "size=$($r.data.size)"

$results | ForEach-Object { "{0} | {1} | {2}" -f $(if($_.pass){'PASS'}else{'FAIL'}), $_.case, $_.detail }
"---"
"total={0} pass={1} fail={2}" -f $results.Count, (@($results | Where-Object { $_.pass }).Count), (@($results | Where-Object { -not $_.pass }).Count)
