using System.Windows;
using XiaoPang.Core.Integration;
using XiaoPang.Desktop.Services;

namespace XiaoPang.Desktop;

public partial class App : Application
{
    private SingleInstanceBridge? _bridge;

    protected override void OnStartup(StartupEventArgs e)
    {
        base.OnStartup(e);

        var protocolArg = e.Args.FirstOrDefault(a =>
            a.Trim().Trim('"').StartsWith(XiaoPangUriProtocol.Scheme + "://", StringComparison.OrdinalIgnoreCase));

        if (!string.IsNullOrWhiteSpace(protocolArg) &&
            SingleInstanceBridge.TryForwardToRunningInstance(protocolArg))
        {
            Shutdown(0);
            return;
        }

        var window = new MainWindow();
        MainWindow = window;

        _bridge = new SingleInstanceBridge(rawUri =>
        {
            if (XiaoPangUriProtocol.TryParseLaunchUri(rawUri, out var targetUrl, out _) && !string.IsNullOrWhiteSpace(targetUrl))
            {
                Dispatcher.BeginInvoke(() => window.HandleExternalLaunchUrl(targetUrl, sourceLabel: "浏览器协议"));
            }
        });
        _bridge.StartListening();

        if (!string.IsNullOrWhiteSpace(protocolArg) &&
            XiaoPangUriProtocol.TryParseLaunchUri(protocolArg, out var initialUrl, out _) &&
            !string.IsNullOrWhiteSpace(initialUrl))
        {
            window.Loaded += (_, _) => window.HandleExternalLaunchUrl(initialUrl, sourceLabel: "浏览器协议");
        }

        window.Show();
    }

    protected override void OnExit(ExitEventArgs e)
    {
        _bridge?.Dispose();
        _bridge = null;
        base.OnExit(e);
    }
}
