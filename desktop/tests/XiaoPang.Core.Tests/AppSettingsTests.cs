using XiaoPang.Core.Douyin;
using XiaoPang.Core.Settings;
using Xunit;

namespace XiaoPang.Core.Tests;

public sealed class AppSettingsTests
{
    [Fact]
    public void Load_MissingOrCorruptFile_ReturnsDefaultsSafely()
    {
        var tempDir = Path.Combine(Path.GetTempPath(), $"xp-settings-test-{Guid.NewGuid():N}");
        Directory.CreateDirectory(tempDir);
        try
        {
            var missing = AppSettingsStore.Load(Path.Combine(tempDir, "missing.json"));
            Assert.True(missing.YtDlpProxyEnabled);
            Assert.False(missing.YtDlpProxyCustomized);
            Assert.False(missing.MotionMuted);
            Assert.Equal("SideBySide", missing.PreferredMotionViewMode);

            var corruptPath = Path.Combine(tempDir, "corrupt.json");
            File.WriteAllText(corruptPath, "{ invalid json !!!");
            var corrupt = AppSettingsStore.Load(corruptPath);
            Assert.True(corrupt.YtDlpProxyEnabled);
            Assert.Null(corrupt.SaveRootDir);
        }
        finally
        {
            Directory.Delete(tempDir, recursive: true);
        }
    }

    [Fact]
    public void SaveAndLoad_RoundTripsAllFieldsWithChinesePaths()
    {
        var tempDir = Path.Combine(Path.GetTempPath(), $"xp-settings-rt-{Guid.NewGuid():N}");
        try
        {
            var filePath = Path.Combine(tempDir, "nested", "settings.json");
            var original = new AppSettings
            {
                SaveRootDir = @"D:\下载目录\小庞下载器测试",
                YtDlpProxyEnabled = false,
                YtDlpProxyAddress = "http://127.0.0.1:7898",
                YtDlpProxyCustomized = true,
                MotionMuted = true,
                PreferredMotionViewMode = nameof(PreviewViewMode.MotionOnly),
                WindowWidth = 1380,
                WindowHeight = 860,
                WindowMaximized = true
            };

            AppSettingsStore.Save(filePath, original);
            var loaded = AppSettingsStore.Load(filePath);

            Assert.Equal(original.SaveRootDir, loaded.SaveRootDir);
            Assert.Equal(original.YtDlpProxyEnabled, loaded.YtDlpProxyEnabled);
            Assert.Equal(original.YtDlpProxyAddress, loaded.YtDlpProxyAddress);
            Assert.Equal(original.YtDlpProxyCustomized, loaded.YtDlpProxyCustomized);
            Assert.Equal(original.MotionMuted, loaded.MotionMuted);
            Assert.Equal(original.PreferredMotionViewMode, loaded.PreferredMotionViewMode);
            Assert.Equal(original.WindowWidth, loaded.WindowWidth);
            Assert.Equal(original.WindowHeight, loaded.WindowHeight);
            Assert.Equal(original.WindowMaximized, loaded.WindowMaximized);
        }
        finally
        {
            if (Directory.Exists(tempDir))
            {
                Directory.Delete(tempDir, recursive: true);
            }
        }
    }

    [Fact]
    public void ResolveEffectiveProxyAddress_RespectsCustomizedVsSystemProxy()
    {
        var uncustomized = new AppSettings { YtDlpProxyCustomized = false };
        Assert.Equal("http://127.0.0.1:7897", AppSettings.ResolveEffectiveProxyAddress(uncustomized, true, "127.0.0.1:7897"));
        Assert.Equal("http://127.0.0.1:8899", AppSettings.ResolveEffectiveProxyAddress(uncustomized, true, "http://127.0.0.1:8899"));
        Assert.Equal("http://127.0.0.1:7897", AppSettings.ResolveEffectiveProxyAddress(uncustomized, false, "127.0.0.1:9999"));

        var customized = new AppSettings
        {
            YtDlpProxyCustomized = true,
            YtDlpProxyAddress = "http://127.0.0.1:17897"
        };
        Assert.Equal("http://127.0.0.1:17897", AppSettings.ResolveEffectiveProxyAddress(customized, true, "127.0.0.1:7897"));
    }

    [Fact]
    public void TryGetValidWindowBounds_And_ParsePreferredViewMode_ValidateInputs()
    {
        var ok = new AppSettings { WindowWidth = 1280, WindowHeight = 820 };
        var resOk = AppSettings.TryGetValidWindowBounds(ok, 960, 640, 4000, 3000);
        Assert.True(resOk.HasValid);
        Assert.Equal(1280, resOk.Width);
        Assert.Equal(820, resOk.Height);

        var tooSmall = new AppSettings { WindowWidth = 400, WindowHeight = 500 };
        Assert.False(AppSettings.TryGetValidWindowBounds(tooSmall, 960, 640, 4000, 3000).HasValid);

        var badFloat = new AppSettings { WindowWidth = double.NaN, WindowHeight = 800 };
        Assert.False(AppSettings.TryGetValidWindowBounds(badFloat, 960, 640, 4000, 3000).HasValid);

        Assert.Equal(PreviewViewMode.MotionOnly, AppSettings.ParsePreferredViewMode("MotionOnly"));
        Assert.Equal(PreviewViewMode.ImageOnly, AppSettings.ParsePreferredViewMode("imageonly"));
        Assert.Equal(PreviewViewMode.SideBySide, AppSettings.ParsePreferredViewMode("invalid-mode"));
        Assert.Equal(PreviewViewMode.SideBySide, AppSettings.ParsePreferredViewMode(null));
    }

    [Fact]
    public void ResolveSaveRootDir_HandlesNullAndRelativePaths()
    {
        const string fallback = @"C:\Users\Demo\Videos\XiaoPangDownloads";
        Assert.Equal(fallback, AppSettings.ResolveSaveRootDir(null, fallback));
        Assert.Equal(fallback, AppSettings.ResolveSaveRootDir("relative/dir", fallback));
        Assert.Equal(@"D:\Videos\Custom", AppSettings.ResolveSaveRootDir("  D:\\Videos\\Custom  ", fallback));
    }
}
