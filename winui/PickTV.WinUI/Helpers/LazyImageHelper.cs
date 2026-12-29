using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Media.Imaging;

namespace PickTV.WinUI.Helpers;

public static class LazyImageHelper
{
    public static readonly DependencyProperty LazySourceProperty =
        DependencyProperty.RegisterAttached(
            "LazySource",
            typeof(string),
            typeof(LazyImageHelper),
            new PropertyMetadata(null, OnLazySourceChanged));

    public static string GetLazySource(DependencyObject obj)
    {
        return (string)obj.GetValue(LazySourceProperty);
    }

    public static void SetLazySource(DependencyObject obj, string value)
    {
        obj.SetValue(LazySourceProperty, value);
    }

    private static void OnLazySourceChanged(DependencyObject d, DependencyPropertyChangedEventArgs e)
    {
        if (d is Image image && e.NewValue is string url && !string.IsNullOrEmpty(url))
        {
            image.Loaded += async (s, args) =>
            {
                try
                {
                    var bitmap = new BitmapImage();
                    bitmap.UriSource = new Uri(url);
                    image.Source = bitmap;
                }
                catch
                {
                    // Fallback to placeholder
                }
            };
        }
    }
}
