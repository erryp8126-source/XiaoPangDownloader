using System.IO;
using System.Text;
using XiaoPang.Core.Logging;

namespace XiaoPang.Desktop.Services;

public sealed class AppLogger
{
    private readonly object _gate = new();
    private readonly string _logFilePath;

    public AppLogger(string? logDirectory = null)
    {
        var dir = logDirectory ?? Path.Combine(AppContext.BaseDirectory, "logs");
        Directory.CreateDirectory(dir);
        _logFilePath = Path.Combine(dir, "xiaopang-desktop.log");
    }

    public string LogFilePath => _logFilePath;

    public event Action<string>? LineLogged;

    public void Info(string tag, string message) => Write("INFO", tag, message);

    public void Warn(string tag, string message) => Write("WARN", tag, message);

    public void Error(string tag, string message) => Write("ERROR", tag, message);

    private void Write(string level, string tag, string message)
    {
        var cleanMsg = LogSanitizer.SanitizeLine(message);
        var line = $"{DateTime.Now:yyyy-MM-dd HH:mm:ss.fff} | {level} | {tag} | {cleanMsg}";
        lock (_gate)
        {
            File.AppendAllText(_logFilePath, line + Environment.NewLine, Encoding.UTF8);
        }

        LineLogged?.Invoke(line);
    }
}
