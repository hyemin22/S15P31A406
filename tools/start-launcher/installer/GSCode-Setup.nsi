Unicode true
RequestExecutionLevel user
!ifndef GS_ICON
  !define GS_ICON "${__FILEDIR__}/../../../deployment/frontend/public/favicon.ico"
!endif
!define MUI_ICON "${GS_ICON}"
!define MUI_UNICON "${GS_ICON}"
!include "MUI2.nsh"
!include "LogicLib.nsh"
!include "Sections.nsh"
!include "x64.nsh"
!include "FileFunc.nsh"
!addincludedir "${GS_GENERATED}"
!ifndef GS_PAYLOAD_GLOB
  !define GS_PAYLOAD_GLOB "${GS_PAYLOAD}\*"
!endif
!ifndef GS_PROTOCOL_KEY
  !define GS_PROTOCOL_KEY "Software\Classes\gscode"
!endif
!ifndef GS_UNINSTALL_KEY
  !define GS_UNINSTALL_KEY "Software\Microsoft\Windows\CurrentVersion\Uninstall\GSCode"
!endif

!ifndef GS_RECOVERY_ROOT
  !define GS_RECOVERY_ROOT "$LOCALAPPDATA\GSCode-Recovery"
!endif

Name "GSCode 시작 도우미"
OutFile "${GS_OUTPUT}"
InstallDir "$LOCALAPPDATA\GSCode"
BrandingText "GSCode"
VIProductVersion "${GS_VERSION}.0"
VIAddVersionKey "ProductName" "GSCode 시작 도우미"
VIAddVersionKey "FileDescription" "GSCode Windows 설치 프로그램"
VIAddVersionKey "FileVersion" "${GS_VERSION}"
VIAddVersionKey "LegalCopyright" "GSCode"
SetCompressor /SOLID lzma
ShowInstDetails show
ShowUninstDetails show

Var PowerShellPath
Var ExitCode
Var Output
Var WingetPath
Var SelectedClients
Var SetupMode
Var RequestedMode
Var InstallationState
Var InstalledVersion
Var InstalledClients
Var MaintenanceDialog
Var RepairRadio
Var RemoveRadio
Var SetupStep
Var RegistryTool
Var RegistrationTouched
Var RegistryRestoreFailed
Var ConnectionChangeArgs
Var ConnectionError
Var AiRestoreFailed

!macro BackupRegistration Key Name
  StrCpy $2 1
  ${If} ${RunningX64}
    StrCpy $2 0x101
  ${EndIf}
  System::Call 'advapi32::RegOpenKeyEx(p 0x80000001, t "${Key}", i 0, i $2, *p.r1) i.r0'
  ${If} $0 == "0"
    System::Call 'advapi32::RegCloseKey(p $1)'
    nsExec::ExecToStack '"$RegistryTool" export "HKCU\${Key}" "$PLUGINSDIR\${Name}.reg" /y'
    Pop $ExitCode
    Pop $Output
    StrCmp $ExitCode "0" +2
    Goto backup_failed
  ${ElseIf} $0 != "2"
  ${AndIf} $0 != "3"
    Goto backup_failed
  ${EndIf}
!macroend

!macro RestoreRegistration Key Name
  ClearErrors
  DeleteRegKey HKCU "${Key}"
  ; 없던 키의 삭제 오류는 무시하고, 기존 키는 백업의 모든 값으로 복원한다.
  ${If} ${FileExists} "$PLUGINSDIR\${Name}.reg"
    ${If} ${Errors}
      StrCpy $RegistryRestoreFailed "1"
    ${EndIf}
    nsExec::ExecToStack '"$RegistryTool" import "$PLUGINSDIR\${Name}.reg"'
    Pop $ExitCode
    Pop $Output
    ${If} $ExitCode != "0"
      StrCpy $RegistryRestoreFailed "1"
    ${EndIf}
  ${Else}
    StrCpy $2 1
    ${If} ${RunningX64}
      StrCpy $2 0x101
    ${EndIf}
    System::Call 'advapi32::RegOpenKeyEx(p 0x80000001, t "${Key}", i 0, i $2, *p.r1) i.r0'
    ${If} $0 == "0"
      System::Call 'advapi32::RegCloseKey(p $1)'
    ${EndIf}
    ${If} $0 != "2"
    ${AndIf} $0 != "3"
      StrCpy $RegistryRestoreFailed "1"
    ${EndIf}
  ${EndIf}
!macroend

!define MUI_ABORTWARNING
!define MUI_WELCOMEPAGE_TEXT "기존 GSCode 설치를 자동으로 확인하고 있습니다. 잠시 기다려 주세요."
!define MUI_PAGE_CUSTOMFUNCTION_SHOW ShowWelcome
!insertmacro MUI_PAGE_WELCOME
Page custom MaintenancePage MaintenanceLeave
!define MUI_PAGE_CUSTOMFUNCTION_PRE PrepareComponents
!define MUI_PAGE_CUSTOMFUNCTION_LEAVE CheckSelection
!insertmacro MUI_PAGE_COMPONENTS
!define MUI_PAGE_CUSTOMFUNCTION_SHOW ShowProgress
!insertmacro MUI_PAGE_INSTFILES
!define MUI_FINISHPAGE_TEXT "선택한 프로그램과 GSCode 연결 설정을 준비했습니다.$\r$\n$\r$\n열려 있는 AI 앱을 완전히 종료한 뒤 포털에서 설치 여부 확인과 기획 시작을 진행하세요. 로그인·연결 동의가 필요할 수 있습니다."
!define MUI_PAGE_CUSTOMFUNCTION_SHOW ShowFinish
!insertmacro MUI_PAGE_FINISH
!insertmacro MUI_UNPAGE_CONFIRM
!insertmacro MUI_UNPAGE_INSTFILES
!insertmacro MUI_LANGUAGE "Korean"

!macro Support Action Arguments
  nsExec::ExecToStack /TIMEOUT=180000 '"$PowerShellPath" -NoProfile -NonInteractive -ExecutionPolicy Bypass -File "$PLUGINSDIR\payload\windows\Setup-Support.ps1" -Action ${Action} ${Arguments}'
  Pop $ExitCode
  Pop $Output
!macroend

; 관리 설정을 바꾸는 후속 단계는 이 진입점과 자원/체크포인트 계약을 함께 사용한다.
!macro ManagedStep Label Action Arguments
  StrCpy $SetupStep "${Label}"
  !insertmacro Support "${Action}" '${Arguments}'
  ${If} $ExitCode != "0"
    Goto install_failed
  ${EndIf}
!macroend

!macro AcquireSetupLock
  System::Call 'kernel32::CreateMutex(p 0, i 0, t "Local\GSCodeSetup") p.r0 ?e'
  Pop $1
  ${If} $0 == 0
  ${OrIf} $1 == 183
    MessageBox MB_OK|MB_ICONSTOP "다른 GSCode 설치·제거 창을 닫은 뒤 다시 실행하세요." /SD IDOK
    SetErrorLevel 1
    Abort
  ${EndIf}
!macroend

!macro RemoveRegistration Key Label
  ClearErrors
  DeleteRegKey HKCU "${Key}"
  ${If} ${Errors}
    ; DeleteRegKey는 이미 없는 키도 오류로 처리한다. 삭제 후 실제 존재 여부를 구분한다.
    StrCpy $2 1
    ${If} ${RunningX64}
      StrCpy $2 0x101
    ${EndIf}
    System::Call 'advapi32::RegOpenKeyEx(p 0x80000001, t "${Key}", i 0, i $2, *p.r1) i.r0'
    ${If} $0 == "0"
      System::Call 'advapi32::RegCloseKey(p $1)'
    ${EndIf}
    ${If} $0 != "2"
    ${AndIf} $0 != "3"
      MessageBox MB_OK|MB_ICONSTOP "${Label} 등록을 제거하지 못했습니다. 열려 있는 GSCode 작업을 마친 뒤 다시 시도하세요. 문제가 계속되면 담당자에게 문의하세요." /SD IDOK
      SetErrorLevel 1
      Abort
    ${EndIf}
    ClearErrors
  ${EndIf}
!macroend

!macro RemoveManagedInstallation IsUninstaller
  ReadRegStr $0 HKCU "${GS_PROTOCOL_KEY}" "GSCodeOwner"
  ${If} $0 != "$INSTDIR"
    MessageBox MB_OK|MB_ICONSTOP "등록된 설치 위치와 달라 제거하지 않았습니다. 현재 GSCode 설치 위치를 확인하세요." /SD IDOK
    SetErrorLevel 1
    Abort
  ${EndIf}
  !insertmacro Support "ValidateRemoval" '-InstallRoot "$INSTDIR"'
  ${If} $ExitCode != "0"
    MessageBox MB_OK|MB_ICONSTOP "설치 위치를 확인하지 못해 제거를 중단했습니다. 담당자에게 문의하세요." /SD IDOK
    SetErrorLevel 1
    Abort
  ${EndIf}
  ClearErrors
  !include "uninstall.nsh"
  ${If} ${Errors}
    MessageBox MB_OK|MB_ICONSTOP "사용 중인 도우미 파일을 모두 제거하지 못했습니다. GSCode 작업을 마친 뒤 이 설치 파일에서 제거를 다시 진행하세요." /SD IDOK
    SetErrorLevel 1
    Abort
  ${EndIf}
  ClearErrors
  Delete "$INSTDIR\Uninstall.exe"
  !if ${IsUninstaller} == 0
    ${If} ${Errors}
      MessageBox MB_OK|MB_ICONSTOP "제거 프로그램이 사용 중입니다. 다른 GSCode 설치·제거 창을 닫고 다시 진행하세요." /SD IDOK
      SetErrorLevel 1
      Abort
    ${EndIf}
  !endif
  ; _?= 방식으로 자기 자신을 실행한 경우 실행 중 EXE만 남을 수 있다.
  ; 실패 시에도 소유 위치를 확인하고 다시 제거할 수 있도록 실행 주소는 마지막에 지운다.
  !insertmacro RemoveRegistration "${GS_UNINSTALL_KEY}" "Windows 제거 목록"
  !insertmacro RemoveRegistration "${GS_PROTOCOL_KEY}" "GSCode 실행 주소"
  ; 비어 있는 폴더만 정리한다. 사용자 파일이 있는 폴더는 그대로 둔다.
  RMDir "$INSTDIR\windows"
  RMDir "$INSTDIR\plugins"
  RMDir "$INSTDIR"
  SetErrorLevel 0
!macroend

!macro CheckTool Tool Label
  Call Probe
  ReadINIStr $0 "$PLUGINSDIR\status.ini" "tools" "${Tool}"
  ${If} $0 != "detected"
    MessageBox MB_OK|MB_ICONSTOP "${Label} 설치 후 실행 파일을 확인하지 못했습니다. 설치·회사 PC 정책·재시작 여부를 확인한 뒤 다시 실행하세요." /SD IDOK
    SetErrorLevel 1
    Abort
  ${EndIf}
!macroend

!macro InstallWinget Id Label
  Call RequireWinget
  DetailPrint "${Label} 공식 설치를 실행합니다. 설치·동의 화면이 나오면 진행하세요."
  nsExec::ExecToStack '"$WingetPath" install --id ${Id} --exact --source winget --scope user --interactive --no-upgrade'
  Pop $ExitCode
  Pop $Output
  ${If} $ExitCode == "3010"
    SetRebootFlag true
    MessageBox MB_OK|MB_ICONINFORMATION "${Label} 설치 후 Windows 재시작이 필요합니다. 재시작한 뒤 이 설치 파일을 다시 실행하세요." /SD IDOK
    SetErrorLevel 3010
    Abort
  ${ElseIf} $ExitCode != "0"
    MessageBox MB_OK|MB_ICONSTOP "${Label} 설치가 취소되었거나 완료되지 않았습니다. 기존 설치는 유지됩니다. 설치 화면과 회사 PC 정책을 확인한 뒤 다시 실행하세요." /SD IDOK
    SetErrorLevel 1
    Abort
  ${EndIf}
!macroend

Section "!GSCode 시작 도우미 (필수)" SecCore
  SectionIn RO
  ${If} $SetupMode == "remove"
    DetailPrint "GSCode 시작 도우미를 제거합니다. 사용자 작업과 외부 프로그램은 유지됩니다."
    !insertmacro RemoveManagedInstallation 0
    Goto core_done
  ${EndIf}
  Call CheckSelection
  Call CheckConnection
core_done:
SectionEnd

Section "!WSL2 (필수 · 관리자 권한 필요)" SecWsl
  SectionIn RO
  StrCmp $SetupMode "remove" wsl_done
  DetailPrint "WSL2를 확인합니다. 필요한 경우 Windows 관리자 권한 동의를 요청합니다."
  ; 다운로드는 자체 제한 시간으로 관리한다. 일반 조회의 3분 제한을 적용하지 않는다.
  nsExec::ExecToStack '"$PowerShellPath" -NoProfile -NonInteractive -ExecutionPolicy Bypass -File "$PLUGINSDIR\payload\windows\Setup-Support.ps1" -Action PrepareWsl'
  Pop $ExitCode
  Pop $Output
  ${If} $ExitCode == "3010"
    MessageBox MB_OK|MB_ICONINFORMATION "WSL2 준비 후 Windows 재시작이 필요합니다.$\r$\n$\r$\n작업을 저장하고 Windows를 재시작한 뒤 이 설치 파일을 다시 실행하세요. 기존 WSL 배포판·Docker 데이터와 AI 연결 설정은 유지됩니다." /SD IDOK
    SetErrorLevel 3010
    Abort
  ${ElseIf} $ExitCode == "1223"
    MessageBox MB_OK|MB_ICONEXCLAMATION "WSL2 설치를 위한 관리자 권한 요청이 취소되었습니다. 설치를 다시 실행해 권한을 허용하거나 PC 관리자에게 문의하세요." /SD IDOK
    SetErrorLevel 1223
    Abort
  ${ElseIf} $ExitCode != "0"
    MessageBox MB_OK|MB_ICONSTOP "WSL2를 준비하지 못했습니다. 지원되는 64비트 Windows, 가상화 활성화, 관리자 권한과 인터넷 연결을 확인하세요. 다른 설치가 진행 중이면 완료 후 다시 실행하세요." /SD IDOK
    SetErrorLevel 1
    Abort
  ${EndIf}
  Call Probe
  ReadINIStr $0 "$PLUGINSDIR\status.ini" "tools" "wsl"
  ${If} $0 != "ready"
    MessageBox MB_OK|MB_ICONSTOP "WSL2 설치 후 준비 상태를 확인하지 못했습니다. Windows 재시작 및 PC 정책을 확인한 뒤 다시 실행하세요." /SD IDOK
    SetErrorLevel 1
    Abort
  ${EndIf}
wsl_done:
SectionEnd

Section "!Docker Desktop (필수 · WSL2)" SecDocker
  SectionIn RO
  StrCmp $SetupMode "remove" docker_done
  ReadINIStr $0 "$PLUGINSDIR\status.ini" "tools" "docker"
  ${If} $0 == "notDetected"
    !insertmacro InstallWinget "Docker.DockerDesktop" "Docker Desktop"
  ${EndIf}
  !insertmacro CheckTool "docker" "Docker Desktop"
  ReadINIStr $0 "$PLUGINSDIR\status.ini" "tools" "dockerEngine"
  ${If} $0 != "running"
    !insertmacro Support "StartDocker" ''
    ${If} $ExitCode != "0"
      MessageBox MB_OK|MB_ICONSTOP "Docker Desktop을 실행하지 못했습니다. 설치 상태와 PC 실행 정책을 확인한 뒤 다시 실행하세요." /SD IDOK
      SetErrorLevel 1
      Abort
    ${EndIf}
docker_wait:
    MessageBox MB_OKCANCEL|MB_ICONINFORMATION "Docker Desktop에서 이용 조건을 확인하고 WSL2 기반 Linux 엔진을 시작하세요. Settings → General의 Use the WSL 2 based engine을 사용합니다.$\r$\n$\r$\n엔진이 시작되면 확인을 누르세요. Windows 재시작이 필요하면 취소한 뒤 재시작하고 이 설치 파일을 다시 실행하세요." /SD IDCANCEL IDOK +3
    SetErrorLevel 1
    Abort
    Call Probe
    ReadINIStr $0 "$PLUGINSDIR\status.ini" "tools" "dockerEngine"
    ${If} $0 != "running"
      MessageBox MB_RETRYCANCEL|MB_ICONEXCLAMATION "이 PC의 Docker Desktop WSL2 Linux 엔진을 아직 확인하지 못했습니다. Docker 화면의 안내를 마친 뒤 다시 시도하세요." /SD IDCANCEL IDRETRY docker_wait
      SetErrorLevel 1
      Abort
    ${EndIf}
  ${EndIf}
docker_done:
SectionEnd

Section "!Git (필수)" SecGit
  SectionIn RO
  StrCmp $SetupMode "remove" git_done
  ReadINIStr $0 "$PLUGINSDIR\status.ini" "tools" "git"
  ${If} $0 == "notDetected"
    !insertmacro InstallWinget "Git.Git" "Git"
  ${ElseIf} $0 == "unknown"
    MessageBox MB_OK|MB_ICONSTOP "Git 설치 상태를 확인하지 못했습니다. 기존 프로그램 실행 권한을 확인하세요." /SD IDOK
    SetErrorLevel 1
    Abort
  ${EndIf}
  !insertmacro CheckTool "git" "Git"
git_done:
SectionEnd

Section "Codex (데스크톱 앱 + CLI)" SecCodex
  StrCmp $SetupMode "remove" codex_done
  ReadINIStr $0 "$PLUGINSDIR\status.ini" "tools" "codexCli"
  ${If} $0 == "notDetected"
    DetailPrint "Codex CLI 공식 설치 파일과 게시자 서명을 확인합니다."
    !insertmacro Support "DownloadCodex" '-ResultPath "$PLUGINSDIR\codex-install.ps1"'
    ${If} $ExitCode != "0"
      MessageBox MB_OK|MB_ICONSTOP "Codex 공식 설치 파일을 검증하지 못해 실행하지 않았습니다. 인터넷 연결과 회사 PC 정책을 확인하세요." /SD IDOK
      SetErrorLevel 1
      Abort
    ${EndIf}
    System::Call 'kernel32::SetEnvironmentVariable(t "CODEX_NON_INTERACTIVE", t "1")'
    nsExec::ExecToStack '"$PowerShellPath" -NoProfile -NonInteractive -ExecutionPolicy RemoteSigned -File "$PLUGINSDIR\codex-install.ps1" -Release 0.163.0'
    Pop $ExitCode
    Pop $Output
    ${If} $ExitCode != "0"
      MessageBox MB_OK|MB_ICONSTOP "Codex CLI 설치를 완료하지 못했습니다. 설치 파일을 다시 실행하세요." /SD IDOK
      SetErrorLevel 1
      Abort
    ${EndIf}
  ${EndIf}
  !insertmacro CheckTool "codexCli" "Codex CLI"
  ReadINIStr $0 "$PLUGINSDIR\status.ini" "tools" "codexDesktop"
  ${If} $0 == "notDetected"
    ExecShell "open" "ms-windows-store://pdp/?ProductId=9PLM9XGG6VKS"
codex_desktop_wait:
    MessageBox MB_OKCANCEL|MB_ICONINFORMATION "열린 Microsoft Store에서 Codex 앱을 설치하세요. 앱 이름이 ChatGPT로 표시될 수 있습니다.$\r$\n$\r$\n설치를 마친 뒤 확인을 누르면 설치 상태를 다시 확인합니다." /SD IDCANCEL IDOK +3
    SetErrorLevel 1
    Abort
    Call Probe
    ReadINIStr $0 "$PLUGINSDIR\status.ini" "tools" "codexDesktop"
    ${If} $0 != "detected"
      MessageBox MB_RETRYCANCEL|MB_ICONEXCLAMATION "Codex 앱을 아직 확인하지 못했습니다. Store 설치를 마친 뒤 다시 시도하세요." /SD IDCANCEL IDRETRY codex_desktop_wait
      SetErrorLevel 1
      Abort
    ${EndIf}
  ${EndIf}
  !insertmacro CheckTool "codexDesktop" "Codex 데스크톱 앱"
codex_done:
SectionEnd

Section "Claude (데스크톱 앱 + CLI)" SecClaude
  StrCmp $SetupMode "remove" claude_done
  ReadINIStr $0 "$PLUGINSDIR\status.ini" "tools" "claudeCli"
  ${If} $0 == "notDetected"
    !insertmacro InstallWinget "Anthropic.ClaudeCode" "Claude Code CLI"
  ${EndIf}
  !insertmacro CheckTool "claudeCli" "Claude Code CLI"
  ReadINIStr $0 "$PLUGINSDIR\status.ini" "tools" "claudeDesktop"
  ${If} $0 == "notDetected"
    !insertmacro InstallWinget "Anthropic.Claude" "Claude 데스크톱 앱"
  ${EndIf}
  !insertmacro CheckTool "claudeDesktop" "Claude 데스크톱 앱"
claude_done:
SectionEnd


Section "-GSCode 연결 설정"
  StrCmp $SetupMode "remove" setup_done
  StrCpy $RegistrationTouched "0"
  !insertmacro BackupRegistration "${GS_PROTOCOL_KEY}" "protocol"
  !insertmacro BackupRegistration "${GS_UNINSTALL_KEY}" "uninstall"
  StrCpy $SetupStep "도우미 파일 설치"
  ClearErrors
  !include "backup.nsh"
  !insertmacro Support "BeginConnection" '-InstallRoot "$INSTDIR" -Clients "$SelectedClients" -Transaction "$PLUGINSDIR\ai-backup" -ResultPath "$PLUGINSDIR\connection.ini" $ConnectionChangeArgs'
  ${If} $ExitCode != "0"
    MessageBox MB_OK|MB_ICONSTOP "$Output" /SD IDOK
    Goto backup_failed
  ${EndIf}
  !include "install.nsh"
  StrCpy $SelectedClients ""
  ${If} ${SectionIsSelected} ${SecCodex}
    DetailPrint "Codex의 GSCode 플러그인·연결 설정을 등록합니다."
    !insertmacro ManagedStep "Codex 연결 설정" "Configure" '-InstallRoot "$INSTDIR" -Client codex -Transaction "$PLUGINSDIR\ai-backup"'
    StrCpy $SelectedClients "codex"
  ${EndIf}
  ${If} ${SectionIsSelected} ${SecClaude}
    DetailPrint "Claude의 GSCode 플러그인·연결 설정을 등록합니다."
    !insertmacro ManagedStep "Claude 연결 설정" "Configure" '-InstallRoot "$INSTDIR" -Client claude -Transaction "$PLUGINSDIR\ai-backup"'
    ${If} $SelectedClients == ""
      StrCpy $SelectedClients "claude"
    ${Else}
      StrCpy $SelectedClients "$SelectedClients,claude"
    ${EndIf}
  ${EndIf}
  SetOutPath "$INSTDIR"
  StrCpy $SetupStep "제거 프로그램 생성"
  WriteUninstaller "$INSTDIR\Uninstall.exe"
  IfErrors install_failed
  !insertmacro ManagedStep "설치 정보 기록" "Record" '-InstallRoot "$INSTDIR" -Clients "$SelectedClients"'
  StrCpy $SetupStep "Windows 실행 주소 등록"
  StrCpy $RegistrationTouched "1"
  ClearErrors
  WriteRegStr HKCU "${GS_PROTOCOL_KEY}" "" "URL:GSCode"
  WriteRegStr HKCU "${GS_PROTOCOL_KEY}" "URL Protocol" ""
  WriteRegStr HKCU "${GS_PROTOCOL_KEY}" "GSCodeOwner" "$INSTDIR"
  ; Sysnative는 32비트 설치기의 내부 호출에만 쓴다. 외부 64비트 셸에는 실제 경로를 등록한다.
  WriteRegStr HKCU "${GS_PROTOCOL_KEY}\shell\open\command" "" '"$WINDIR\System32\WindowsPowerShell\v1.0\powershell.exe" -NoProfile -WindowStyle Hidden -ExecutionPolicy Bypass -File "$INSTDIR\windows\Open-Uri.ps1" "%1"'
  WriteRegStr HKCU "${GS_UNINSTALL_KEY}" "DisplayName" "GSCode 시작 도우미"
  WriteRegStr HKCU "${GS_UNINSTALL_KEY}" "DisplayVersion" "${GS_VERSION}"
  WriteRegStr HKCU "${GS_UNINSTALL_KEY}" "DisplayIcon" "$INSTDIR\Uninstall.exe,0"
  WriteRegStr HKCU "${GS_UNINSTALL_KEY}" "InstallLocation" "$INSTDIR"
  WriteRegStr HKCU "${GS_UNINSTALL_KEY}" "UninstallString" '"$INSTDIR\Uninstall.exe"'
  WriteRegDWORD HKCU "${GS_UNINSTALL_KEY}" "NoModify" 1
  WriteRegDWORD HKCU "${GS_UNINSTALL_KEY}" "NoRepair" 1
  IfErrors install_failed
  SetErrorLevel 0
  Goto setup_done
backup_failed:
  MessageBox MB_OK|MB_ICONSTOP "기존 도우미 파일을 보존하지 못해 설치를 중단했습니다. 기존 파일은 변경하지 않았습니다." /SD IDOK
  SetErrorLevel 1
  Abort
install_failed:
  StrCpy $AiRestoreFailed "0"
  StrCpy $ConnectionError "$Output"
  !insertmacro Support "RollbackConnection" '-Transaction "$PLUGINSDIR\ai-backup"'
  ${If} $ExitCode != "0"
    ClearErrors
    CreateDirectory "${GS_RECOVERY_ROOT}"
    ${GetFileName} "$PLUGINSDIR" $0
    CreateDirectory "${GS_RECOVERY_ROOT}\$0"
    CopyFiles /SILENT "$PLUGINSDIR\ai-backup" "${GS_RECOVERY_ROOT}\$0"
    ${If} ${Errors}
      MessageBox MB_OK|MB_ICONSTOP "복구 백업을 보존하지 못했습니다. 현재 도우미와 AI 설정을 유지했습니다. 설치 창을 닫기 전에 담당자에게 복구를 요청하세요." /SD IDOK
    ${Else}
      MessageBox MB_OK|MB_ICONSTOP "$Output$\r$\nAI 설정 자동 복원을 중단했습니다. 현재 도우미 파일과 AI 설정을 유지했습니다. GSCode-Recovery의 백업 복원을 담당자에게 요청하세요." /SD IDOK
    ${EndIf}
    StrCpy $AiRestoreFailed "1"
    Goto restore_registration
  ${EndIf}
  !include "restore.nsh"
  ${If} ${Errors}
    MessageBox MB_OK|MB_ICONSTOP "도우미 파일을 모두 복원하지 못했습니다. 파일 사용·쓰기 권한을 확인한 뒤 담당자에게 복구를 요청하세요." /SD IDOK
  ${EndIf}
restore_registration:
  ${If} $RegistrationTouched == "1"
    StrCpy $RegistryRestoreFailed "0"
    !insertmacro RestoreRegistration "${GS_PROTOCOL_KEY}" "protocol"
    !insertmacro RestoreRegistration "${GS_UNINSTALL_KEY}" "uninstall"
    ${If} $RegistryRestoreFailed == "1"
      MessageBox MB_OK|MB_ICONSTOP "Windows 연결·제거 등록을 이전 상태로 복원하지 못했습니다. 담당자에게 문의하세요." /SD IDOK
    ${EndIf}
  ${EndIf}
  ${If} $AiRestoreFailed == "0"
    MessageBox MB_OK|MB_ICONSTOP "$SetupStep 단계에서 설치를 완료하지 못해 이전 상태 복원을 시도했습니다.$\r$\n$\r$\n$ConnectionError$\r$\nAI 앱을 닫고 해당 단계의 CLI 버전·쓰기 권한·마켓 경로를 확인한 뒤 다시 실행하세요. 이미 설치한 외부 프로그램과 사용자 작업 폴더는 유지됩니다." /SD IDOK
  ${EndIf}
  SetErrorLevel 1
  Abort
setup_done:
SectionEnd

Function CheckConnection
  StrCpy $SelectedClients ""
  ${If} ${SectionIsSelected} ${SecCodex}
    StrCpy $SelectedClients "codex"
  ${EndIf}
  ${If} ${SectionIsSelected} ${SecClaude}
    ${If} $SelectedClients == ""
      StrCpy $SelectedClients "claude"
    ${Else}
      StrCpy $SelectedClients "$SelectedClients,claude"
    ${EndIf}
  ${EndIf}
  !insertmacro Support "ConnectionPlan" '-InstallRoot "$INSTDIR" -Clients "$SelectedClients" -ResultPath "$PLUGINSDIR\connection.ini"'
  ${If} $ExitCode != "0"
    MessageBox MB_OK|MB_ICONSTOP "$Output" /SD IDOK
    SetErrorLevel 1
    Abort
  ${EndIf}
  StrCpy $ConnectionChangeArgs ""
  ReadINIStr $0 "$PLUGINSDIR\connection.ini" "connection" "required"
  ${If} $0 == "1"
    ReadINIStr $1 "$PLUGINSDIR\connection.ini" "connection" "previous"
    ReadINIStr $2 "$PLUGINSDIR\connection.ini" "connection" "next"
    DetailPrint "GSCode 연결을 설치 파일의 서버 설정으로 업데이트합니다."
    DetailPrint "기존 연결: $1"
    DetailPrint "새 연결: $2"
    StrCpy $ConnectionChangeArgs "-AllowConnectionChange"
  ${EndIf}
  !insertmacro Support "ValidateTarget" '-InstallRoot "$INSTDIR" $ConnectionChangeArgs'
  ${If} $ExitCode != "0"
    MessageBox MB_OK|MB_ICONSTOP "$Output" /SD IDOK
    SetErrorLevel 1
    Abort
  ${EndIf}
FunctionEnd

Function .onInit
  !insertmacro AcquireSetupLock
  SetShellVarContext current
  StrCpy $RegistryTool "$SYSDIR\reg.exe"
  ${If} ${RunningX64}
    SetRegView 64
    StrCpy $RegistryTool "$WINDIR\Sysnative\reg.exe"
    StrCpy $PowerShellPath "$WINDIR\Sysnative\WindowsPowerShell\v1.0\powershell.exe"
  ${Else}
    StrCpy $PowerShellPath "$SYSDIR\WindowsPowerShell\v1.0\powershell.exe"
  ${EndIf}
  InitPluginsDir
  SetOutPath "$PLUGINSDIR\payload"
  File /r "${GS_PAYLOAD_GLOB}"
  ${GetParameters} $0
  ${GetOptions} $0 "/MAINTENANCE=" $RequestedMode
  ${If} $RequestedMode != ""
  ${AndIf} $RequestedMode != "repair"
  ${AndIf} $RequestedMode != "remove"
    SetErrorLevel 1
    Abort
  ${EndIf}
  ${If} ${Silent}
    Call PrepareSetup
    ${If} $SetupMode != "remove"
      Call Probe
    ${EndIf}
  ${EndIf}
FunctionEnd

Function PrepareSetup
  StrCpy $InstallationState ""
  !insertmacro Support "Inspect" '-InstallRoot "$INSTDIR" -ResultPath "$PLUGINSDIR\installation.ini"'
  ${If} $ExitCode != "0"
    MessageBox MB_OK|MB_ICONSTOP "기존 설치를 확인하지 못했습니다. 미설치로 처리하지 않았습니다. 설치 위치와 PC 실행 정책을 확인한 뒤 다시 실행하세요." /SD IDOK
    SetErrorLevel 1
    Abort
  ${EndIf}
  ReadINIStr $InstallationState "$PLUGINSDIR\installation.ini" "installation" "state"
  ReadINIStr $InstalledVersion "$PLUGINSDIR\installation.ini" "installation" "version"
  ReadINIStr $InstalledClients "$PLUGINSDIR\installation.ini" "installation" "clients"
  ${If} $InstallationState == "absent"
    StrCpy $SetupMode "install"
    ${If} $RequestedMode == "remove"
      SetErrorLevel 1
      Abort
    ${EndIf}
  ${ElseIf} $InstallationState == "installed"
  ${OrIf} $InstallationState == "damaged"
    StrCpy $SetupMode "repair"
    ${If} $RequestedMode == "remove"
      StrCpy $SetupMode "remove"
    ${EndIf}
  ${Else}
    MessageBox MB_OK|MB_ICONSTOP "설치 확인 결과를 읽지 못했습니다. 설치 파일을 다시 내려받아 실행하세요." /SD IDOK
    SetErrorLevel 1
    Abort
  ${EndIf}
  ${If} $InstalledClients != ""
    !insertmacro UnselectSection ${SecCodex}
    !insertmacro UnselectSection ${SecClaude}
    ${If} $InstalledClients == "codex"
    ${OrIf} $InstalledClients == "claude,codex"
      !insertmacro SelectSection ${SecCodex}
    ${EndIf}
    ${If} $InstalledClients == "claude"
    ${OrIf} $InstalledClients == "claude,codex"
      !insertmacro SelectSection ${SecClaude}
    ${EndIf}
  ${EndIf}
FunctionEnd

Function ShowWelcome
  GetDlgItem $0 $HWNDPARENT 1
  EnableWindow $0 0
  ${NSD_CreateTimer} InspectOnWelcome 100
FunctionEnd

Function InspectOnWelcome
  ${NSD_KillTimer} InspectOnWelcome
  Call PrepareSetup
  ${If} $InstallationState == "absent"
    ${NSD_SetText} $mui.WelcomePage.Text "GSCode 시작 도우미가 설치되어 있지 않습니다.$\r$\n$\r$\n다음을 누르면 설치할 프로그램을 선택합니다. 이미 설치된 Git·AI 도구·Docker는 재사용합니다."
  ${ElseIf} $InstallationState == "installed"
  ${OrIf} $InstallationState == "damaged"
    ${NSD_SetText} $mui.WelcomePage.Text "기존 GSCode 시작 도우미를 확인했습니다.$\r$\n$\r$\n다음을 누르면 복구·업데이트 또는 제거를 선택할 수 있습니다. 사용자 작업 폴더와 외부 프로그램은 유지합니다."
  ${Else}
    ${NSD_SetText} $mui.WelcomePage.Text "기존 설치를 확인하지 못했습니다. 창을 닫고 설치 위치와 PC 실행 정책을 확인한 뒤 다시 실행하세요."
    Return
  ${EndIf}
  GetDlgItem $0 $HWNDPARENT 1
  EnableWindow $0 1
  ; 검사 결과에 맞는 다음 화면으로 이동한다. 프로그램 설치는 항목 선택 후 시작한다.
  System::Call 'user32::PostMessage(p $0, i ${BM_CLICK}, p 0, p 0)'
FunctionEnd

Function MaintenancePage
  ${If} $InstallationState == "absent"
    Abort
  ${EndIf}
  !insertmacro MUI_HEADER_TEXT "GSCode 유지관리" "기존 설치를 확인했습니다. 진행할 작업을 선택하세요."
  nsDialogs::Create 1018
  Pop $MaintenanceDialog
  ${If} $MaintenanceDialog == "error"
    Abort
  ${EndIf}
  ${If} $InstalledVersion == ""
    StrCpy $0 "버전 확인 불가"
  ${Else}
    StrCpy $0 "$InstalledVersion"
  ${EndIf}
  ${NSD_CreateLabel} 0 0 100% 26u "설치된 도우미: $0$\r$\n이 설치 파일: ${GS_VERSION}"
  Pop $0
  ${If} $InstallationState == "damaged"
    ${NSD_CreateLabel} 0 30u 100% 20u "도우미 파일이 누락되었거나 손상되었습니다. 복구할 수 있습니다."
    Pop $0
  ${EndIf}
  ${NSD_CreateRadioButton} 0 56u 100% 14u "복구·업데이트 (권장)"
  Pop $RepairRadio
  ${NSD_CreateLabel} 12u 73u 94% 26u "이 설치 파일의 도우미와 연결 설정을 다시 적용합니다. 다음 화면에서 AI 도구를 추가할 수도 있습니다."
  Pop $0
  ${NSD_CreateRadioButton} 0 106u 100% 14u "GSCode 시작 도우미 제거"
  Pop $RemoveRadio
  ${NSD_CreateLabel} 12u 123u 94% 38u "도우미 파일과 실행 주소 등록을 제거합니다. 프로젝트·PLAN·AI 설정·인증과 Git·Codex·Claude·Docker는 유지합니다."
  Pop $0
  ${If} $SetupMode == "remove"
    ${NSD_Check} $RemoveRadio
  ${Else}
    ${NSD_Check} $RepairRadio
  ${EndIf}
  nsDialogs::Show
FunctionEnd

Function MaintenanceLeave
  ${NSD_GetState} $RemoveRadio $0
  ${If} $0 == ${BST_CHECKED}
    MessageBox MB_YESNO|MB_ICONQUESTION "GSCode 시작 도우미를 제거할까요?$\r$\n$\r$\n프로젝트·PLAN·AI 설정·인증과 외부 프로그램은 유지됩니다." /SD IDNO IDYES +2
    Abort
    StrCpy $SetupMode "remove"
  ${Else}
    StrCpy $SetupMode "repair"
  ${EndIf}
FunctionEnd

Function PrepareComponents
  ${If} $SetupMode == "remove"
    Abort
  ${EndIf}
  Call Probe
  ReadINIStr $0 "$PLUGINSDIR\status.ini" "tools" "wsl"
  ${If} $0 == "ready"
    SectionSetText ${SecWsl} "WSL2 (설치 확인 · 재사용)"
  ${EndIf}
  ReadINIStr $0 "$PLUGINSDIR\status.ini" "tools" "dockerEngine"
  ${If} $0 == "running"
    SectionSetText ${SecDocker} "Docker Desktop (WSL2 Linux 엔진 확인 · 재사용)"
  ${EndIf}
  ReadINIStr $0 "$PLUGINSDIR\status.ini" "tools" "git"
  ${If} $0 == "detected"
    SectionSetText ${SecGit} "Git (설치 확인 · 재사용)"
  ${EndIf}
  ReadINIStr $0 "$PLUGINSDIR\status.ini" "tools" "codexCli"
  ReadINIStr $1 "$PLUGINSDIR\status.ini" "tools" "codexDesktop"
  ${If} $0 == "detected"
  ${AndIf} $1 == "detected"
    SectionSetText ${SecCodex} "Codex (설치 확인 · 재사용)"
  ${EndIf}
  ReadINIStr $0 "$PLUGINSDIR\status.ini" "tools" "claudeCli"
  ReadINIStr $1 "$PLUGINSDIR\status.ini" "tools" "claudeDesktop"
  ${If} $0 == "detected"
  ${AndIf} $1 == "detected"
    SectionSetText ${SecClaude} "Claude (설치 확인 · 재사용)"
  ${EndIf}
FunctionEnd

Function ShowFinish
  ${If} $SetupMode == "remove"
    ${NSD_SetText} $mui.FinishPage.Title "GSCode 제거 완료"
    ${NSD_SetText} $mui.FinishPage.Text "GSCode 시작 도우미를 제거했습니다.$\r$\n$\r$\n프로젝트·PLAN·AI 설정·인증과 외부 프로그램은 유지했습니다. 다시 사용하려면 이 설치 파일을 실행하세요."
  ${EndIf}
FunctionEnd

Function ShowProgress
  ${If} $SetupMode == "remove"
    !insertmacro MUI_HEADER_TEXT "GSCode 제거 중" "시작 도우미 파일과 실행 주소 등록을 제거합니다."
  ${ElseIf} $SetupMode == "repair"
    !insertmacro MUI_HEADER_TEXT "GSCode 복구·업데이트 중" "필요한 프로그램을 확인하고 도우미와 연결 설정을 다시 적용합니다."
  ${EndIf}
FunctionEnd

Function Probe
  !insertmacro Support "Probe" '-ResultPath "$PLUGINSDIR\status.ini"'
  ${If} $ExitCode != "0"
    MessageBox MB_OK|MB_ICONSTOP "프로그램 설치 상태를 확인하지 못했습니다. PC 실행 정책을 확인한 뒤 다시 실행하세요." /SD IDOK
    SetErrorLevel 1
    Abort
  ${EndIf}
FunctionEnd

Function RequireWinget
  Call Probe
  ReadINIStr $WingetPath "$PLUGINSDIR\status.ini" "tools" "wingetPath"
  ${If} $WingetPath == ""
    ExecShell "open" "https://aka.ms/getwinget"
    MessageBox MB_OKCANCEL|MB_ICONINFORMATION "열린 공식 안내에서 Windows 앱 설치 관리자를 설치한 뒤 확인을 누르세요." /SD IDCANCEL IDOK +3
    SetErrorLevel 1
    Abort
    Call Probe
    ReadINIStr $WingetPath "$PLUGINSDIR\status.ini" "tools" "wingetPath"
    ${If} $WingetPath == ""
      MessageBox MB_OK|MB_ICONSTOP "Windows 앱 설치 관리자를 확인하지 못했습니다. 설치를 마친 뒤 이 설치 파일을 다시 실행하세요." /SD IDOK
      SetErrorLevel 1
      Abort
    ${EndIf}
  ${EndIf}
FunctionEnd

Function CheckSelection
  ${IfNot} ${SectionIsSelected} ${SecCodex}
  ${AndIfNot} ${SectionIsSelected} ${SecClaude}
    MessageBox MB_OK|MB_ICONEXCLAMATION "Codex와 Claude 중 하나 이상을 선택하세요. 두 도구를 함께 선택할 수도 있습니다." /SD IDOK
    Abort
  ${EndIf}
FunctionEnd

Section "Uninstall"
  !insertmacro RemoveManagedInstallation 1
SectionEnd

Function un.onInit
  !insertmacro AcquireSetupLock
  SetShellVarContext current
  ${If} ${RunningX64}
    SetRegView 64
    StrCpy $PowerShellPath "$WINDIR\Sysnative\WindowsPowerShell\v1.0\powershell.exe"
  ${Else}
    StrCpy $PowerShellPath "$SYSDIR\WindowsPowerShell\v1.0\powershell.exe"
  ${EndIf}
  InitPluginsDir
  SetOutPath "$PLUGINSDIR\payload"
  File /r "${GS_PAYLOAD_GLOB}"
FunctionEnd
