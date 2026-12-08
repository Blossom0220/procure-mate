$ErrorActionPreference = 'Stop'
$base = 'http://localhost:8080/api/v1'
$b = '{"username":"admin","password":"Passw0rd!"}'
$tok = (Invoke-RestMethod -Uri "$base/auth/login" -Method Post -Body ([Text.Encoding]::UTF8.GetBytes($b)) -ContentType 'application/json').data.token
$h = @{ Authorization = "Bearer $tok" }

$json = '{"code":"TEST-B2-002","name":"y","categoryCode":"ELEC-PAS-CAP","unit":"PCS"}'
try {
    $resp = Invoke-WebRequest -Uri "$base/mdm/items" -Method Post -Headers $h -Body ([Text.Encoding]::UTF8.GetBytes($json)) -ContentType 'application/json'
    Write-Output "OK status=$($resp.StatusCode)"
} catch {
    Write-Output "STATUS=$([int]$_.Exception.Response.StatusCode)"
    Write-Output "ERROrDETAILS=[$($_.ErrorDetails.Message)]"
    $stream = $_.Exception.Response.GetResponseStream()
    if ($stream) {
        $reader = New-Object System.IO.StreamReader($stream)
        Write-Output "STREAM=[$($reader.ReadToEnd())]"
    } else {
        Write-Output "STREAM=null"
    }
}
