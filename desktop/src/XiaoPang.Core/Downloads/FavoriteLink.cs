using System.Text.Json.Serialization;
using XiaoPang.Core.Douyin;

namespace XiaoPang.Core.Downloads;

public sealed record FavoriteLink(string Target, string Name, DateTimeOffset Added)
{
    [JsonIgnore] public string Site => new Uri(Target).IdnHost;
    [JsonIgnore] public string Label => Name.Length > 0 ? Name : Site;
    [JsonIgnore] public string Detail =>
        (Name.Length > 0 ? Site + " · " : "") + Added.ToLocalTime().ToString("g");

    public static FavoriteLink? FromInput(string input, string? title = null)
    {
        var url = DouyinLinkUtils.ExtractFirstUrl(input);
        if (!Uri.TryCreate(url, UriKind.Absolute, out var uri) ||
            uri.Scheme is not ("http" or "https") || string.IsNullOrEmpty(uri.Host)) return null;

        // A site may return the full signed URL as the title.
        var name = DouyinLinkUtils.ExtractFirstUrl(title) == null ? title?.Trim() ?? "" : "";
        return new FavoriteLink(url, name, DateTimeOffset.UtcNow);
    }

    public bool Matches(string query) =>
        query.Split((char[]?)null, StringSplitOptions.RemoveEmptyEntries).All(term =>
            Name.Contains(term, StringComparison.OrdinalIgnoreCase) ||
            Site.Contains(term, StringComparison.OrdinalIgnoreCase));

    public List<FavoriteLink> SaveTo(IEnumerable<FavoriteLink> links) =>
        [this, .. links.Where(item => item.Target != Target)];
}
