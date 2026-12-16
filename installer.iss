#ifndef BuildNumber
#define BuildNumber "1"
#endif
[Setup]
AppId=OpenStreetMapRealms
AppName=OpenStreetMap Realms
AppVersion=1.4.{#BuildNumber}
DefaultDirName={localappdata}\Programs\OpenStreetMap Realms
DefaultGroupName=OpenStreetMap Realms
PrivilegesRequired=lowest
OutputDir=dist
OutputBaseFilename=OpenStreetMap-Realms-Setup
SetupIconFile=realms.ico
UninstallDisplayIcon={app}\OpenStreetMap-Realms.exe
Compression=lzma2
SolidCompression=yes
CloseApplications=yes
RestartApplications=no
[Files]
Source: "dist\OpenStreetMap-Realms\*"; DestDir: "{app}"; Flags: recursesubdirs createallsubdirs ignoreversion
[UninstallDelete]
Type: filesandordirs; Name: "{app}\realms-updates"
[Tasks]
Name: desktopicon; Description: "Create a desktop shortcut"
[Icons]
Name: "{group}\OpenStreetMap Realms"; Filename: "{app}\OpenStreetMap-Realms.exe"
Name: "{autodesktop}\OpenStreetMap Realms"; Filename: "{app}\OpenStreetMap-Realms.exe"; Tasks: desktopicon
[Run]
Filename: "{app}\OpenStreetMap-Realms.exe"; Description: "Launch OpenStreetMap Realms"; Flags: nowait postinstall skipifsilent
