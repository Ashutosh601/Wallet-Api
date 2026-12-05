@echo off
setlocal
set "MAVEN_VERSION=3.9.11"
set "WRAPPER_DIR=%~dp0.mvn\wrapper"
set "MAVEN_HOME=%WRAPPER_DIR%\apache-maven-%MAVEN_VERSION%"
if not exist "%MAVEN_HOME%\bin\mvn.cmd" (
  set "ZIP_FILE=%WRAPPER_DIR%\apache-maven-%MAVEN_VERSION%-bin.zip"
  echo Downloading Apache Maven %MAVEN_VERSION%...
  curl.exe --fail --location --retry 3 --output "%WRAPPER_DIR%\apache-maven-%MAVEN_VERSION%-bin.zip" "https://repo.maven.apache.org/maven2/org/apache/maven/apache-maven/%MAVEN_VERSION%/apache-maven-%MAVEN_VERSION%-bin.zip"
  if errorlevel 1 exit /b 1
  tar.exe -xf "%WRAPPER_DIR%\apache-maven-%MAVEN_VERSION%-bin.zip" -C "%WRAPPER_DIR%"
  if errorlevel 1 exit /b 1
)
call "%MAVEN_HOME%\bin\mvn.cmd" %*
exit /b %errorlevel%
