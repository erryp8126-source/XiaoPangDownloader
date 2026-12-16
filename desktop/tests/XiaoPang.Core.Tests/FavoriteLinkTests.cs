using XiaoPang.Core.Downloads;
using Xunit;

namespace XiaoPang.Core.Tests;

public class FavoriteLinkTests
{
    [Theory]
    [InlineData("")]
    [InlineData("磁力")]
    [InlineData("file:///C:/Users/demo")]
    public void InvalidInputCannotBeSaved(string input) =>
        Assert.Null(FavoriteLink.FromInput(input));

    [Fact]
    public void KeepQueryForReplayButDoNotDisplayOrSearchIt()
    {
        const string url = "https://v.example.com/p?id=42&token=secret-key";
        var link = FavoriteLink.FromInput("分享 " + url + " 文字", url)!;
        Assert.Equal(url, link.Target);
        Assert.Equal("v.example.com", link.Label);
        Assert.DoesNotContain("secret-key", link.Detail);
        Assert.False(link.Matches("secret-key"));
    }

    [Fact]
    public void RenameMovesToTopAndKeepsDifferentQueries()
    {
        var link = FavoriteLink.FromInput("https://example.com/v?id=A", "山间散步")!;
        var other = link with { Target = "https://example.com/v?id=a" };
        var edited = link with { Name = "雨后散步" };
        var result = edited.SaveTo([other, link]);
        Assert.Equal(new[] { edited, other }, result);
        Assert.True(edited.Matches(" EXAMPLE   散步 "));
        Assert.True(edited.Matches(" "));
        Assert.False(edited.Matches("散步 山间"));
    }
}
