using System.Diagnostics;
using System.IO;
using System.Runtime.InteropServices;
using System.Windows;
using System.Windows.Interop;
using System.Windows.Threading;

namespace XiaoPang.Desktop.Services;

/// <summary>
/// Zero-dependency Windows shell balloon notification using Shell_NotifyIconW.
/// Shows a brief native Windows notification when background downloads complete while the window is
/// inactive/minimized, opens the saved folder when clicked, and removes the tray icon automatically.
/// </summary>
public sealed class DesktopBalloonNotifier : IDisposable
{
    private const uint WmTrayCallback = 0x8000 + 0x241;
    private const uint NinBalloonUserClick = 0x0405;
    private const uint NinBalloonTimeout = 0x0404;
    private const uint NinBalloonHide = 0x0403;

    private const uint NimAdd = 0x00000000;
    private const uint NimModify = 0x00000001;
    private const uint NimDelete = 0x00000002;

    private const uint NifMessage = 0x00000001;
    private const uint NifIcon = 0x00000002;
    private const uint NifTip = 0x00000004;
    private const uint NifInfo = 0x00000010;
    private const uint NiifInfo = 0x00000001;
    private const uint IconId = 1001;

    private readonly Window _owner;
    private readonly DispatcherTimer _autoHideTimer;
    private HwndSource? _hwndSource;
    private IntPtr _hwnd;
    private IntPtr _hIcon;
    private bool _ownsIcon;
    private bool _iconAdded;
    private string? _lastOutputDir;

    public DesktopBalloonNotifier(Window owner)
    {
        _owner = owner;
        _autoHideTimer = new DispatcherTimer { Interval = TimeSpan.FromSeconds(12) };
        _autoHideTimer.Tick += (_, _) => HideIcon();
    }

    public void ShowCompleted(string title, string message, string? outputDir)
    {
        try
        {
            EnsureHooked();
            if (_hwnd == IntPtr.Zero) return;

            _lastOutputDir = outputDir;
            var nid = new NOTIFYICONDATA
            {
                cbSize = (uint)Marshal.SizeOf<NOTIFYICONDATA>(),
                hWnd = _hwnd,
                uID = IconId,
                uFlags = NifMessage | NifIcon | NifTip | NifInfo,
                uCallbackMessage = WmTrayCallback,
                hIcon = _hIcon,
                szTip = Truncate("小庞下载器", 120),
                szInfoTitle = Truncate(title, 60),
                szInfo = Truncate(message, 240),
                dwInfoFlags = NiifInfo,
                uTimeoutOrVersion = 8000
            };

            if (!_iconAdded)
            {
                _iconAdded = Shell_NotifyIconW(NimAdd, ref nid);
            }
            else
            {
                Shell_NotifyIconW(NimModify, ref nid);
            }

            _autoHideTimer.Stop();
            _autoHideTimer.Start();
        }
        catch
        {
            // Never disrupt downloads if Shell notification is unavailable (e.g., headless CI session).
        }
    }

    private void EnsureHooked()
    {
        if (_hwndSource is not null) return;
        var helper = new WindowInteropHelper(_owner);
        _hwnd = helper.Handle;
        if (_hwnd == IntPtr.Zero) return;

        _hwndSource = HwndSource.FromHwnd(_hwnd);
        _hwndSource?.AddHook(WndProc);

        var exePath = Environment.ProcessPath;
        if (!string.IsNullOrWhiteSpace(exePath) && File.Exists(exePath))
        {
            _hIcon = ExtractIconW(IntPtr.Zero, exePath, 0);
            _ownsIcon = _hIcon != IntPtr.Zero && _hIcon != new IntPtr(1);
        }
        if (!_ownsIcon)
        {
            _hIcon = LoadIconW(IntPtr.Zero, new IntPtr(32512)); // IDI_APPLICATION (shared handle, do not destroy)
        }
    }

    private IntPtr WndProc(IntPtr hwnd, int msg, IntPtr wParam, IntPtr lParam, ref bool handled)
    {
        if (msg == WmTrayCallback)
        {
            uint ev = (uint)lParam.ToInt64() & 0xFFFF;
            if (ev == NinBalloonUserClick)
            {
                var dir = _lastOutputDir;
                HideIcon();
                if (!string.IsNullOrWhiteSpace(dir) && Directory.Exists(dir))
                {
                    try
                    {
                        var psi = new ProcessStartInfo("explorer.exe") { UseShellExecute = false };
                        psi.ArgumentList.Add(dir);
                        Process.Start(psi);
                    }
                    catch { }
                }
                else
                {
                    if (_owner.WindowState == WindowState.Minimized) _owner.WindowState = WindowState.Normal;
                    _owner.Activate();
                }
            }
            else if (ev == NinBalloonTimeout || ev == NinBalloonHide)
            {
                HideIcon();
            }
        }
        return IntPtr.Zero;
    }

    private void HideIcon()
    {
        _autoHideTimer.Stop();
        if (!_iconAdded || _hwnd == IntPtr.Zero) return;
        try
        {
            var nid = new NOTIFYICONDATA
            {
                cbSize = (uint)Marshal.SizeOf<NOTIFYICONDATA>(),
                hWnd = _hwnd,
                uID = IconId
            };
            Shell_NotifyIconW(NimDelete, ref nid);
        }
        catch { }
        _iconAdded = false;
    }

    private static string Truncate(string s, int max) =>
        string.IsNullOrEmpty(s) ? string.Empty : (s.Length <= max ? s : s[..(max - 1)] + "…");

    public void Dispose()
    {
        HideIcon();
        if (_hwndSource is not null)
        {
            _hwndSource.RemoveHook(WndProc);
            _hwndSource = null;
        }
        if (_ownsIcon && _hIcon != IntPtr.Zero && _hIcon != new IntPtr(1))
        {
            try { DestroyIcon(_hIcon); } catch { }
        }
        _hIcon = IntPtr.Zero;
        _ownsIcon = false;
    }

    [StructLayout(LayoutKind.Sequential, CharSet = CharSet.Unicode)]
    private struct NOTIFYICONDATA
    {
        public uint cbSize;
        public IntPtr hWnd;
        public uint uID;
        public uint uFlags;
        public uint uCallbackMessage;
        public IntPtr hIcon;
        [MarshalAs(UnmanagedType.ByValTStr, SizeConst = 128)]
        public string szTip;
        public uint dwState;
        public uint dwStateMask;
        [MarshalAs(UnmanagedType.ByValTStr, SizeConst = 256)]
        public string szInfo;
        public uint uTimeoutOrVersion;
        [MarshalAs(UnmanagedType.ByValTStr, SizeConst = 64)]
        public string szInfoTitle;
        public uint dwInfoFlags;
        public Guid guidItem;
        public IntPtr hBalloonIcon;
    }

    [DllImport("shell32.dll", CharSet = CharSet.Unicode)]
    [return: MarshalAs(UnmanagedType.Bool)]
    private static extern bool Shell_NotifyIconW(uint dwMessage, ref NOTIFYICONDATA lpData);

    [DllImport("shell32.dll", CharSet = CharSet.Unicode)]
    private static extern IntPtr ExtractIconW(IntPtr hInst, string lpszExeFileName, int nIconIndex);

    [DllImport("user32.dll", CharSet = CharSet.Unicode)]
    private static extern IntPtr LoadIconW(IntPtr hInstance, IntPtr lpIconName);

    [DllImport("user32.dll")]
    [return: MarshalAs(UnmanagedType.Bool)]
    private static extern bool DestroyIcon(IntPtr hIcon);
}
