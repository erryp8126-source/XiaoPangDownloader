using System.ComponentModel;
using System.Runtime.CompilerServices;
using System.Windows.Media;
using XiaoPang.Core.Downloads;

namespace XiaoPang.Desktop.Services;

public sealed class DownloadQueueJob : INotifyPropertyChanged
{
    private PendingDownload _request = default!;
    private DownloadTaskState _state = DownloadTaskState.Queued;
    private string _statusText = "等待下载…";
    private string _outputDirectory = string.Empty;
    private string _errorMessage = string.Empty;

    public required PendingDownload Request
    {
        get => _request;
        init => _request = value;
    }

    public void UpdateRequest(PendingDownload updated)
    {
        _request = updated;
        OnPropertyChanged(nameof(Request));
        OnPropertyChanged(nameof(Platform));
        OnPropertyChanged(nameof(Title));
        OnPropertyChanged(nameof(Summary));
    }
    public string Platform => Request.Platform;
    public string Title => Request.Title;
    public string Summary => Request.Summary;
    public bool HasStarted { get; set; }
    public string PauseLabel => State == DownloadTaskState.Running ? "暂停" : "移除";
    public string RetryLabel => State == DownloadTaskState.Suspended ? "继续" : "重试";

    public required Func<Action<string>, Task<DownloadHistoryEntry>> ExecuteAsync { get; init; }

    public DateTimeOffset CreatedAt { get; init; } = DateTimeOffset.Now;

    public DownloadTaskState State
    {
        get => _state;
        set
        {
            if (_state != value)
            {
                _state = value;
                OnPropertyChanged();
                OnPropertyChanged(nameof(StateLabel));
                OnPropertyChanged(nameof(StateBadgeBg));
                OnPropertyChanged(nameof(StateBadgeFg));
                OnPropertyChanged(nameof(CanRetry));
                OnPropertyChanged(nameof(RetryLabel));
                OnPropertyChanged(nameof(PauseLabel));
            }
        }
    }

    public string StatusText
    {
        get => _statusText;
        set
        {
            if (_statusText != value)
            {
                _statusText = value;
                OnPropertyChanged();
            }
        }
    }

    public string OutputDirectory
    {
        get => _outputDirectory;
        set
        {
            if (_outputDirectory != value)
            {
                _outputDirectory = value;
                OnPropertyChanged();
                OnPropertyChanged(nameof(CanOpenDir));
            }
        }
    }

    public string ErrorMessage
    {
        get => _errorMessage;
        set
        {
            if (_errorMessage != value)
            {
                _errorMessage = value;
                OnPropertyChanged();
            }
        }
    }

    public string StateLabel => State switch
    {
        DownloadTaskState.Suspended => "待恢复",
        DownloadTaskState.Queued => "排队中",
        DownloadTaskState.Running => "下载中",
        DownloadTaskState.Succeeded => "已完成",
        DownloadTaskState.Failed => "失败",
        _ => string.Empty
    };

    public Brush StateBadgeBg => State switch
    {
        DownloadTaskState.Queued => CreateFrozenBrush("#F1F5F9"),
        DownloadTaskState.Running => CreateFrozenBrush("#FFF1ED"),
        DownloadTaskState.Succeeded => CreateFrozenBrush("#DCFCE7"),
        DownloadTaskState.Failed => CreateFrozenBrush("#FEE2E2"),
        _ => CreateFrozenBrush("#F1F5F9")
    };

    public Brush StateBadgeFg => State switch
    {
        DownloadTaskState.Queued => CreateFrozenBrush("#475569"),
        DownloadTaskState.Running => CreateFrozenBrush("#E04B2D"),
        DownloadTaskState.Succeeded => CreateFrozenBrush("#15803D"),
        DownloadTaskState.Failed => CreateFrozenBrush("#DC2626"),
        _ => CreateFrozenBrush("#475569")
    };

    public bool CanRetry => State is DownloadTaskState.Failed or DownloadTaskState.Suspended;

    public bool CanOpenDir => !string.IsNullOrWhiteSpace(OutputDirectory);

    public event PropertyChangedEventHandler? PropertyChanged;

    private void OnPropertyChanged([CallerMemberName] string? name = null) =>
        PropertyChanged?.Invoke(this, new PropertyChangedEventArgs(name));

    private static Brush CreateFrozenBrush(string hex)
    {
        var brush = new SolidColorBrush((Color)ColorConverter.ConvertFromString(hex));
        brush.Freeze();
        return brush;
    }
}
