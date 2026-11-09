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
!ifndef GS_RESUME_ROOT
  !define GS_RESUME_ROOT "$LOCALAPPDATA\GSCode-SetupResume"
!endif
!ifndef GS_RUNONCE_KEY
  !define GS_RUNONCE_KEY "Software\Microsoft\Windows\CurrentVersion\RunOnce"
!endif
!ifndef GS_RESUME_SHORTCUT
  !define GS_RESUME_SHORTCUT "$DESKTOP\GSCode 설치 계속.lnk"
!endif
!define GS_RUNONCE_VALUE "GSCodeSetupResume"
; NSIS 외부 대화상자의 WM_NOTIFY_OUTER_NEXT 페이지 이동 메시지.
!define GS_OUTER_NEXT 0x408
!ifndef GS_SETUP_MUTEX
  !define GS_SETUP_MUTEX "Local\GSCodeSetup"
!endif
!ifndef GS_PREREQUISITE_WAIT_MS
  !define GS_PREREQUISITE_WAIT_MS 300000
!endif
!ifndef GS_PREREQUISITE_POLL_MS
  !define GS_PREREQUISITE_POLL_MS 2000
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
Var Resuming
Var ResumeClients
Var ResumeCommand
Var WaitStarted
Var WaitElapsed
Var RuntimeRebootRequired
Var SetupRestartPending
Var ProgressFinishTitle
Var ProgressFinishText
Var SetupFailed
Var FailureMessage
Var FailureCode
Var FailureDialog

!macro ReportFailure Message
  ${If} $FailureMessage == ""
    StrCpy $FailureMessage "${Message}"
  ${Else}
    StrCpy $FailureMessage "$FailureMessage$\r$\n$\r$\n${Message}"
  ${EndIf}
  DetailPrint "${Message}"
!macroend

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

!macro ClearPendingResume
  DeleteRegValue HKCU "${GS_RUNONCE_KEY}" "${GS_RUNONCE_VALUE}"
  ${If} ${FileExists} "${GS_RESUME_ROOT}\resume.json"
  ${OrIf} ${FileExists} "${GS_RESUME_ROOT}\GSCode-Setup.exe"
    !insertmacro Support "ClearResume" '-ResumeRoot "${GS_RESUME_ROOT}" -ShortcutPath "${GS_RESUME_SHORTCUT}"'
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

!define MUI_CUSTOMFUNCTION_ABORT ConfirmSetupAbort
!define MUI_WELCOMEPAGE_TEXT "기존 GSCode 설치를 자동으로 확인하고 있습니다. 잠시 기다려 주세요."
!define MUI_PAGE_CUSTOMFUNCTION_SHOW ShowWelcome
!insertmacro MUI_PAGE_WELCOME
Page custom MaintenancePage MaintenanceLeave
!define MUI_PAGE_CUSTOMFUNCTION_PRE PrepareComponents
!define MUI_PAGE_CUSTOMFUNCTION_SHOW ShowComponents
!define MUI_PAGE_CUSTOMFUNCTION_LEAVE CheckSelection
!insertmacro MUI_PAGE_COMPONENTS
!define MUI_PAGE_CUSTOMFUNCTION_PRE PrepareProgress
!define MUI_PAGE_CUSTOMFUNCTION_SHOW ShowProgress
!define MUI_PAGE_CUSTOMFUNCTION_LEAVE FinishProgress
!define MUI_INSTFILESPAGE_FINISHHEADER_TEXT "$ProgressFinishTitle"
!define MUI_INSTFILESPAGE_FINISHHEADER_SUBTEXT "$ProgressFinishText"
!insertmacro MUI_PAGE_INSTFILES
Page custom FailurePage FailureLeave
!define MUI_FINISHPAGE_REBOOTLATER_DEFAULT
!define MUI_FINISHPAGE_TEXT_LARGE
!define MUI_FINISHPAGE_TEXT_REBOOTNOW "작업을 저장했습니다. 지금 다시 시작합니다."
!define MUI_FINISHPAGE_TEXT_REBOOTLATER "나중에 직접 다시 시작합니다."
!define MUI_FINISHPAGE_TEXT "선택한 프로그램과 GSCode 연결 설정을 준비했습니다.$\r$\n$\r$\n열려 있는 AI 앱을 완전히 종료하고 포털을 새로고침한 뒤 설치 여부 확인과 기획 시작을 진행하세요. 로그인·연결 동의가 필요할 수 있습니다."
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
  System::Call 'kernel32::CreateMutex(p 0, i 0, t "${GS_SETUP_MUTEX}") p.r0 ?e'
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
  !insertmacro ClearPendingResume
  ; 비어 있는 폴더만 정리한다. 사용자 파일이 있는 폴더는 그대로 둔다.
  Delete "${GS_RESUME_ROOT}\git-identity.json"
  RMDir "$INSTDIR\windows"
  RMDir "$INSTDIR\plugins"
  RMDir "$INSTDIR"
  SetErrorLevel 0
!macroend

!macro CheckTool Tool Label
  Call Probe
  ReadINIStr $0 "$PLUGINSDIR\status.ini" "tools" "${Tool}"
  ${If} $0 != "detected"
    !if "${Tool}" == "docker"
      !insertmacro ClearPendingResume
    !endif
    !insertmacro ReportFailure "${Label} 설치 후 실행 파일을 확인하지 못했습니다. 설치·회사 PC 정책·재시작 여부를 확인한 뒤 다시 실행하세요."
    SetErrorLevel 1
    Abort
  ${EndIf}
!macroend

!macro InstallWinget Id Label Scope InstallerArgs
  Call RequireWinget
  !if "${Id}" == "Docker.DockerDesktop"
    ; 공식 설치기가 먼저 Windows를 재시작할 수 있어 실행 전에 재개를 등록한다.
    Call RegisterResume
    ${If} $ExitCode != "0"
      !insertmacro ReportFailure "$Output$\r$\nDocker 설치 후 이어가기를 준비하지 못해 설치를 시작하지 않았습니다."
      SetErrorLevel 1
      Abort
    ${EndIf}
    DetailPrint "Docker 설치 중 재부팅해도 같은 계정으로 로그인하면 GSCode 설치기가 다시 열립니다."
  !endif
  !if "${Id}" == "Git.Git"
    DetailPrint "Git을 기본 설정으로 자동 설치합니다."
    nsExec::ExecToStack '"$WingetPath" install --id ${Id} --exact --source winget --scope ${Scope} --silent --no-upgrade ${InstallerArgs}'
  !else if "${Id}" == "Docker.DockerDesktop"
    DetailPrint "Docker Desktop을 자동 설치합니다. 이용 조건은 앱 첫 실행에서 확인합니다."
    ; --quiet로 외부 설치기의 Close and restart 화면을 생략한다. 약관은 자동 승인하지 않는다.
    nsExec::ExecToStack '"$WingetPath" install --id ${Id} --exact --source winget --scope ${Scope} --silent --no-upgrade ${InstallerArgs}'
  !else
    DetailPrint "${Label} 공식 설치를 실행합니다. 설치·동의 화면이 나오면 진행하세요."
    nsExec::ExecToStack '"$WingetPath" install --id ${Id} --exact --source winget --scope ${Scope} --interactive --no-upgrade ${InstallerArgs}'
  !endif
  Pop $ExitCode
  Pop $Output
  ${If} $ExitCode == "3010"
  ${OrIf} $ExitCode == "-1978334967"
  ${OrIf} $ExitCode == "2316632329"
  ${OrIf} $ExitCode == "-1978334966"
  ${OrIf} $ExitCode == "2316632330"
    ; WinGet의 reboot-required HRESULT도 원본 설치기의 3010과 같이 처리한다.
    SetRebootFlag true
  !if "${Id}" == "Docker.DockerDesktop"
    StrCpy $RuntimeRebootRequired "1"
  !else
    Call RequestRestart
  !endif
  !if "${Id}" == "Docker.DockerDesktop"
  ${ElseIf} $ExitCode == "1641"
  ${OrIf} $ExitCode == "-1978334965"
  ${OrIf} $ExitCode == "2316632331"
    ; 외부 설치기가 이미 재부팅을 시작했다. Docker는 실행 전에 등록을 마쳤다.
    SetErrorLevel 1641
    Abort
  !endif
  ${ElseIf} $ExitCode == "-1978335216"
  ${OrIf} $ExitCode == "2316632080"
    !insertmacro ReportFailure "${Label}에 맞는 설치 파일을 찾지 못했습니다 (0x8A150010). 설치 범위·지원 Windows·CPU 종류와 설치 프로그램 버전을 확인하세요."
    !if "${Id}" == "Docker.DockerDesktop"
      !insertmacro ClearPendingResume
    !endif
    SetErrorLevel 1
    Abort
  ${ElseIf} $ExitCode != "0"
    !insertmacro ReportFailure "${Label} 설치를 완료하지 못했습니다 (종료 코드: $ExitCode). 설치 화면의 취소·관리자 권한·회사 PC 정책을 확인한 뒤 다시 실행하세요."
    !if "${Id}" == "Docker.DockerDesktop"
      !insertmacro ClearPendingResume
    !endif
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
  StrCpy $SetupStep "설치 준비 확인"
  !insertmacro MUI_HEADER_TEXT "설치 준비 확인 중" "프로그램·기존 설정·설치 파일을 확인합니다. 잠시 기다려 주세요."
  DetailPrint "설치 준비 상태를 확인합니다. 프로그램·기존 설정·설치 파일을 함께 검사합니다."
  Delete "$PLUGINSDIR\status.ini"
  Delete "$PLUGINSDIR\connection.ini"
  !insertmacro Support "Preflight" '-SetupExe "$EXEPATH" -InstallRoot "$INSTDIR" -Clients "$SelectedClients" -ResultPath "$PLUGINSDIR\status.ini" -ConnectionPath "$PLUGINSDIR\connection.ini" -IdentityCache "${GS_RESUME_ROOT}\git-identity.json"'
  ${If} $ExitCode != "0"
    ${If} $Output == ""
      StrCpy $Output "프로그램 설치 상태를 확인하지 못했습니다. PC 실행 정책을 확인한 뒤 다시 실행하세요."
    ${EndIf}
    !insertmacro ReportFailure "$Output"
    SetErrorLevel 1
    Abort
  ${EndIf}
  Call CheckProbeResult
  Call CheckConnection
core_done:
SectionEnd

Section "!WSL2 (필수 · 관리자 권한 필요)" SecWsl
  SectionIn RO
  StrCmp $SetupMode "remove" wsl_done
  StrCpy $SetupStep "WSL2 준비"
  !insertmacro MUI_HEADER_TEXT "WSL2 준비 중" "처음 설치는 몇 분 걸릴 수 있습니다. Windows 관리자 권한 요청이 뜨면 확인하세요."
  DetailPrint "WSL2를 확인합니다. 필요한 경우 Windows 관리자 권한 동의를 요청합니다."
  ; 다운로드는 자체 제한 시간으로 관리한다. 일반 조회의 3분 제한을 적용하지 않는다.
  nsExec::ExecToStack '"$PowerShellPath" -NoProfile -NonInteractive -ExecutionPolicy Bypass -File "$PLUGINSDIR\payload\windows\Setup-Support.ps1" -Action PrepareWsl'
  Pop $ExitCode
  Pop $Output
  ${If} $ExitCode == "3010"
    StrCpy $RuntimeRebootRequired "1"
    SetRebootFlag true
    ; Docker 설치를 먼저 끝낸 뒤 한 번 재시작한다. 재개 정보를 먼저 보관한다.
    Call RegisterResume
    ${If} $ExitCode != "0"
      Call RequestRestart
    ${EndIf}
    DetailPrint "WSL 설치를 마쳤습니다. Docker 설치까지 마친 뒤 Windows를 한 번 재시작합니다."
    Goto wsl_done
  ${ElseIf} $ExitCode == "1223"
    !insertmacro ReportFailure "WSL2 설치를 위한 관리자 권한 요청이 취소되었습니다. 설치를 다시 실행해 권한을 허용하거나 PC 관리자에게 문의하세요."
    SetErrorLevel 1223
    Abort
  ${ElseIf} $ExitCode != "0"
    !insertmacro ReportFailure "WSL2를 준비하지 못했습니다. 지원되는 64비트 Windows, 가상화 활성화, 관리자 권한과 인터넷 연결을 확인하세요. 다른 설치가 진행 중이면 완료 후 다시 실행하세요."
    SetErrorLevel 1
    Abort
  ${EndIf}
  Call Probe
  ReadINIStr $0 "$PLUGINSDIR\status.ini" "tools" "wsl"
  ${If} $0 != "ready"
    !insertmacro ReportFailure "WSL2 설치 후 준비 상태를 확인하지 못했습니다. Windows 재시작 및 PC 정책을 확인한 뒤 다시 실행하세요."
    SetErrorLevel 1
    Abort
  ${EndIf}
wsl_done:
SectionEnd

Section "!Docker Desktop (필수 · WSL2)" SecDocker
  SectionIn RO
  StrCmp $SetupMode "remove" docker_done
  StrCmp $SetupRestartPending "1" docker_done
  StrCpy $SetupStep "Docker Desktop 준비"
  !insertmacro MUI_HEADER_TEXT "Docker Desktop 준비 중" "처음 설치는 몇 분 걸릴 수 있습니다. 설치가 끝나면 자동으로 계속합니다."
  ReadINIStr $0 "$PLUGINSDIR\status.ini" "tools" "docker"
  ${If} $0 == "notDetected"
    ; WinGet의 Docker 패키지는 machine 범위다. 기본 Custom의 --accept-license를 전달하지 않는다.
    !insertmacro InstallWinget "Docker.DockerDesktop" "Docker Desktop" "machine" '--override "install --quiet --backend=wsl-2 --no-windows-containers"'
  ${EndIf}
  ${If} $RuntimeRebootRequired == "1"
    DetailPrint "재시작이 필요한 설치 작업을 모았습니다. Windows를 한 번 재시작한 뒤 엔진 확인과 나머지 설치를 이어갑니다."
    Call RequestRestart
    Goto docker_done
  ${EndIf}
  !insertmacro CheckTool "docker" "Docker Desktop"
  ReadINIStr $0 "$PLUGINSDIR\status.ini" "tools" "dockerEngine"
  ${If} $0 != "running"
    Call RegisterResume
    ${If} $ExitCode != "0"
      !insertmacro ReportFailure "$Output$\r$\nDocker 준비 후 이어가기를 등록하지 못했습니다. 설치 파일을 다시 실행하세요."
      SetErrorLevel 1
      Abort
    ${EndIf}
docker_start:
    StrCpy $SetupStep "Docker 엔진 시작"
    !insertmacro MUI_HEADER_TEXT "Docker 엔진 시작 대기 중" "Docker 창의 이용 조건·권한 요청을 확인하세요. 엔진이 준비되면 자동으로 계속합니다."
    DetailPrint "Docker Desktop을 실행하고 WSL2 Linux 엔진을 자동으로 확인합니다. 최대 5분 기다립니다."
    DetailPrint "Docker 화면에서 이용 조건·권한 동의가 필요하면 진행하세요. 준비되면 자동으로 계속합니다."
    !insertmacro Support "StartDocker" ''
    ${If} $ExitCode != "0"
      !insertmacro ClearPendingResume
      !insertmacro ReportFailure "Docker Desktop을 실행하지 못했습니다. 설치 상태와 PC 실행 정책을 확인한 뒤 다시 실행하세요."
      SetErrorLevel 1
      Abort
    ${EndIf}
    System::Call 'kernel32::GetTickCount() i .r0'
    StrCpy $WaitStarted $0
docker_wait:
    !insertmacro Support "ProbeDocker" '-ResultPath "$PLUGINSDIR\docker.ini"'
    ${If} $ExitCode != "0"
      MessageBox MB_RETRYCANCEL|MB_ICONEXCLAMATION "Docker 준비 상태를 확인하지 못했습니다. Docker 화면과 PC 실행 정책을 확인한 뒤 다시 시도하세요." /SD IDCANCEL IDRETRY docker_start
      !insertmacro ReportFailure "Docker 엔진 상태를 확인하지 못해 설치를 중단했습니다. Docker 화면과 PC 실행 정책을 확인한 뒤 다시 실행하세요."
      SetErrorLevel 1
      Abort
    ${EndIf}
    ReadINIStr $0 "$PLUGINSDIR\docker.ini" "docker" "running"
    ${If} $0 == "1"
      Goto docker_ready
    ${EndIf}
    System::Call 'kernel32::GetTickCount() i .r0'
    IntOp $WaitElapsed $0 - $WaitStarted
    ${If} $WaitElapsed >= ${GS_PREREQUISITE_WAIT_MS}
      MessageBox MB_RETRYCANCEL|MB_ICONEXCLAMATION "5분 안에 Docker WSL2 Linux 엔진이 준비되지 않았습니다.$\r$\nDocker의 이용 조건·오류 안내와 Settings → General의 Use the WSL 2 based engine을 확인하세요.$\r$\n$\r$\n다시 시도하면 자동 확인을 재개합니다. Windows 재시작이 필요하면 취소 후 작업을 저장하고 재시작하세요. 자동 재개가 되지 않으면 이 설치 파일을 직접 실행하세요." /SD IDCANCEL IDRETRY docker_start
      !insertmacro ReportFailure "Docker WSL2 Linux 엔진의 준비 시간이 지났습니다. Docker의 이용 조건·오류 안내와 WSL2 엔진 설정을 확인하세요. 재시작 후 자동으로 열리지 않으면 바탕화면의 「GSCode 설치 계속」을 실행하세요."
      SetErrorLevel 1
      Abort
    ${EndIf}
    Sleep ${GS_PREREQUISITE_POLL_MS}
    Goto docker_wait
  ${EndIf}
docker_ready:
  !insertmacro ClearPendingResume
docker_done:
SectionEnd

Section "!Git (필수)" SecGit
  SectionIn RO
  StrCmp $SetupMode "remove" git_done
  StrCmp $SetupRestartPending "1" git_done
  StrCpy $SetupStep "Git 준비"
  !insertmacro MUI_HEADER_TEXT "Git 준비 중" "이미 설치되어 있으면 재사용하고, 없으면 기본 설정으로 자동 설치합니다."
  ReadINIStr $0 "$PLUGINSDIR\status.ini" "tools" "git"
  StrCmp $0 "detected" git_done
  ${If} $0 == "notDetected"
    !insertmacro InstallWinget "Git.Git" "Git" "user" ''
  ${ElseIf} $0 == "unknown"
    !insertmacro ReportFailure "Git 설치 상태를 확인하지 못했습니다. 기존 프로그램 실행 권한을 확인하세요."
    SetErrorLevel 1
    Abort
  ${EndIf}
  StrCmp $SetupRestartPending "1" git_done
  !insertmacro CheckTool "git" "Git"
git_done:
SectionEnd

Section "ChatGPT (Codex 데스크톱 앱)" SecCodex
  StrCmp $SetupMode "remove" codex_done
  StrCmp $SetupRestartPending "1" codex_done
  StrCpy $SetupStep "ChatGPT 준비"
  !insertmacro MUI_HEADER_TEXT "ChatGPT 준비 중" "다운로드·설치를 기다립니다. Store 로그인·Windows 권한 요청이 뜨면 확인하세요."
  ReadINIStr $0 "$PLUGINSDIR\status.ini" "tools" "codexDesktop"
  StrCmp $0 "detected" codex_done
  ${If} $0 == "notDetected"
    Call RequireWinget
    DetailPrint "ChatGPT를 자동 설치합니다. Store 로그인·Windows 권한 화면이 나오면 진행하세요."
    ; 사용자 요청에 따라 이 Store 제품의 소스·패키지 약관을 자동 동의한다. 범위는 강제하지 않는다.
    nsExec::ExecToStack /TIMEOUT=1200000 '"$WingetPath" install --id 9PLM9XGG6VKS --exact --source msstore --silent --accept-source-agreements --accept-package-agreements --no-upgrade'
    Pop $ExitCode
    Pop $Output
    ${If} $ExitCode == "error"
    ${OrIf} $ExitCode == "timeout"
      !insertmacro ReportFailure "ChatGPT 설치를 실행하지 못했습니다. Windows 앱 설치 관리자의 실행 상태를 확인한 뒤 다시 실행하세요."
      SetErrorLevel 1
      Abort
    ${ElseIf} $ExitCode == "3010"
    ${OrIf} $ExitCode == "-1978334967"
    ${OrIf} $ExitCode == "2316632329"
    ${OrIf} $ExitCode == "-1978334966"
    ${OrIf} $ExitCode == "2316632330"
      SetRebootFlag true
      Call RequestRestart
    ${ElseIf} $ExitCode != "0"
      !insertmacro ReportFailure "ChatGPT 자동 설치를 완료하지 못했습니다 (종료 코드: $ExitCode). Microsoft Store 로그인·설치 제한·연결 상태를 확인한 뒤 다시 실행하세요."
      SetErrorLevel 1
      Abort
    ${EndIf}
  ${EndIf}
  StrCmp $SetupRestartPending "1" codex_done
  !insertmacro CheckTool "codexDesktop" "Codex 데스크톱 앱"
codex_done:
SectionEnd

Section "Claude 데스크톱 앱" SecClaude
  StrCmp $SetupMode "remove" claude_done
  StrCmp $SetupRestartPending "1" claude_done
  StrCpy $SetupStep "Claude 준비"
  !insertmacro MUI_HEADER_TEXT "Claude 준비 중" "설치·동의 화면이 뜨면 진행하세요. 설치가 끝나면 자동으로 계속합니다."
  ReadINIStr $0 "$PLUGINSDIR\status.ini" "tools" "claudeDesktop"
  StrCmp $0 "detected" claude_done
  ${If} $0 == "notDetected"
    !insertmacro InstallWinget "Anthropic.Claude" "Claude 데스크톱 앱" "user" ''
  ${EndIf}
  StrCmp $SetupRestartPending "1" claude_done
  !insertmacro CheckTool "claudeDesktop" "Claude 데스크톱 앱"
claude_done:
SectionEnd


Section "-GSCode 연결 설정"
  StrCmp $SetupMode "remove" setup_done
  StrCmp $SetupRestartPending "1" setup_done
  !insertmacro MUI_HEADER_TEXT "GSCode 연결 설정 중" "선택한 AI 도구에 GSCode를 연결합니다. 기존 설정을 백업하며 적용합니다."
  ; 외부 AI 설치·첫 실행이 만든 설정을 기준으로 백업 계획을 다시 확인한다.
  Call CheckConnection
  StrCpy $RegistrationTouched "0"
  !insertmacro BackupRegistration "${GS_PROTOCOL_KEY}" "protocol"
  !insertmacro BackupRegistration "${GS_UNINSTALL_KEY}" "uninstall"
  StrCpy $SetupStep "도우미 파일 설치"
  ClearErrors
  !include "backup.nsh"
  !insertmacro Support "BeginConnection" '-InstallRoot "$INSTDIR" -Clients "$SelectedClients" -Transaction "$PLUGINSDIR\ai-backup" -ResultPath "$PLUGINSDIR\connection.ini" $ConnectionChangeArgs'
  ${If} $ExitCode != "0"
    !insertmacro ReportFailure "$Output"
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
  !insertmacro ManagedStep "Git 작성자 설정" "ConfigureGitIdentity" '-InstallRoot "$INSTDIR" -IdentityCache "${GS_RESUME_ROOT}\git-identity.json"'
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
  !insertmacro ClearPendingResume
  Delete "${GS_RESUME_ROOT}\git-identity.json"
  SetErrorLevel 0
  Goto setup_done
backup_failed:
  !insertmacro ReportFailure "도우미 파일 또는 AI 설정의 백업을 준비하지 못해 설치를 중단했습니다. 기존 파일과 설정은 변경하지 않았습니다."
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
      !insertmacro ReportFailure "복구 백업을 보존하지 못했습니다. 현재 도우미와 AI 설정을 유지했습니다. 설치 창을 닫기 전에 담당자에게 복구를 요청하세요."
    ${Else}
      !insertmacro ReportFailure "$Output$\r$\nAI 설정 자동 복원을 중단했습니다. 현재 도우미 파일과 AI 설정을 유지했습니다. GSCode-Recovery의 백업 복원을 담당자에게 요청하세요."
    ${EndIf}
    StrCpy $AiRestoreFailed "1"
    Goto restore_registration
  ${EndIf}
  !include "restore.nsh"
  ${If} ${Errors}
    !insertmacro ReportFailure "도우미 파일을 모두 복원하지 못했습니다. 파일 사용·쓰기 권한을 확인한 뒤 담당자에게 복구를 요청하세요."
  ${EndIf}
restore_registration:
  ${If} $RegistrationTouched == "1"
    StrCpy $RegistryRestoreFailed "0"
    !insertmacro RestoreRegistration "${GS_PROTOCOL_KEY}" "protocol"
    !insertmacro RestoreRegistration "${GS_UNINSTALL_KEY}" "uninstall"
    ${If} $RegistryRestoreFailed == "1"
      !insertmacro ReportFailure "Windows 연결·제거 등록을 이전 상태로 복원하지 못했습니다. 담당자에게 문의하세요."
    ${EndIf}
  ${EndIf}
  ${If} $AiRestoreFailed == "0"
    !insertmacro ReportFailure "$SetupStep 단계에서 설치를 완료하지 못해 이전 상태 복원을 시도했습니다.$\r$\n$\r$\n$ConnectionError$\r$\nAI 앱을 닫고 해당 단계의 앱 설정 형식·쓰기 권한·GSCode 마켓 경로를 확인한 뒤 다시 실행하세요. 이미 설치한 외부 프로그램과 사용자 작업 폴더는 유지됩니다."
  ${EndIf}
  SetErrorLevel 1
  Abort
setup_done:
SectionEnd

Function GetSelectedClients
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
FunctionEnd

Function CheckConnection
  StrCpy $ConnectionChangeArgs ""
  ClearErrors
  ReadINIStr $0 "$PLUGINSDIR\connection.ini" "connection" "required"
  ${If} ${Errors}
    StrCpy $0 "invalid"
  ${EndIf}
  ${If} $0 != "0"
  ${AndIf} $0 != "1"
    !insertmacro ReportFailure "기존 연결 확인 결과를 읽지 못했습니다. 설치 파일을 다시 실행하세요."
    SetErrorLevel 1
    Abort
  ${EndIf}
  ${If} $0 == "1"
    ReadINIStr $1 "$PLUGINSDIR\connection.ini" "connection" "previous"
    ReadINIStr $2 "$PLUGINSDIR\connection.ini" "connection" "next"
    DetailPrint "GSCode 연결을 설치 파일의 서버 설정으로 업데이트합니다."
    DetailPrint "기존 연결: $1"
    DetailPrint "새 연결: $2"
    StrCpy $ConnectionChangeArgs "-AllowConnectionChange"
  ${EndIf}
FunctionEnd

Function .onInit
  StrCpy $SetupFailed "0"
  StrCpy $FailureMessage ""
  StrCpy $FailureCode "1"
  StrCpy $SetupStep "기존 설치 확인"
  StrCpy $RuntimeRebootRequired "0"
  StrCpy $SetupRestartPending "0"
  StrCpy $ProgressFinishTitle "GSCode 설치 완료"
  StrCpy $ProgressFinishText "앱과 GSCode 연결 설정을 준비했습니다."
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
  StrCpy $Resuming "0"
  ClearErrors
  ${GetOptions} $0 "/RESUME" $1
  ${IfNot} ${Errors}
    DeleteRegValue HKCU "${GS_RUNONCE_KEY}" "${GS_RUNONCE_VALUE}"
    !insertmacro Support "ReadResume" '-SetupExe "$EXEPATH" -ResumeRoot "${GS_RESUME_ROOT}" -ResultPath "$PLUGINSDIR\resume.ini"'
    ${If} $ExitCode != "0"
      MessageBox MB_OK|MB_ICONSTOP "$Output" /SD IDOK
      SetErrorLevel 1
      Abort
    ${EndIf}
    ReadINIStr $INSTDIR "$PLUGINSDIR\resume.ini" "resume" "installRoot"
    ReadINIStr $ResumeClients "$PLUGINSDIR\resume.ini" "resume" "clients"
    StrCpy $Resuming "1"
  ${EndIf}
  ${If} ${Silent}
    Call PrepareSetup
    ${If} $SetupFailed == "1"
      Quit
    ${EndIf}
  ${EndIf}
FunctionEnd

Function PrepareSetup
  StrCpy $InstallationState ""
  !insertmacro Support "Inspect" '-InstallRoot "$INSTDIR" -ResultPath "$PLUGINSDIR\installation.ini"'
  ${If} $ExitCode != "0"
    !insertmacro ReportFailure "기존 설치를 확인하지 못했습니다. 미설치로 처리하지 않았습니다. 설치 위치와 PC 실행 정책을 확인한 뒤 다시 실행하세요."
    StrCpy $SetupFailed "1"
    SetErrorLevel 1
    Return
  ${EndIf}
  ReadINIStr $InstallationState "$PLUGINSDIR\installation.ini" "installation" "state"
  ReadINIStr $InstalledVersion "$PLUGINSDIR\installation.ini" "installation" "version"
  ReadINIStr $InstalledClients "$PLUGINSDIR\installation.ini" "installation" "clients"
  ${If} $InstallationState == "absent"
    StrCpy $SetupMode "install"
    ${If} $RequestedMode == "remove"
      !insertmacro ReportFailure "이 위치에서 제거할 GSCode 설치를 찾지 못했습니다. 등록된 설치 위치를 확인하세요."
      StrCpy $SetupFailed "1"
      SetErrorLevel 1
      Return
    ${EndIf}
  ${ElseIf} $InstallationState == "installed"
  ${OrIf} $InstallationState == "damaged"
    StrCpy $SetupMode "repair"
    ${If} $RequestedMode == "remove"
      StrCpy $SetupMode "remove"
    ${EndIf}
  ${Else}
    !insertmacro ReportFailure "설치 확인 결과를 읽지 못했습니다. 설치 파일을 다시 내려받아 실행하세요."
    StrCpy $SetupFailed "1"
    SetErrorLevel 1
    Return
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
  ${If} $Resuming == "1"
    !insertmacro UnselectSection ${SecCodex}
    !insertmacro UnselectSection ${SecClaude}
    ${If} $ResumeClients == "codex"
    ${OrIf} $ResumeClients == "claude,codex"
      !insertmacro SelectSection ${SecCodex}
    ${EndIf}
    ${If} $ResumeClients == "claude"
    ${OrIf} $ResumeClients == "claude,codex"
      !insertmacro SelectSection ${SecClaude}
    ${EndIf}
  ${EndIf}
FunctionEnd

Function RegisterResume
  !insertmacro Support "StageResume" '-SetupExe "$EXEPATH" -InstallRoot "$INSTDIR" -Clients "$SelectedClients" -ResumeRoot "${GS_RESUME_ROOT}" -ShortcutPath "${GS_RESUME_SHORTCUT}" -ResultPath "$PLUGINSDIR\resume.ini"'
  ${If} $ExitCode != "0"
    Return
  ${EndIf}
  ClearErrors
  ReadINIStr $ResumeCommand "$PLUGINSDIR\resume.ini" "resume" "command"
  ${If} ${Errors}
  ${OrIf} $ResumeCommand == ""
    StrCpy $ExitCode "1"
    StrCpy $Output "설치 재개 명령을 읽지 못했습니다. 설치 파일을 다시 실행하세요."
    Return
  ${EndIf}
  ClearErrors
  WriteRegStr HKCU "${GS_RUNONCE_KEY}" "${GS_RUNONCE_VALUE}" "$ResumeCommand"
  ${If} ${Errors}
    StrCpy $ExitCode "1"
    StrCpy $Output "설치 재개를 등록하지 못했습니다. 설치 위치의 쓰기 권한과 PC 정책을 확인하세요."
    Return
  ${EndIf}
  StrCpy $ExitCode "0"
FunctionEnd

Function RequestRestart
  Call RegisterResume
  ${If} $ExitCode != "0"
    !insertmacro ReportFailure "$Output$\r$\nWindows 재시작이 필요합니다. 작업을 저장하고 재시작한 뒤 내려받은 설치 파일을 다시 실행하세요."
    SetErrorLevel 3010
    Abort
  ${EndIf}
  ; 재시작 대기는 실패가 아니다. 후속 섹션을 건너뛰고 MUI 재시작 선택 화면으로 이동한다.
  StrCpy $SetupRestartPending "1"
  StrCpy $ProgressFinishTitle "Windows 재시작 대기 중"
  StrCpy $ProgressFinishText "다음 화면에서 재시작 시점을 선택하세요. 나머지 설치는 재시작 후 이어갑니다."
  SetRebootFlag true
  SetErrorLevel 3010
  SetAutoClose true
FunctionEnd

Function .onRebootFailed
  MessageBox MB_OK|MB_ICONEXCLAMATION "Windows를 다시 시작하지 못했습니다. 작업을 저장하고 직접 다시 시작하세요. 로그인 후 설치기가 열리지 않으면 바탕화면의 「GSCode 설치 계속」을 실행하세요." /SD IDOK
FunctionEnd

Function ShowWelcome
  GetDlgItem $0 $HWNDPARENT 1
  EnableWindow $0 0
  ${NSD_CreateTimer} InspectOnWelcome 100
FunctionEnd

Function InspectOnWelcome
  ${NSD_KillTimer} InspectOnWelcome
  Call PrepareSetup
  ${If} $SetupFailed == "1"
    ; 초기 확인 실패도 다음 화면으로 넘겨 닫을 수 있게 한다.
  ${ElseIf} $InstallationState == "absent"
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
  ${If} $SetupFailed == "1"
    Abort
  ${EndIf}
  ${If} $Resuming == "1"
    Abort
  ${EndIf}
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
  ${If} $SetupFailed == "1"
    Abort
  ${EndIf}
  ${If} $SetupMode == "remove"
    Abort
  ${EndIf}
FunctionEnd

Function ShowComponents
  !insertmacro MUI_HEADER_TEXT "구성 요소 선택" "설치를 시작하면 프로그램 상태를 확인하고, 이미 준비된 항목은 재사용합니다."
FunctionEnd

Function ShowFinish
  ${If} $SetupRestartPending == "1"
    ${NSD_SetText} $mui.FinishPage.Title "재시작 후 설치를 계속합니다"
    ${NSD_SetText} $mui.FinishPage.Text "Windows 재시작 뒤 나머지 설치를 진행합니다.$\r$\n$\r$\n같은 계정으로 로그인하면 설치기가 다시 열립니다. 열리지 않으면 바탕화면의 「GSCode 설치 계속」을 실행하세요."
    ${NSD_SetFocus} $mui.FinishPage.RebootLater
  ${ElseIf} $SetupMode == "remove"
    ${NSD_SetText} $mui.FinishPage.Title "GSCode 제거 완료"
    ${NSD_SetText} $mui.FinishPage.Text "GSCode 시작 도우미를 제거했습니다.$\r$\n$\r$\n프로젝트·PLAN·AI 설정·인증과 외부 프로그램은 유지했습니다. 다시 사용하려면 이 설치 파일을 실행하세요."
  ${Else}
    ${NSD_SetText} $mui.FinishPage.Text "앱과 GSCode 연결 설정을 준비했습니다.$\r$\n$\r$\n1. 선택한 ChatGPT(Codex)·Claude 앱을 완전히 종료한 뒤 다시 여세요.$\r$\n2. 앱 로그인과 GSCode 연결 동의를 마치세요.$\r$\n3. 포털을 새로고침하고 「설치 여부 확인」 후 기획을 시작하세요."
  ${EndIf}
FunctionEnd

Function ShowProgress
  ${If} $SetupMode == "remove"
    StrCpy $SetupStep "GSCode 제거"
    StrCpy $ProgressFinishTitle "GSCode 제거 완료"
    StrCpy $ProgressFinishText "시작 도우미 파일과 실행 주소 등록을 제거했습니다."
    !insertmacro MUI_HEADER_TEXT "GSCode 제거 중" "시작 도우미 파일과 실행 주소 등록을 제거합니다."
  ${ElseIf} $SetupMode == "repair"
    !insertmacro MUI_HEADER_TEXT "GSCode 복구·업데이트 중" "필요한 프로그램을 확인하고 도우미와 연결 설정을 다시 적용합니다."
  ${EndIf}
FunctionEnd

Function PrepareProgress
  ${If} $SetupFailed == "1"
    SetAutoClose true
    Abort
  ${EndIf}
FunctionEnd

Function FinishProgress
  ${If} $SetupFailed == "1"
    Return
  ${EndIf}
  IfAbort 0 progress_finished
  StrCpy $SetupFailed "1"
  GetErrorLevel $FailureCode
  ${If} $FailureCode == "0"
  ${OrIf} $FailureCode == "-1"
    StrCpy $FailureCode "1"
    SetErrorLevel 1
  ${EndIf}
  ${If} $FailureCode == "1641"
    !insertmacro ReportFailure "Windows 재시작 후 같은 계정으로 로그인하면 설치를 이어갑니다. 자동으로 열리지 않으면 바탕화면의 「GSCode 설치 계속」을 실행하세요."
  ${ElseIf} $FailureMessage == ""
    !insertmacro ReportFailure "$SetupStep 단계에서 작업을 완료하지 못했습니다. 설치 파일을 다시 실행하고 해당 프로그램의 설치 상태·실행 권한을 확인하세요."
  ${EndIf}
  ; Abort는 후속 섹션을 확실히 중단한다. 엔진이 완료 대기 화면을 만든 뒤 실패 페이지로 이동한다.
  System::Call 'user32::PostMessage(p $HWNDPARENT, i ${GS_OUTER_NEXT}, p 1, p 0)'
progress_finished:
FunctionEnd

Function FailurePage
  ${If} $SetupFailed != "1"
    Abort
  ${EndIf}
  ${If} $FailureCode == "1641"
    !insertmacro MUI_HEADER_TEXT "Windows 재시작 중" "외부 설치 프로그램에서 재시작을 시작했습니다. 로그인 후 설치를 이어갑니다."
  ${ElseIf} $FailureCode == "1223"
    !insertmacro MUI_HEADER_TEXT "GSCode 설치 취소" "설치 권한 요청이 취소되어 나머지 설치를 진행하지 않았습니다."
  ${ElseIf} $SetupMode == "remove"
    !insertmacro MUI_HEADER_TEXT "GSCode 제거 실패" "아래 안내를 확인한 뒤 제거를 다시 실행하세요."
  ${Else}
    !insertmacro MUI_HEADER_TEXT "GSCode 설치 실패" "설치를 완료하지 못했습니다. 아래 안내를 확인한 뒤 다시 시도하세요."
  ${EndIf}
  nsDialogs::Create 1018
  Pop $FailureDialog
  ${If} $FailureDialog == "error"
    MessageBox MB_OK|MB_ICONSTOP "$FailureMessage" /SD IDOK
    SetErrorLevel $FailureCode
    Quit
  ${EndIf}
  ${NSD_CreateLabel} 0 0 100% 18u "단계: $SetupStep (종료 코드: $FailureCode)"
  Pop $0
  nsDialogs::CreateControl EDIT ${WS_VISIBLE}|${WS_CHILD}|${WS_TABSTOP}|${WS_VSCROLL}|${ES_MULTILINE}|${ES_AUTOVSCROLL}|${ES_READONLY} ${WS_EX_CLIENTEDGE} 0 22u 100% 78u "$FailureMessage"
  Pop $0
  ${NSD_CreateLabel} 0 108u 100% 30u "안내된 문제를 해결한 뒤 설치 파일을 다시 실행하세요.$\r$\n이미 설치된 프로그램은 다음 실행에서 다시 확인해 재사용합니다."
  Pop $0
  GetDlgItem $0 $HWNDPARENT 3
  EnableWindow $0 0
  GetDlgItem $0 $HWNDPARENT 2
  ; NSIS의 종료 버튼을 그대로 사용해 닫기·Esc·창의 X를 같은 경로로 처리한다.
  EnableWindow $0 1
  ShowWindow $0 ${SW_SHOW}
  ${NSD_SetText} $0 "닫기"
  ${NSD_SetFocus} $0
  System::Call 'user32::GetSystemMenu(p $HWNDPARENT, i 0) p .r0'
  System::Call 'user32::EnableMenuItem(p r0, i 0xF060, i 0)'
  GetDlgItem $0 $HWNDPARENT 1
  EnableWindow $0 0
  ShowWindow $0 ${SW_HIDE}
  SendMessage $HWNDPARENT 0x401 2 0 ; DM_SETDEFID: 기본 버튼도 닫기로 맞춘다.
  nsDialogs::Show
FunctionEnd

Function FailureLeave
  SetErrorLevel $FailureCode
  Quit
FunctionEnd

Function ConfirmSetupAbort
  ${If} $SetupFailed == "1"
    SetErrorLevel $FailureCode
    Return
  ${EndIf}
  MessageBox MB_YESNO|MB_ICONEXCLAMATION "GSCode 설치를 취소할까요?" IDYES abort_confirmed
  Abort
abort_confirmed:
FunctionEnd

Function Probe
  Delete "$PLUGINSDIR\status.ini"
  !insertmacro Support "Probe" '-ResultPath "$PLUGINSDIR\status.ini"'
  Call CheckProbeResult
FunctionEnd

Function CheckProbeResult
  ${If} $ExitCode != "0"
    Goto probe_failed
  ${EndIf}
  ClearErrors
  ReadINIStr $0 "$PLUGINSDIR\status.ini" "tools" "git"
  IfErrors probe_failed
  ReadINIStr $0 "$PLUGINSDIR\status.ini" "tools" "codexDesktop"
  IfErrors probe_failed
  ReadINIStr $0 "$PLUGINSDIR\status.ini" "tools" "claudeDesktop"
  IfErrors probe_failed
  ReadINIStr $0 "$PLUGINSDIR\status.ini" "tools" "wsl"
  IfErrors probe_failed
  ReadINIStr $0 "$PLUGINSDIR\status.ini" "tools" "docker"
  IfErrors probe_failed
  ReadINIStr $0 "$PLUGINSDIR\status.ini" "tools" "dockerEngine"
  IfErrors probe_failed
  Return
probe_failed:
  !insertmacro ReportFailure "프로그램 설치 상태를 확인하지 못했습니다. PC 실행 정책을 확인한 뒤 다시 실행하세요."
  SetErrorLevel 1
  Abort
FunctionEnd

Function RequireWinget
  Call Probe
  ReadINIStr $WingetPath "$PLUGINSDIR\status.ini" "tools" "wingetPath"
  ${If} $WingetPath == ""
winget_start:
    ExecShell "open" "https://aka.ms/getwinget"
    DetailPrint "공식 안내에서 Windows 앱 설치 관리자를 설치하세요. 준비되면 자동으로 계속합니다. 최대 5분 기다립니다."
    System::Call 'kernel32::GetTickCount() i .r0'
    StrCpy $WaitStarted $0
winget_wait:
    !insertmacro Support "ProbeWinget" '-ResultPath "$PLUGINSDIR\winget.ini"'
    ${If} $ExitCode != "0"
      MessageBox MB_RETRYCANCEL|MB_ICONEXCLAMATION "Windows 앱 설치 관리자 상태를 확인하지 못했습니다. 설치 화면과 PC 실행 정책을 확인하세요." /SD IDCANCEL IDRETRY winget_start
      !insertmacro ReportFailure "Windows 앱 설치 관리자 상태를 확인하지 못했습니다. 설치 화면과 PC 실행 정책을 확인한 뒤 다시 실행하세요."
      SetErrorLevel 1
      Abort
    ${EndIf}
    ReadINIStr $WingetPath "$PLUGINSDIR\winget.ini" "winget" "path"
    ${If} $WingetPath != ""
      Goto winget_ready
    ${EndIf}
    System::Call 'kernel32::GetTickCount() i .r0'
    IntOp $WaitElapsed $0 - $WaitStarted
    ${If} $WaitElapsed >= ${GS_PREREQUISITE_WAIT_MS}
      MessageBox MB_RETRYCANCEL|MB_ICONEXCLAMATION "5분 안에 Windows 앱 설치 관리자를 확인하지 못했습니다. 열린 공식 안내에서 설치를 마치세요. 다시 시도하면 자동 확인을 재개합니다." /SD IDCANCEL IDRETRY winget_start
      !insertmacro ReportFailure "Windows 앱 설치 관리자의 준비 시간이 지났습니다. 열린 공식 안내에서 설치를 마친 뒤 GSCode 설치 파일을 다시 실행하세요."
      SetErrorLevel 1
      Abort
    ${EndIf}
    Sleep ${GS_PREREQUISITE_POLL_MS}
    Goto winget_wait
  ${EndIf}
winget_ready:
FunctionEnd

Function CheckSelection
  ${IfNot} ${SectionIsSelected} ${SecCodex}
  ${AndIfNot} ${SectionIsSelected} ${SecClaude}
    MessageBox MB_OK|MB_ICONEXCLAMATION "Codex와 Claude 중 하나 이상을 선택하세요. 두 도구를 함께 선택할 수도 있습니다." /SD IDOK
    Abort
  ${EndIf}
  Call GetSelectedClients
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
