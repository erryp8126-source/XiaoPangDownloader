using System.Windows;
using XiaoPang.Core.Douyin;
using XiaoPang.Core.Network;
using XiaoPang.Desktop.Services;

namespace XiaoPang.Desktop;

public partial class SiteLoginWindow : Window
{
    private readonly DouyinDesktopService _douyinService;
    private string _currentDomain = ".douyin.com";
    private bool _initialized;

    public SiteLoginWindow(DouyinDesktopService douyinService)
    {
        InitializeComponent();
        _douyinService = douyinService;
        Loaded += OnWindowLoaded;
    }

    private async void OnWindowLoaded(object sender, RoutedEventArgs e)
    {
        try
        {
            LoginStatusText.Text = "正在初始化独立 WebView2 环境…";
            var env = await _douyinService.GetOrCreateSharedEnvironmentAsync();
            await LoginWebView.EnsureCoreWebView2Async(env);
            LoginWebView.CoreWebView2.Settings.UserAgent = DouyinScripts.UaChrome;
            LoginWebView.CoreWebView2.Settings.IsStatusBarEnabled = false;
            _initialized = true;
            NavigateTo("https://www.douyin.com/", ".douyin.com", "抖音");
        }
        catch (Exception ex)
        {
            LoginStatusText.Text = $"初始化失败：{ex.Message}";
        }
    }

    private void NavigateTo(string url, string cookieDomain, string label)
    {
        if (!_initialized || LoginWebView.CoreWebView2 is null) return;
        _currentDomain = cookieDomain;
        LoginWebView.CoreWebView2.Navigate(url);
        LoginStatusText.Text = $"已打开 {label}，登录后关闭窗口即可复用本机独立登录态。";
    }

    private void OnNavigateDouyinClick(object sender, RoutedEventArgs e) =>
        NavigateTo("https://www.douyin.com/", ".douyin.com", "抖音");

    private void OnNavigateXhsClick(object sender, RoutedEventArgs e) =>
        NavigateTo("https://www.xiaohongshu.com/", ".xiaohongshu.com", "小红书");

    private void OnNavigateWeiboClick(object sender, RoutedEventArgs e) =>
        NavigateTo("https://m.weibo.cn/", ".weibo.cn", "微博");

    private void OnNavigateKuaishouClick(object sender, RoutedEventArgs e) =>
        NavigateTo("https://www.kuaishou.com/", ".kuaishou.com", "快手");

    private async void OnClearCurrentSiteCookiesClick(object sender, RoutedEventArgs e)
    {
        if (!_initialized || LoginWebView.CoreWebView2 is null) return;
        try
        {
            var manager = LoginWebView.CoreWebView2.CookieManager;
            var allCookies = await manager.GetCookiesAsync(string.Empty);
            int removed = 0;
            foreach (var c in allCookies)
            {
                if (NetworkSplitPolicy.MatchesCookieDomain(c.Domain, _currentDomain))
                {
                    manager.DeleteCookie(c);
                    removed++;
                }
            }
            LoginStatusText.Text = $"已清除当前站点（{_currentDomain}）{removed} 条登录 Cookie。";
        }
        catch (Exception ex)
        {
            LoginStatusText.Text = $"清除失败：{ex.Message}";
        }
    }

    private void OnClearAllCookiesClick(object sender, RoutedEventArgs e)
    {
        if (!_initialized || LoginWebView.CoreWebView2 is null) return;
        try
        {
            LoginWebView.CoreWebView2.CookieManager.DeleteAllCookies();
            LoginStatusText.Text = "已清除内置 WebView2 独立目录中的全部登录态。";
        }
        catch (Exception ex)
        {
            LoginStatusText.Text = $"清除失败：{ex.Message}";
        }
    }

    private void OnCloseClick(object sender, RoutedEventArgs e) => Close();
}
