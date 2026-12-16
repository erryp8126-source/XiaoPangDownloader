using System.IO;
using System.Windows;
using System.Windows.Controls;
using System.Windows.Input;
using XiaoPang.Core.Downloads;
using XiaoPang.Desktop.Services;

namespace XiaoPang.Desktop;

public partial class FavoritesWindow : Window
{
    private readonly FavoriteStore _store;
    private readonly FavoriteLink? _current;
    private List<FavoriteLink> _links;
    private FavoriteLink? _editing;
    public string? SelectedTarget { get; private set; }

    public FavoritesWindow(FavoriteLink? current, string dataRoot)
    {
        _store = new FavoriteStore(Path.Combine(dataRoot, "favorites.v1"));
        _current = current;
        _links = _store.Read();
        InitializeComponent();
        Render();
        Loaded += (_, _) => Search.Focus();
    }

    private void Render()
    {
        var filtered = _links.Where(item => item.Matches(Search.Text)).ToList();
        Rows.ItemsSource = filtered;
        SearchHint.Visibility = Search.Text.Length == 0 ? Visibility.Visible : Visibility.Collapsed;
        Empty.Visibility = filtered.Count == 0 ? Visibility.Visible : Visibility.Collapsed;
        Empty.Text = _links.Count == 0 ? "在首页粘贴链接或打开作品后，\n就能收藏到这里。" : "没有匹配的收藏";
        AddCurrent.Visibility = _current == null ? Visibility.Collapsed : Visibility.Visible;
        AddCurrent.Content = _links.Any(x => x.Target == _current?.Target) ? "已收藏 · 编辑" : "收藏当前链接";
        Footer.Text = $"共 {_links.Count} 条 · 仅在本机加密保存";
    }

    private void OnQuery(object sender, TextChangedEventArgs e)
    {
        if (IsLoaded) Render();
    }

    private void OnPreview(object sender, RoutedEventArgs e)
    {
        SelectedTarget = ((FavoriteLink)((Button)sender).DataContext).Target;
        DialogResult = true;
    }

    private void OnAdd(object sender, RoutedEventArgs e)
    {
        if (_current != null) Edit(_current);
    }

    private void OnEdit(object sender, RoutedEventArgs e) => Edit((FavoriteLink)((Button)sender).DataContext);

    private void Edit(FavoriteLink item)
    {
        var saved = _links.Find(x => x.Target == item.Target);
        _editing = saved ?? item;
        EditorTitle.Text = saved == null ? "收藏当前链接" : "编辑收藏";
        Remove.Visibility = saved == null ? Visibility.Collapsed : Visibility.Visible;
        SourceSite.Text = _editing.Site;
        LinkName.Text = _editing.Name;
        Editor.Visibility = Visibility.Visible;
        LinkName.Focus();
        LinkName.SelectAll();
    }

    private void CloseEditor()
    {
        _editing = null;
        Editor.Visibility = Visibility.Collapsed;
        Search.Focus();
    }

    private void OnCancel(object sender, RoutedEventArgs e) => CloseEditor();

    private void OnSave(object sender, RoutedEventArgs e)
    {
        if (_editing == null) return;
        var item = _editing with { Name = LinkName.Text.Trim(), Added = DateTimeOffset.UtcNow };
        Update(links => item.SaveTo(links));
    }

    private void OnRemove(object sender, RoutedEventArgs e)
    {
        if (_editing is not { } item || MessageBox.Show(this, "从收藏中移除这条链接？", "移除收藏",
            MessageBoxButton.YesNo, MessageBoxImage.Question, MessageBoxResult.No) != MessageBoxResult.Yes) return;
        Update(links => links.Where(x => x.Target != item.Target).ToList());
    }

    private void Update(Func<List<FavoriteLink>, List<FavoriteLink>> change)
    {
        try { _links = _store.Update(change); }
        catch (Exception)
        {
            MessageBox.Show(this, "无法保存更改，请检查用户数据目录的写入权限后重试。", "收藏");
            return;
        }
        CloseEditor();
        Search.Clear();
        Render();
        if (Rows.Items.Count > 0) Rows.ScrollIntoView(Rows.Items[0]);
    }

    private void OnKey(object sender, KeyEventArgs e)
    {
        if (e.Key == Key.Escape)
        {
            e.Handled = true;
            if (_editing == null) Close();
            else CloseEditor();
        }
        else if (e.Key == Key.Enter && LinkName.IsKeyboardFocused)
        {
            e.Handled = true;
            OnSave(sender, e);
        }
    }
}
