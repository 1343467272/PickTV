' PickTV WebUI - SteamOS-style boot launcher (ASCII only, keep it that way).
' Flow: patch TV settings -> start backend hidden -> wait for HTTP -> open kiosk
' fullscreen browser on tv.html. Closing the kiosk window (Alt+F4) exits the
' backend about 2 seconds later (--exit-on-window-close).

Option Explicit

Dim sh, fso, appDir, nodeExe, dataDir, port, url, browser, i, ok

Set sh = CreateObject("WScript.Shell")
Set fso = CreateObject("Scripting.FileSystemObject")

appDir = fso.GetParentFolderName(WScript.ScriptFullName)
sh.CurrentDirectory = appDir

port = "8095"
url = "http://127.0.0.1:" & port & "/tv.html"

If fso.FileExists(appDir & "\runtime\node\bin\node.exe") Then
  nodeExe = appDir & "\runtime\node\bin\node.exe"
Else
  nodeExe = "node"
End If

dataDir = appDir & "\data"

' 1) Idempotent settings: TV UI by default + mpv auto fullscreen on play.
If fso.FolderExists(dataDir) = False Then fso.CreateFolder(dataDir)
sh.Run """" & nodeExe & """ """ & appDir & "\set-tv-settings.js""", 0, True

' 2) Start backend hidden. --exit-on-window-close makes backend quit when the
'    kiosk window is closed.
sh.Run """" & nodeExe & """ """ & appDir & "\server.js"" --exit-on-window-close", 0, False

' 3) Wait for the HTTP server (max ~30s).
ok = False
For i = 1 To 60
  If ServerReady(url) Then
    ok = True
    Exit For
  End If
  WScript.Sleep 500
Next

' 4) Kiosk fullscreen. Prefer Edge, then Chrome; fall back to default browser.
browser = FindBrowser()
If browser <> "" Then
  sh.Run """" & browser & """ --kiosk """ & url & """ --edge-kiosk-type=fullscreen" & _
    " --user-data-dir=""" & dataDir & "\kiosk-profile""" & _
    " --no-first-run --no-default-browser-check", 1, False
Else
  sh.Run "rundll32 url.dll,FileProtocolHandler " & url, 1, False
End If

WScript.Quit 0

Function ServerReady(target)
  On Error Resume Next
  Dim http, status
  Set http = CreateObject("MSXML2.XMLHTTP.6.0")
  http.Open "GET", target, False
  http.setRequestHeader "Cache-Control", "no-cache"
  http.send
  status = http.status
  Set http = Nothing
  If Err.Number <> 0 Then
    Err.Clear
    ServerReady = False
  Else
    ServerReady = (status = 200)
  End If
  On Error GoTo 0
End Function

Function FindBrowser()
  Dim pf86, pf, candidates, p
  pf86 = sh.ExpandEnvironmentStrings("%ProgramFiles(x86)%")
  pf = sh.ExpandEnvironmentStrings("%ProgramFiles%")
  candidates = Array( _
    pf86 & "\Microsoft\Edge\Application\msedge.exe", _
    pf & "\Microsoft\Edge\Application\msedge.exe", _
    pf & "\Google\Chrome\Application\chrome.exe", _
    pf86 & "\Google\Chrome\Application\chrome.exe")
  FindBrowser = ""
  For Each p In candidates
    If fso.FileExists(p) Then
      FindBrowser = p
      Exit For
    End If
  Next
End Function
