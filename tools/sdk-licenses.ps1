# Shows the Android SDK licenses so you can accept them (answer y), then installs the platform the app needs.
$env:JAVA_HOME = 'C:\Program Files\Android\Android Studio\jbr'
$sdk = 'D:\Android\Sdk'
$mgr = "$sdk\cmdline-tools\latest\bin\sdkmanager.bat"
& $mgr --sdk_root=$sdk --licenses
& $mgr --sdk_root=$sdk 'platform-tools' 'platforms;android-36'
Write-Host ''
Write-Host 'Done. You can go back to the chat.' -ForegroundColor Green
