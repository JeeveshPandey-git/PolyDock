namespace PolyDock.Server;

/// <summary>Cleans text that arrives from the network before it is shown or stored.</summary>
public static class PeerText
{
    public const int MaxDeviceIdLength = 64;
    private const int MaxLabelLength = 64;

    public static bool IsValidDeviceId(string value) =>
        value.Length is > 0 and <= MaxDeviceIdLength && value.All(c => char.IsAsciiLetterOrDigit(c) || c is '-' or '_');

    public static string Clean(string value, string fallback)
    {
        var cleaned = new string([.. value
            .Where(c => !char.IsControl(c) && char.GetUnicodeCategory(c) != System.Globalization.UnicodeCategory.Format)
            .Take(MaxLabelLength)]).Trim();
        return cleaned.Length == 0 ? fallback : cleaned;
    }
}
