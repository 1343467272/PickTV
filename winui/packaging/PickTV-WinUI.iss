; PickTV WinUI 3 客户端安装包脚本（Inno Setup 6）
; 用法：iscc winui\packaging\PickTV-WinUI.iss /DMyAppVersion=5.5.27
#define MyAppName "PickTV"
#ifndef MyAppVersion
  #define MyAppVersion "5.5.27"
#endif
#ifndef SourceDir
  #define SourceDir "..\publish\winui"
#endif
#ifndef OutputDir
  #define OutputDir "..\..\Release\winui"
#endif

[Setup]
AppId={{B3F4E2A1-7C9D-4E5F-A6B2-9D1C3E7F4A80}
AppName={#MyAppName}
AppVersion={#MyAppVersion}
AppPublisher=PickTV
DefaultDirName={localappdata}\Programs\PickTV-WinUI
DefaultGroupName=PickTV
DisableProgramGroupPage=yes
OutputDir={#OutputDir}
OutputBaseFilename=PickTV-{#MyAppVersion}-winui-x64-setup
Compression=lzma2/max
SolidCompression=yes
PrivilegesRequired=lowest
ArchitecturesAllowed=x64compatible
ArchitecturesInstallIn64BitMode=x64compatible
UninstallDisplayIcon={app}\PickTV.WinUI.exe
SetupLogging=yes
WizardStyle=modern
ChangesAssociations=yes

[Languages]
Name: "english"; MessagesFile: "compiler:Default.isl"

[Files]
Source: "{#SourceDir}\*"; DestDir: "{app}"; Flags: ignoreversion recursesubdirs createallsubdirs

[Icons]
Name: "{autoprograms}\PickTV"; Filename: "{app}\PickTV.WinUI.exe"
Name: "{autodesktop}\PickTV"; Filename: "{app}\PickTV.WinUI.exe"; Tasks: desktopicon

[Tasks]
Name: "desktopicon"; Description: "Create a desktop shortcut"; GroupDescription: "Additional shortcuts:"

[Registry]
Root: HKCU; Subkey: "Software\Classes\picktv"; ValueType: string; ValueName: ""; ValueData: "URL:PickTV Party Protocol"; Flags: uninsdeletekey
Root: HKCU; Subkey: "Software\Classes\picktv"; ValueType: string; ValueName: "URL Protocol"; ValueData: ""
Root: HKCU; Subkey: "Software\Classes\picktv\DefaultIcon"; ValueType: string; ValueName: ""; ValueData: "{app}\PickTV.WinUI.exe,0"
Root: HKCU; Subkey: "Software\Classes\picktv\shell\open\command"; ValueType: string; ValueName: ""; ValueData: """{app}\PickTV.WinUI.exe"" ""%1"""
Root: HKCU; Subkey: "Software\Classes\.ptvbackup"; ValueType: string; ValueName: ""; ValueData: "PickTV.Backup"; Flags: uninsdeletevalue
Root: HKCU; Subkey: "Software\Classes\PickTV.Backup"; ValueType: string; ValueName: ""; ValueData: "PickTV device migration archive"; Flags: uninsdeletekey
Root: HKCU; Subkey: "Software\Classes\PickTV.Backup\DefaultIcon"; ValueType: string; ValueName: ""; ValueData: "{app}\PickTV.WinUI.exe,0"
Root: HKCU; Subkey: "Software\Classes\PickTV.Backup\shell\open\command"; ValueType: string; ValueName: ""; ValueData: """{app}\PickTV.WinUI.exe"" ""%1"""

[Run]
Filename: "{app}\PickTV.WinUI.exe"; Description: "Launch PickTV"; Flags: nowait postinstall skipifsilent
