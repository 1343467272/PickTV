using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;

namespace PickTV.WinUI.Views;

public sealed partial class TestPlayerPage : Page
{
    public TestPlayerPage()
    {
        InitializeComponent();
    }

    private void OnTestLocalFileClick(object sender, RoutedEventArgs e)
    {
        // 测试本地视频文件
        var testUrl = @"C:\Videos\test.mp4";
        Player.LoadMedia(testUrl);
    }

    private void OnTestStreamClick(object sender, RoutedEventArgs e)
    {
        // 测试在线流媒体
        var testUrl = "http://commondatastorage.googleapis.com/gtv-videos-bucket/sample/BigBuckBunny.mp4";
        Player.LoadMedia(testUrl);
    }

}
