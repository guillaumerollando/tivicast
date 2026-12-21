# Partage un dossier sur un vrai Windows (machine jetable de GitHub) et s'y connecte comme l'appli : voir Essai.java.
$ErrorActionPreference = 'Continue'
$lib = 'https://repo1.maven.org/maven2'
foreach ($j in 'eu/agno3/jcifs/jcifs-ng/2.1.10/jcifs-ng-2.1.10.jar', 'org/slf4j/slf4j-api/1.7.36/slf4j-api-1.7.36.jar', 'org/slf4j/slf4j-simple/1.7.36/slf4j-simple-1.7.36.jar', 'org/bouncycastle/bcprov-jdk18on/1.78.1/bcprov-jdk18on-1.78.1.jar') { Invoke-WebRequest "$lib/$j" -OutFile (Split-Path $j -Leaf) }
$cp = ((Get-ChildItem *.jar).Name -join ';') + ';.'
javac -cp $cp Essai.java

$os = Get-ItemProperty 'HKLM:\SOFTWARE\Microsoft\Windows NT\CurrentVersion'
"Windows : $((Get-CimInstance Win32_OperatingSystem).Caption) $($os.DisplayVersion) build $($os.CurrentBuild).$($os.UBR)"
Get-SmbServerConfiguration | Format-List RequireSecuritySignature, EnableSecuritySignature, EnableSMB1Protocol, EncryptData, RejectUnencryptedAccess, Smb2DialectMin, Smb2DialectMax, InvalidAuthenticationDelayTimeInMs, EnableAuthRateLimiter | Out-String
"LmCompatibilityLevel : $((Get-ItemProperty 'HKLM:\SYSTEM\CurrentControlSet\Control\Lsa').LmCompatibilityLevel)"

$mdp = 'Aa1!' + [guid]::NewGuid().ToString('N').Substring(0, 12)
New-Item -ItemType Directory C:\Films -Force | Out-Null; 'x' | Set-Content C:\Films\Dune.mkv
New-LocalUser partage -Password (ConvertTo-SecureString $mdp -AsPlainText -Force) | Out-Null
New-SmbShare -Name VIDEOS -Path C:\Films -FullAccess (New-Object Security.Principal.SecurityIdentifier 'S-1-1-0').Translate([Security.Principal.NTAccount]).Value | Out-Null
icacls C:\Films /grant '*S-1-1-0:(OI)(CI)R' | Out-Null
Get-Service LanmanServer | Out-String
$ip = (Get-NetIPAddress -AddressFamily IPv4 | Where-Object { $_.IPAddress -notlike '127.*' -and $_.IPAddress -notlike '169.*' } | Select-Object -First 1).IPAddress
$pc = $env:COMPUTERNAME

function Essai { java '-Dorg.slf4j.simpleLogger.defaultLogLevel=off' -cp $cp Essai @args }
$anciens = 'jcifs.smb.client.ipcSigningEnforced=true'
'--- Avec mot de passe'
Essai "appli publiée : liste" $ip partage $mdp '*' $anciens
Essai "appli corrigée : liste" $ip partage $mdp -
New-LocalUser chef -Password (ConvertTo-SecureString $mdp -AsPlainText -Force) | Out-Null
Add-LocalGroupMember -SID S-1-5-32-544 -Member chef
"Filtre des comptes administrateurs à distance (LocalAccountTokenFilterPolicy) : $((Get-ItemProperty 'HKLM:\SOFTWARE\Microsoft\Windows\CurrentVersion\Policies\System').LocalAccountTokenFilterPolicy)"
Essai "appli publiée : liste, compte administrateur" $ip chef $mdp '*' $anciens
Essai "appli corrigée : liste, compte administrateur" $ip chef $mdp -
Remove-ItemProperty 'HKLM:\SOFTWARE\Microsoft\Windows\CurrentVersion\Policies\System' LocalAccountTokenFilterPolicy -ErrorAction SilentlyContinue
Essai "idem, réglage d'origine de Windows : publiée" $ip chef $mdp '*' $anciens
Essai "idem, réglage d'origine de Windows : corrigée" $ip chef $mdp -
Essai "appli corrigée : dossier" $ip partage $mdp VIDEOS
Essai "appli corrigée : PC\partage" $ip "$pc\partage" $mdp -
Essai "appli corrigée : 127.0.0.1" 127.0.0.1 partage $mdp -
Essai "SMB 2.1 au plus" $ip partage $mdp - jcifs.smb.client.maxVersion=SMB210
Essai "SMB 3.0 au plus" $ip partage $mdp - jcifs.smb.client.maxVersion=SMB300
Essai "SMB 3.1.1" $ip partage $mdp - jcifs.smb.client.maxVersion=SMB311
Essai "SMB 2+ sans passer par SMB 1" $ip partage $mdp - jcifs.smb.client.useSMB2Negotiation=true jcifs.smb.client.minVersion=SMB202
Essai "sans vérification de négociation" $ip partage $mdp - jcifs.smb.client.requireSecureNegotiate=false
Essai "NTLM brut" $ip partage $mdp - jcifs.smb.useRawNTLM=true
Essai "sans intégrité SPNEGO" $ip partage $mdp - jcifs.smb.client.disableSpnegoIntegrity=true
'--- Mauvais mot de passe, compte inconnu'
Essai "mauvais mot de passe" $ip partage faux -
Essai "compte inconnu" $ip personne faux -
'--- Comptes comme chez les gens'
Set-LocalUser partage -FullName 'Jean Dupont'
Essai "nom affiché (Jean Dupont) au lieu du compte" $ip 'Jean Dupont' $mdp -
Essai "majuscules" $ip PARTAGE $mdp -
Essai "espace après le nom" $ip 'partage ' $mdp -
Essai "espace après le mot de passe" $ip partage "$mdp " -
New-LocalUser sansmdp -NoPassword | Out-Null
Essai "compte sans mot de passe" $ip sansmdp '' -
New-LocalUser coupe -Password (ConvertTo-SecureString $mdp -AsPlainText -Force) -Disabled | Out-Null
Essai "compte désactivé" $ip coupe $mdp -
New-Item -ItemType Directory C:\Prive -Force | Out-Null; 'x' | Set-Content C:\Prive\Secret.mkv
icacls C:\Prive /inheritance:r /grant '*S-1-5-32-544:(OI)(CI)F'
icacls C:\Prive
Get-LocalGroupMember Administrators | Out-String
New-SmbShare -Name PRIVE -Path C:\Prive -FullAccess (New-Object Security.Principal.SecurityIdentifier 'S-1-1-0').Translate([Security.Principal.NTAccount]).Value | Out-Null
Essai "bon compte, dossier sans droit : liste" $ip partage $mdp -
Essai "bon compte, dossier sans droit : dossier" $ip partage $mdp PRIVE
New-SmbShare -Name AUTRE -Path C:\Films -FullAccess "$pc\$env:USERNAME" | Out-Null
Essai "bon compte, partage réservé à un autre" $ip partage $mdp AUTRE
'--- Invité, partage protégé par mot de passe'
Essai "appli publiée : invité" $ip - - '*' $anciens
Essai "appli corrigée : invité" $ip - - -

'--- « Partage protégé par mot de passe » désactivé'
Get-LocalUser | Where-Object { $_.SID -like '*-501' } | Enable-LocalUser
Set-ItemProperty 'HKLM:\SYSTEM\CurrentControlSet\Control\Lsa' everyoneincludesanonymous 1
secedit /export /cfg s.inf /areas USER_RIGHTS | Out-Null
(Get-Content s.inf) -replace '^SeDenyNetworkLogonRight.*', 'SeDenyNetworkLogonRight =' | Set-Content s.inf -Encoding Unicode
secedit /configure /db s.sdb /cfg s.inf /areas USER_RIGHTS | Out-Null
Essai "appli publiée : invité" $ip - - '*' $anciens
Essai "appli corrigée : invité" $ip - - -
Essai "appli corrigée : invité, dossier" $ip - - VIDEOS
Essai "appli corrigée : compte" $ip partage $mdp -
Essai "appli corrigée : compte inconnu (devient invité)" $ip personne faux -
'--- idem, signature non exigée'
Set-SmbServerConfiguration -RequireSecuritySignature $false -Force
Essai "appli publiée : invité" $ip - - '*' $anciens
Essai "appli corrigée : invité" $ip - - -
Essai "appli corrigée : invité, dossier" $ip - - VIDEOS
Essai "appli corrigée : compte" $ip partage $mdp -

'--- Journal de Windows'
Get-WinEvent -LogName 'Microsoft-Windows-SMBServer/Security' -MaxEvents 12 -ErrorAction SilentlyContinue | ForEach-Object { "$($_.Id) $(($_.Message -split "`n" | Select-Object -First 8) -join ' | ')" }
exit 0
