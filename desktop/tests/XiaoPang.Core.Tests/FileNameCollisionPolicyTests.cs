using System.Security.Cryptography;
using System.Text;
using XiaoPang.Core.Downloads;
using Xunit;

namespace XiaoPang.Core.Tests;

public sealed class FileNameCollisionPolicyTests : IDisposable
{
    private readonly string _dir = Directory.CreateTempSubdirectory().FullName;

    public void Dispose()
    {
        try
        {
            if (Directory.Exists(_dir)) Directory.Delete(_dir, recursive: true);
        }
        catch
        {
            // ignore temp cleanup lock in teardown
        }
    }

    [Theory]
    [InlineData("文件.docx", "文件", ".docx")]
    [InlineData("IMAGE.PNG", "IMAGE", ".PNG")]
    [InlineData("Report.DOCX", "Report", ".DOCX")]
    [InlineData("archive.tar.gz", "archive", ".tar.gz")]
    [InlineData("backup.TAR.ZST", "backup", ".TAR.ZST")]
    [InlineData("bundle.v1.2.zip", "bundle.v1.2", ".zip")]
    [InlineData(".gitignore", ".gitignore", "")]
    [InlineData(".config.json", ".config", ".json")]
    [InlineData("README", "README", "")]
    [InlineData("01. 第一章 绪论", "01. 第一章 绪论", "")]
    public void SplitStemAndExtension_HandlesCompoundHiddenMultiDotAndExtensionless(
        string input,
        string expectedStem,
        string expectedExt)
    {
        var (stem, ext) = FileNameCollisionPolicy.SplitStemAndExtension(input);
        Assert.Equal(expectedStem, stem);
        Assert.Equal(expectedExt, ext);
    }

    [Fact]
    public void ResolveAvailableName_AppendsSequencePreservingCaseCompoundExtAndYear()
    {
        var existing = new HashSet<string>(StringComparer.OrdinalIgnoreCase)
        {
            "文件.docx",
            "文件 (1).docx",
            "IMAGE.PNG",
            "archive.tar.gz",
            "bundle.v1.2.zip",
            ".gitignore",
            "README",
            "Movie (2026).mp4",
        };

        Assert.Equal("文件 (2).docx", FileNameCollisionPolicy.ResolveAvailableName("文件.docx", existing));
        Assert.Equal("文件 (2).docx", FileNameCollisionPolicy.ResolveAvailableName("文件 (1).docx", existing));
        Assert.Equal("IMAGE (1).PNG", FileNameCollisionPolicy.ResolveAvailableName("IMAGE.PNG", existing));
        Assert.Equal("archive (1).tar.gz", FileNameCollisionPolicy.ResolveAvailableName("archive.tar.gz", existing));
        Assert.Equal("bundle.v1.2 (1).zip", FileNameCollisionPolicy.ResolveAvailableName("bundle.v1.2.zip", existing));
        Assert.Equal(".gitignore (1)", FileNameCollisionPolicy.ResolveAvailableName(".gitignore", existing));
        Assert.Equal("README (1)", FileNameCollisionPolicy.ResolveAvailableName("README", existing));
        Assert.Equal("Movie (2026) (1).mp4", FileNameCollisionPolicy.ResolveAvailableName("Movie (2026).mp4", existing));
    }

    [Fact]
    public async Task AssetTransfer_ThreeSequentialSaves_PreserveOriginalAndNumberCleanly()
    {
        var targetPath = Path.Combine(_dir, "sample.docx");
        var payload1 = Encoding.UTF8.GetBytes("XiaoPang Desktop Rename Sample V1");
        var payload2 = Encoding.UTF8.GetBytes("XiaoPang Desktop Rename Sample V2");
        var payload3 = Encoding.UTF8.GetBytes("XiaoPang Desktop Rename Sample V3");

        var saved1 = await AssetTransfer.SaveAsync(new MemoryStream(payload1), targetPath, payload1.Length, default);
        Assert.Equal("sample.docx", saved1.FileName);
        var path1 = Path.Combine(_dir, saved1.FileName);
        var fixedStamp = new DateTime(2026, 12, 15, 4, 0, 0, DateTimeKind.Utc);
        File.SetLastWriteTimeUtc(path1, fixedStamp);
        var hash1Before = Convert.ToHexString(SHA256.HashData(await File.ReadAllBytesAsync(path1)));

        var saved2 = await AssetTransfer.SaveAsync(new MemoryStream(payload2), targetPath, payload2.Length, default);
        var saved3 = await AssetTransfer.SaveAsync(new MemoryStream(payload3), targetPath, payload3.Length, default);

        Assert.Equal("sample (1).docx", saved2.FileName);
        Assert.Equal("sample (2).docx", saved3.FileName);

        Assert.Equal(fixedStamp, File.GetLastWriteTimeUtc(path1));
        Assert.Equal(hash1Before, Convert.ToHexString(SHA256.HashData(await File.ReadAllBytesAsync(path1))));
        Assert.Equal(payload1, await File.ReadAllBytesAsync(path1));
        Assert.Equal(payload2, await File.ReadAllBytesAsync(Path.Combine(_dir, "sample (1).docx")));
        Assert.Equal(payload3, await File.ReadAllBytesAsync(Path.Combine(_dir, "sample (2).docx")));
    }

    [Fact]
    public async Task AssetTransfer_TwelveConcurrentSaves_ProduceDistinctUnobstructedFiles()
    {
        var targetPath = Path.Combine(_dir, "concurrent.zip");
        var tasks = Enumerable.Range(0, 12).Select(idx =>
        {
            var data = Encoding.UTF8.GetBytes($"Concurrent-Worker-{idx:D2}-" + new string('Z', 4096));
            return Task.Run(async () =>
            {
                var saved = await AssetTransfer.SaveAsync(new MemoryStream(data), targetPath, data.Length, default);
                var expectedHash = Convert.ToHexString(SHA256.HashData(data));
                return (saved, expectedHash, data);
            });
        }).ToArray();

        var results = await Task.WhenAll(tasks);
        var fileNames = results.Select(r => r.saved.FileName).ToHashSet(StringComparer.OrdinalIgnoreCase);
        Assert.Equal(12, fileNames.Count);
        Assert.Contains("concurrent.zip", fileNames);
        for (int n = 1; n <= 11; n++)
        {
            Assert.Contains($"concurrent ({n}).zip", fileNames);
        }

        foreach (var (saved, expectedHash, data) in results)
        {
            Assert.Equal(expectedHash, saved.Sha256);
            var diskBytes = await File.ReadAllBytesAsync(Path.Combine(_dir, saved.FileName));
            Assert.Equal(data, diskBytes);
        }
    }

    [Fact]
    public void DuplicateChecker_RecognizesRenamedGalleryAssetsAndSkipsUncheckedVariant()
    {
        var img1 = Path.Combine(_dir, "作品_03 (1).webp");
        var mot2 = Path.Combine(_dir, "作品_03_motion (2).mp4");
        File.WriteAllBytes(img1, [1, 2, 3]);
        File.WriteAllBytes(mot2, [4, 5, 6]);

        var key = DownloadHistoryEntry.BuildMediaItemKey("douyin", "7717", 3);
        var historyImgOnly = new[]
        {
            new DownloadHistoryEntry
            {
                Key = "douyin:7717",
                OutputDirectory = _dir,
                OutputFiles = [img1],
                ItemKeys = [key],
            }
        };

        Assert.True(DownloadDuplicateChecker.HasAsset(historyImgOnly, key, 3, motion: false, File.Exists, out _));
        Assert.False(DownloadDuplicateChecker.HasAsset(historyImgOnly, key, 3, motion: true, File.Exists, out _));

        var checkedImg = DownloadDuplicateChecker.CheckMediaPages("douyin", "7717", [3], historyImgOnly, File.Exists);
        Assert.True(checkedImg.AllDuplicates);

        var historyWithMotion = new[]
        {
            new DownloadHistoryEntry
            {
                Key = "douyin:7717",
                OutputDirectory = _dir,
                OutputFiles = [img1, mot2],
                ItemKeys = [key],
            }
        };
        Assert.True(DownloadDuplicateChecker.HasAsset(historyWithMotion, key, 3, motion: true, File.Exists, out _));
    }
}
