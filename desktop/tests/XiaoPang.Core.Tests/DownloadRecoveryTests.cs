using System.Text.Json;
using XiaoPang.Core.Downloads;
using Xunit;

namespace XiaoPang.Core.Tests;

public class DownloadRecoveryTests : IDisposable
{
    private readonly string _dir = Directory.CreateTempSubdirectory().FullName;
    public void Dispose() => Directory.Delete(_dir, recursive: true);

    [Theory]
    [InlineData("https://a.test/b/clip.mp4?token=secret", "mp4")]
    [InlineData("https://a.test/a/clip.mp4?token=other", "mp4")]
    [InlineData("https://a.test/a/clip.mp4?token=secret", "1080p")]
    public void SameTitleAndIdAreNotAnIdentity(string url, string selector)
    {
        const string first = "https://a.test/a/clip.mp4?token=secret";
        var template = VideoIdentity.OutputTemplate(first, "mp4");
        Assert.DoesNotContain("secret", template);
        Assert.Equal(template, VideoIdentity.OutputTemplate(first, "mp4"));
        Assert.NotEqual(template, VideoIdentity.OutputTemplate(url, selector));
        Assert.Equal(first == url, VideoIdentity.Source(first) == VideoIdentity.Source(url));
    }

    [Fact]
    public async Task VerifyCheckpointAfterRestartRejectsSameSizeChangesAndMissingFiles()
    {
        var path = Path.Combine(_dir, "image.jpg");
        var item = new PendingDownload("title", "test", "url", "42", _dir, null, [], null);
        item.CompletedAssets["1:image"] = await AssetTransfer.SaveAsync(new MemoryStream([1,2,3]), path, null, default);
        var restored = JsonSerializer.Deserialize<PendingDownload>(JsonSerializer.Serialize(item))!;
        var saved = restored.CompletedAssets["1:image"];
        Assert.True(await saved.MatchesAsync(path, default));
        await File.WriteAllBytesAsync(path, [4,5,6]);
        Assert.False(await saved.MatchesAsync(path, default));
        File.Delete(path);
        Assert.False(await saved.MatchesAsync(path, default));
    }

    [Fact]
    public async Task CancellationOrShortResponsePreservesOldTarget()
    {
        var path = Path.Combine(_dir, "motion.mp4");
        await File.WriteAllTextAsync(path, "original");
        await Assert.ThrowsAnyAsync<OperationCanceledException>(() =>
            AssetTransfer.SaveAsync(new MemoryStream([1]), path, 1, new CancellationToken(true)));
        await Assert.ThrowsAsync<InvalidDataException>(() =>
            AssetTransfer.SaveAsync(new MemoryStream([1]), path, 2, default));
        await Assert.ThrowsAsync<InvalidDataException>(() =>
            AssetTransfer.SaveAsync(new MemoryStream(), path, null, default));
        Assert.Equal("original", await File.ReadAllTextAsync(path));
        Assert.Single(Directory.GetFiles(_dir));
    }

    [Fact]
    public void StagingDirectoryUsesDeterministicFolderForValidResumeTokenAndUniqueOtherwise()
    {
        var tokenA = Guid.NewGuid().ToString("N");
        var tokenB = Guid.NewGuid().ToString("N");

        var pathA1 = VideoIdentity.StagingDirectory(_dir, tokenA);
        var pathA2 = VideoIdentity.StagingDirectory(_dir, tokenA);
        var pathB = VideoIdentity.StagingDirectory(_dir, tokenB);

        Assert.Equal(pathA1, pathA2);
        Assert.EndsWith($".staging-{tokenA}", pathA1);
        Assert.NotEqual(pathA1, pathB);

        var anon1 = VideoIdentity.StagingDirectory(_dir, null);
        var anon2 = VideoIdentity.StagingDirectory(_dir, "not-a-guid");
        var anon3 = VideoIdentity.StagingDirectory(_dir, "");
        Assert.NotEqual(anon1, anon2);
        Assert.NotEqual(anon2, anon3);
    }
}
