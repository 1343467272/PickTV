using CommunityToolkit.Mvvm.ComponentModel;

namespace PickTV.WinUI.ViewModels;

public partial class HomeViewModel : ObservableObject
{
    [ObservableProperty]
    private string _title = "首页";
}

public partial class PlayerViewModel : ObservableObject
{
    [ObservableProperty]
    private string _title = "播放器";
}

public partial class SnifferViewModel : ObservableObject
{
    [ObservableProperty]
    private string _title = "网页嗅探";
}

public partial class SettingsViewModel : ObservableObject
{
    [ObservableProperty]
    private string _title = "设置";
}
