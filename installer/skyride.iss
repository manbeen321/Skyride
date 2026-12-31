; Skyride Windows 10 & 11 installer (Inno Setup 6).
; Built by installer/build.py, which passes /DVersion=<version>.
; Installs per-user so Windows never requires an Administrator UAC prompt.

[Setup]
AppId={{4E91B3A7-2C6D-48E1-9F42-8B7A6D3E1C54}
AppName=Skyride
AppVersion={#Version}
AppVerName=Skyride
AppPublisher=Skyride
AppPublisherURL=https://github.com/manbeen321/Skyride
VersionInfoVersion={#Version}
DefaultDirName={autopf}\Skyride
PrivilegesRequired=lowest
DisableProgramGroupPage=yes
DisableDirPage=yes
DisableReadyPage=yes
MinVersion=10.0
ArchitecturesAllowed=x64compatible
ArchitecturesInstallIn64BitMode=x64compatible
SourceDir=..
OutputDir=dist
OutputBaseFilename=SkyrideSetup
SetupIconFile=build\skyride.ico
UninstallDisplayIcon={app}\Skyride.exe
UninstallDisplayName=Skyride
WizardStyle=modern
Compression=lzma2/max
SolidCompression=yes
CloseApplications=force
RestartApplications=no

[Tasks]
Name: desktop; Description: "Put a Skyride icon on the desktop"
Name: startup; Description: "Start Skyride when I sign in to Windows"; Flags: unchecked

[InstallDelete]
; Leave nothing behind from an older version.
Type: filesandordirs; Name: "{app}\_internal"

[Files]
Source: "build\app\Skyride\*"; DestDir: "{app}"; Flags: recursesubdirs ignoreversion

[Icons]
Name: "{autoprograms}\Skyride"; Filename: "{app}\Skyride.exe"
Name: "{autodesktop}\Skyride"; Filename: "{app}\Skyride.exe"; Tasks: desktop
Name: "{userstartup}\Skyride"; Filename: "{app}\Skyride.exe"; Tasks: startup

[Run]
Filename: "{app}\Skyride.exe"; Description: "Open Skyride now"; Flags: postinstall nowait skipifsilent
; Skyride updating itself (updates.py): open it again without asking.
Filename: "{app}\Skyride.exe"; Flags: nowait; Check: IsUpdate

[UninstallRun]
Filename: "{app}\Skyride.exe"; Parameters: "--quit"; RunOnceId: "quit"

[Code]
function IsUpdate: Boolean;
begin
  Result := ExpandConstant('{param:UPDATE|0}') = '1';
end;

procedure CloseSkyride;
var Code: Integer;
begin
  if FileExists(ExpandConstant('{app}\Skyride.exe')) then
    Exec(ExpandConstant('{app}\Skyride.exe'), '--quit', '', SW_HIDE, ewWaitUntilTerminated, Code);
end;

function PrepareToInstall(var NeedsRestart: Boolean): String;
begin
  CloseSkyride;
  Result := '';
end;

{ Your key and settings stay unless you say otherwise; a silent uninstall always keeps them. }
procedure CurUninstallStepChanged(Step: TUninstallStep);
var Data: String;
begin
  Data := ExpandConstant('{localappdata}\Skyride');
  if (Step = usPostUninstall) and DirExists(Data) and not UninstallSilent then
    if MsgBox('Also delete your Gemini key, settings and logs from this PC?', mbConfirmation,
              MB_YESNO or MB_DEFBUTTON2) = IDYES then
      DelTree(Data, True, True, True);
end;
