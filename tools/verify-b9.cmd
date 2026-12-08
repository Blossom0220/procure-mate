@echo off
REM ===========================================================================
REM B9 验收：AI 对话链路（会话持久化 / 闸门 / 护栏 / SSE 事件序列）
REM 用法：包装调用 tools\verify-b9.ps1；这里只做入口转发，逻辑全在 ps1。
REM 为什么要有这个 .cmd：PowerShell 5.1 的 ExecutionPolicy 在 CI/双抬手环境
REM 会拦 .ps1，用 cmd 起 -Bypass 最稳。
REM ===========================================================================
setlocal
set SCRIPT_DIR=%~dp0
powershell.exe -NoProfile -ExecutionPolicy Bypass -File "%SCRIPT_DIR%verify-b9.ps1" %*
exit /b %ERRORLEVEL%
