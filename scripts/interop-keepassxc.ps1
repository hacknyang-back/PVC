# Check (b): opens a GeumgoNyang backup with KeePassXC on Windows and edits it there.
# Synthetic data only. Run from the repository root after `gradlew :app:testDebugUnitTest`
# has written app\build\interop\geumgonyang-interop.kdbx.
#
# Output: listing as seen by KeePassXC, and edited-by-keepassxc.kdbx for KeePassXcEditedFileTest.

$ErrorActionPreference = 'Stop'
$cli = 'C:\Program Files\KeePassXC\keepassxc-cli.exe'
$dir = Join-Path $PSScriptRoot '..\app\build\interop' | Resolve-Path | Select-Object -ExpandProperty Path
$source = Join-Path $dir 'geumgonyang-interop.kdbx'
$edited = Join-Path $dir 'edited-by-keepassxc.kdbx'
$codeFile = Join-Path $dir 'geumgonyang-interop-code.txt'

function Invoke-Kx([string[]]$Arguments, [string]$StdIn = $codeFile) {
    $out = Join-Path $dir 'kx-out.txt'
    $err = Join-Path $dir 'kx-err.txt'
    $p = Start-Process $cli -ArgumentList $Arguments -NoNewWindow -Wait -PassThru `
        -RedirectStandardInput $StdIn -RedirectStandardOutput $out -RedirectStandardError $err
    "[exit $($p.ExitCode)] keepassxc-cli $($Arguments[0])"
    Get-Content $out -Encoding UTF8
    Get-Content $err -Encoding UTF8 | Where-Object { $_ -and $_ -notmatch '^Enter password' }
    if ($p.ExitCode -ne 0 -and $StdIn -eq $codeFile) { throw "keepassxc-cli $($Arguments[0]) failed" }
}

$versionOut = Join-Path $dir 'kx-version.txt'
Start-Process $cli -ArgumentList '--version' -NoNewWindow -Wait -RedirectStandardOutput $versionOut
"KeePassXC CLI: $(Get-Content $versionOut)"
"Backup SHA-256: $((Get-FileHash $source -Algorithm SHA256).Hash)"

$q = "`"$source`""
Invoke-Kx @('db-info', '-q', $q)
Invoke-Kx @('ls', '-q', '-R', $q)
Invoke-Kx @('show', '-q', '-s', '--all', $q, '"로그인 정보/가짜은행 인터넷뱅킹"')
Invoke-Kx @('show', '-q', '-s', '--all', $q, '"기기/거실 Wi-Fi <시험> & \"따옴표\""')
Invoke-Kx @('show', '-q', '-s', '--all', $q, '"비밀 메모/비밀 메모 예시"')

'--- wrong recovery code must be refused ---'
$wrong = Join-Path $dir 'wrong-code.txt'
Set-Content $wrong '0000-0000-0000-0000-0000-0000-0000-0000-0000-0000-0000' -Encoding ascii
Invoke-Kx @('ls', '-q', $q) $wrong

'--- edit in KeePassXC ---'
Copy-Item $source $edited -Force
$attachment = Join-Path $dir 'attachment.txt'
Set-Content $attachment 'synthetic attachment' -Encoding ascii
$e = "`"$edited`""
Invoke-Kx @('mkdir', '-q', $e, '"로그인 정보/하위그룹"')
Invoke-Kx @('add', '-q', '-u', 'nested-user', '-g', '-L', '20', $e, '"로그인 정보/하위그룹/중첩 항목"')
Invoke-Kx @('add', '-q', '-u', 'root-user', '-g', '-L', '20', $e, '"루트 항목"')
Invoke-Kx @('mkdir', '-q', $e, '"새 그룹"')
Invoke-Kx @('add', '-q', '-u', 'new-group-user', '-g', '-L', '20', $e, '"새 그룹/새 그룹 항목"')
Invoke-Kx @('attachment-import', '-q', $e, '"로그인 정보/가짜은행 인터넷뱅킹"', 'att.txt', "`"$attachment`"")
Invoke-Kx @('edit', '-q', '-t', '"현관문 (KeePassXC에서 수정)"', $e, '"생활 비밀번호/현관문 (시험용)"')
Invoke-Kx @('ls', '-q', '-R', $e)
