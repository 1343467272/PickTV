using System.Drawing.Drawing2D;
using System.Runtime.InteropServices;

namespace PickTV.TranscodeTray;

/// <summary>Draws the tray icons at runtime so the project needs no binary assets.</summary>
internal static class TrayIcons
{
    [DllImport("user32.dll")]
    [return: MarshalAs(UnmanagedType.Bool)]
    private static extern bool DestroyIcon(nint handle);

    /// <summary>Blue play badge: the service is stopped (or starting).</summary>
    public static Icon Stopped => Create(Color.FromArgb(0x5A, 0x63, 0x72), Color.FromArgb(0x8A, 0x93, 0xA3));

    /// <summary>Green play badge: the service is listening.</summary>
    public static Icon Running => Create(Color.FromArgb(0x1F, 0x8A, 0x4C), Color.FromArgb(0x3F, 0xBF, 0x74));

    /// <summary>Amber play badge: the service is being started or stopped.</summary>
    public static Icon Busy => Create(Color.FromArgb(0xB4, 0x7A, 0x0A), Color.FromArgb(0xE0, 0xA0, 0x20));

    private static Icon Create(Color fill, Color edge)
    {
        using Bitmap bitmap = new(32, 32);
        using (Graphics graphics = Graphics.FromImage(bitmap))
        {
            graphics.SmoothingMode = SmoothingMode.AntiAlias;
            graphics.Clear(Color.Transparent);
            using SolidBrush body = new(fill);
            graphics.FillEllipse(body, 1.5f, 1.5f, 29f, 29f);
            using Pen border = new(edge, 1.6f);
            graphics.DrawEllipse(border, 1.5f, 1.5f, 29f, 29f);
            using SolidBrush glyph = new(Color.White);
            graphics.FillPolygon(glyph, [new PointF(12.5f, 9.5f), new PointF(12.5f, 22.5f), new PointF(23f, 16f)]);
        }

        // Icon.FromHandle does not take ownership of the HICON, so clone it and free the original.
        nint handle = bitmap.GetHicon();
        try
        {
            using Icon temporary = Icon.FromHandle(handle);
            return (Icon)temporary.Clone();
        }
        finally
        {
            DestroyIcon(handle);
        }
    }
}
