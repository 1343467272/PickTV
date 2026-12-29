using Microsoft.UI.Xaml.Controls;
using System;

namespace PickTV.WinUI.Services;

public interface INavigationService
{
    void NavigateTo(Type pageType, object? parameter = null);
    void GoBack();
    bool CanGoBack { get; }
    Frame? Frame { get; set; }
}

public class NavigationService : INavigationService
{
    private Frame? _frame;

    public Frame? Frame
    {
        get => _frame;
        set => _frame = value;
    }

    public bool CanGoBack => _frame?.CanGoBack ?? false;

    public void NavigateTo(Type pageType, object? parameter = null)
    {
        if (_frame == null)
            throw new InvalidOperationException("Frame not initialized");

        _frame.Navigate(pageType, parameter);
    }

    public void GoBack()
    {
        if (_frame?.CanGoBack == true)
        {
            _frame.GoBack();
        }
    }
}
